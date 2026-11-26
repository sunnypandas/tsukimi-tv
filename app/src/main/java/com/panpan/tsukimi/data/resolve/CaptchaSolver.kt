package com.panpan.tsukimi.data.resolve

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.WebViewCookieJar
import com.panpan.tsukimi.core.await
import com.panpan.tsukimi.data.rule.AntiCrawlerConfig
import com.panpan.tsukimi.data.rule.KazumiRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.resume

/**
 * 片源站点的反爬验证（与 Kazumi 规则的 antiCrawlerConfig 兼容）。
 *
 * - 类型 2（自动点按钮）、类型 3（规则脚本）：后台 WebView 自动完成，用户无感。
 * - 类型 1（图片验证码）：后台 WebView 打开验证页，把验证码图片交给界面（电视弹窗 + 手机控制台），
 *   用户输入后在页面里填写并提交。
 *
 * 验证通过后的 Cookie 留在系统 CookieManager 里，规则请求经 [WebViewCookieJar] 共用。
 */
class CaptchaSolver(private val context: Context, private val http: OkHttpClient) {

    sealed interface State {
        data object Idle : State
        data class Working(val rule: String, val message: String) : State
        data class NeedInput(val rule: String, val image: Bitmap, val dataUrl: String, val wrong: Boolean) : State
        data class Failed(val rule: String, val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val autoLock = Mutex()

    private val _state = MutableStateFlow<State>(State.Idle)
    /** 交互式验证（类型 1）的进度，界面据此显示弹窗。 */
    val state: StateFlow<State> = _state.asStateFlow()

    private val _pending = MutableStateFlow<Map<String, String>>(emptyMap())
    /** 等待用户验证的规则 → 验证页地址（片源搜索遇到验证页时登记）。 */
    val pending: StateFlow<Map<String, String>> = _pending.asStateFlow()

    private val _solved = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** 验证通过的规则名；片源会话收到后重新搜索这个规则。 */
    val solved: SharedFlow<String> = _solved.asSharedFlow()

    private val codes = Channel<String>(Channel.CONFLATED)
    private val reloads = Channel<Unit>(Channel.CONFLATED)
    private var interactive: Job? = null

    fun report(rule: String, url: String) {
        _pending.update { it + (rule to url) }
    }

    // ------------------------------------------------------------ 自动验证（类型 2 / 3）

    /** 后台完成按钮/脚本验证；返回是否通过。 */
    suspend fun solveAuto(rule: KazumiRule, url: String): Boolean {
        val cfg = rule.antiCrawlerConfig ?: return false
        if (cfg.needsUser) return false
        return autoLock.withLock {
            withContext(Dispatchers.Main) {
                val page = Page(rule)
                try {
                    page.load(url)
                    val ok = withTimeoutOrNull(AUTO_TIMEOUT_MS) {
                        if (cfg.captchaType == AntiCrawlerConfig.TYPE_BUTTON) autoClick(page, cfg) else autoScript(page, cfg)
                    } == true
                    Log.i(TAG, "[${rule.name}] 自动验证${if (ok) "通过" else "失败"}")
                    if (ok) finish(rule.name)
                    ok
                } finally {
                    page.destroy()
                }
            }
        }
    }

    private suspend fun autoClick(page: Page, cfg: AntiCrawlerConfig): Boolean {
        var clicked = false
        var clear = 0
        while (true) {
            delay(POLL_MS)
            val probe = page.probe(cfg) ?: continue
            if (!probe.ready) continue
            if (!probe.hit) {
                if (++clear >= 2) return true
                continue
            }
            clear = 0
            if (!clicked && cfg.captchaButton.isNotBlank()) {
                clicked = page.eval(clickScript(cfg.captchaButton)) == "true"
            }
        }
    }

    private suspend fun autoScript(page: Page, cfg: AntiCrawlerConfig): Boolean {
        var injected = false
        var clear = 0
        while (true) {
            delay(POLL_MS)
            if (page.scriptDone) return true
            val probe = page.probe(cfg) ?: continue
            if (!probe.ready) continue
            if (!probe.hit) {
                if (++clear >= 2) return true
                continue
            }
            clear = 0
            if (!injected && cfg.captchaScript.isNotBlank()) {
                injected = true
                val r = page.eval("(function(){try{var r=(function(){${cfg.captchaScript}\n})();return r===true?'true':'';}catch(e){return ''}})()")
                if (r == "true") return true
            }
        }
    }

    // ------------------------------------------------------------ 图片验证码（类型 1）

    /** 打开 [rule] 的验证页，验证码图片通过 [state] 交给界面。 */
    fun begin(rule: KazumiRule) {
        val cfg = rule.antiCrawlerConfig ?: return
        val url = _pending.value[rule.name] ?: rule.searchUrl.replace("@keyword", "a").ifBlank { rule.baseUrl }
        interactive?.cancel()
        // 丢掉上一次残留的输入
        while (codes.tryReceive().isSuccess) continue
        while (reloads.tryReceive().isSuccess) continue
        interactive = scope.launch {
            val page = Page(rule)
            try {
                runInteractive(page, rule, cfg, url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "[${rule.name}] 验证出错", e)
                _state.value = State.Failed(rule.name, e.message ?: "验证出错")
            } finally {
                withContext(NonCancellable) { page.destroy() }
            }
        }
    }

    fun submit(code: String) {
        if (_state.value is State.NeedInput && code.isNotBlank()) codes.trySend(code.trim())
    }

    /** 换一张：重新加载验证页。 */
    fun refresh() {
        reloads.trySend(Unit)
    }

    fun cancel() {
        interactive?.cancel()
        interactive = null
        _state.value = State.Idle
    }

    private suspend fun runInteractive(page: Page, rule: KazumiRule, cfg: AntiCrawlerConfig, url: String) {
        _state.value = State.Working(rule.name, "正在打开验证页…")
        page.load(url)
        var wrong = false
        while (true) {
            val image = withTimeoutOrNull(IMAGE_TIMEOUT_MS) { awaitImage(page, cfg) }
            if (image == null) {
                // 找不到验证码：多半是之前的验证还有效
                val probe = page.probe(cfg)
                if (probe != null && !probe.hit) {
                    finish(rule.name)
                    _state.value = State.Idle
                    return
                }
                _state.value = State.Failed(rule.name, "没有在验证页上找到验证码图片")
                return
            }
            _state.value = State.NeedInput(rule.name, image.first, image.second, wrong)
            val code = kotlinx.coroutines.selects.select<String?> {
                codes.onReceive { it }
                reloads.onReceive { null }
            }
            if (code == null) {
                _state.value = State.Working(rule.name, "正在换一张…")
                page.load(url)
                continue
            }
            _state.value = State.Working(rule.name, "正在提交验证码…")
            val navigationsBefore = page.navigations
            page.eval(submitScript(cfg, code))
            when (awaitOutcome(page, cfg, navigationsBefore)) {
                Outcome.Passed -> {
                    Log.i(TAG, "[${rule.name}] 验证通过")
                    finish(rule.name)
                    _state.value = State.Idle
                    return
                }
                Outcome.Wrong -> wrong = true
                Outcome.Unknown -> {
                    wrong = true
                    page.load(url)
                }
            }
        }
    }

    private enum class Outcome { Passed, Wrong, Unknown }

    /** 提交后：验证页消失 = 通过；页面跳转后验证页还在（或 6 秒后仍在）= 输错。 */
    private suspend fun awaitOutcome(page: Page, cfg: AntiCrawlerConfig, navigationsBefore: Int): Outcome {
        val started = System.currentTimeMillis()
        var clear = 0
        return withTimeoutOrNull(OUTCOME_TIMEOUT_MS) {
            while (true) {
                delay(POLL_MS)
                val probe = page.probe(cfg) ?: continue
                if (!probe.ready) continue
                if (!probe.hit) {
                    if (++clear >= 2) return@withTimeoutOrNull Outcome.Passed
                    continue
                }
                clear = 0
                val navigated = page.navigations > navigationsBefore
                if ((navigated && System.currentTimeMillis() - started > 1500) || System.currentTimeMillis() - started > 6000) {
                    return@withTimeoutOrNull Outcome.Wrong
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Outcome.Unknown
        } ?: Outcome.Unknown
    }

    private suspend fun awaitImage(page: Page, cfg: AntiCrawlerConfig): Pair<Bitmap, String> {
        if (cfg.captchaInput.isNotBlank()) page.eval(focusScript(cfg.captchaInput))
        while (true) {
            delay(POLL_MS)
            val raw = page.eval(imageScript(cfg.captchaImage)).orEmpty()
            if (raw.isEmpty()) continue
            val dataUrl = when {
                raw.startsWith("data:image") -> raw
                raw.startsWith("url:") -> fetchAsDataUrl(raw.removePrefix("url:"), page.rule) ?: continue
                else -> continue
            }
            val bitmap = decodeDataUrl(dataUrl) ?: continue
            return bitmap to dataUrl
        }
    }

    /** 画布读不到（跨域图片）时，带着同样的 Cookie 直接下载图片。 */
    private suspend fun fetchAsDataUrl(url: String, rule: KazumiRule): String? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(url)
                .header("User-Agent", rule.userAgent.ifBlank { Http.BROWSER_UA })
                .header("Referer", rule.baseUrl)
                .build()
            http.newBuilder().cookieJar(WebViewCookieJar).build().newCall(req).await().use { r ->
                if (!r.isSuccessful) return@use null
                val type = r.header("Content-Type")?.substringBefore(';') ?: "image/png"
                "data:$type;base64," + Base64.encodeToString(r.body.bytes(), Base64.NO_WRAP)
            }
        }.getOrNull()
    }

    private fun decodeDataUrl(dataUrl: String): Bitmap? = runCatching {
        val bytes = Base64.decode(dataUrl.substringAfter(','), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    private fun finish(rule: String) {
        WebViewCookieJar.flush()
        _pending.update { it - rule }
        _solved.tryEmit(rule)
    }

    // ------------------------------------------------------------ WebView

    data class Probe(val ready: Boolean, val hit: Boolean)

    private inner class Page(val rule: KazumiRule) {
        private val webView: WebView = createWebView()

        @Volatile
        var navigations = 0
            private set

        @Volatile
        var scriptDone = false
            private set

        @SuppressLint("SetJavaScriptEnabled")
        private fun createWebView(): WebView = WebView(context.applicationContext).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                loadsImagesAutomatically = true
                blockNetworkImage = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                mediaPlaybackRequiresUserGesture = true
                userAgentString = rule.userAgent.ifBlank { Http.BROWSER_UA }
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            addJavascriptInterface(object {
                @JavascriptInterface
                fun done() {
                    scriptDone = true
                }
            }, "TsukimiCaptcha")
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    navigations++
                    // 兼容 Kazumi 规则脚本里的 KazumiCaptcha.done()
                    view.evaluateJavascript("window.KazumiCaptcha={done:function(){TsukimiCaptcha.done()}};", null)
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme ?: return true
                    return scheme != "http" && scheme != "https"
                }
            }
        }

        fun load(url: String) {
            val headers = buildMap { if (rule.referer.isNotBlank()) put("Referer", rule.referer) }
            webView.loadUrl(url, headers)
        }

        /** 执行脚本并取回字符串结果（null 表示没有返回或出错）。 */
        suspend fun eval(script: String): String? = suspendCancellableCoroutine { cont ->
            runCatching {
                webView.evaluateJavascript(script) { raw ->
                    val text = runCatching { AppJson.parseToJsonElement(raw ?: "null").jsonPrimitive.contentOrNull }.getOrNull()
                    if (cont.isActive) cont.resume(text)
                }
            }.onFailure { if (cont.isActive) cont.resume(null) }
        }

        suspend fun probe(cfg: AntiCrawlerConfig): Probe? {
            val raw = eval(detectScript(cfg)) ?: return null
            val obj = runCatching { AppJson.parseToJsonElement(raw) as JsonObject }.getOrNull() ?: return null
            return Probe(
                ready = obj["ready"]?.jsonPrimitive?.boolean == true,
                hit = obj["hit"]?.jsonPrimitive?.boolean == true,
            )
        }

        fun destroy() {
            runCatching {
                webView.stopLoading()
                webView.destroy()
            }
        }
    }

    companion object {
        private const val TAG = "CaptchaSolver"
        private const val POLL_MS = 500L
        private const val AUTO_TIMEOUT_MS = 15_000L
        private const val IMAGE_TIMEOUT_MS = 15_000L
        private const val OUTCOME_TIMEOUT_MS = 15_000L

        private fun q(s: String) = JsonPrimitive(s).toString()

        private const val XPATH_FN =
            "function X(p){if(!p)return null;try{return document.evaluate(p,document,null,XPathResult.FIRST_ORDERED_NODE_TYPE,null).singleNodeValue}catch(e){return null}}"

        /** 验证页是否还在。返回 JSON 字符串 {ready, hit}。 */
        fun detectScript(cfg: AntiCrawlerConfig): String {
            val value = cfg.captchaDetectValue.trim()
            return """
                (function(){$XPATH_FN
                  var html=document.documentElement?document.documentElement.outerHTML:'';
                  var v=${q(value)}, hit=false, t=${cfg.detectKind};
                  if(t==2){hit=v?html.indexOf(v)>=0:false}
                  else if(t==3){try{hit=v?new RegExp(v,'is').test(html):false}catch(e){}}
                  else{hit=!!(v?X(v):(X(${q(cfg.captchaImage)})||X(${q(cfg.captchaButton)})))}
                  return JSON.stringify({ready:document.readyState!=='loading'&&!!document.body,hit:hit});
                })()
            """.trimIndent()
        }

        /** 取验证码图片：优先画布导出（同源），失败时返回 url: 前缀的地址。 */
        fun imageScript(xpath: String): String = """
            (function(){$XPATH_FN
              var n=X(${q(xpath)}); if(!n) return '';
              if(n.tagName==='CANVAS'){try{return n.toDataURL('image/png')}catch(e){return ''}}
              var src=n.getAttribute('src')||'';
              if(src.indexOf('data:image')===0) return src;
              if(!n.complete||!n.naturalWidth) return '';
              try{var c=document.createElement('canvas');c.width=n.naturalWidth;c.height=n.naturalHeight;
                c.getContext('2d').drawImage(n,0,0);return c.toDataURL('image/png')}catch(e){return 'url:'+n.src}
            })()
        """.trimIndent()

        fun focusScript(inputXpath: String): String = """
            (function(){$XPATH_FN var i=X(${q(inputXpath)}); if(i){try{i.focus();i.click()}catch(e){}} return '';})()
        """.trimIndent()

        fun clickScript(buttonXpath: String): String = """
            (function(){$XPATH_FN var b=X(${q(buttonXpath)}); if(!b) return 'false'; b.click(); return 'true';})()
        """.trimIndent()

        fun submitScript(cfg: AntiCrawlerConfig, code: String): String = """
            (function(code){$XPATH_FN
              var i=X(${q(cfg.captchaInput)})||document.querySelector('input[type=text],input:not([type])');
              if(i){i.focus();try{Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(i,code)}catch(e){i.value=code}
                i.dispatchEvent(new Event('input',{bubbles:true}));i.dispatchEvent(new Event('change',{bubbles:true}));}
              var b=X(${q(cfg.captchaButton)});
              if(b){b.click();return 'click'}
              var f=i&&i.form; if(f){if(f.requestSubmit)f.requestSubmit();else f.submit();return 'submit'}
              return 'none';
            })(${q(code)})
        """.trimIndent()
    }
}
