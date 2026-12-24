package com.panpan.tsukimi.data.resolve

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.fetchText
import com.panpan.tsukimi.data.rule.JsonPathLite
import com.panpan.tsukimi.data.rule.JsonPathLite.asText
import com.panpan.tsukimi.data.rule.KazumiRule
import com.panpan.tsukimi.data.rule.PlaybackApiConfig
import com.panpan.tsukimi.data.rule.RuleEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.net.URI
import java.net.URLDecoder

/** 解析得到的可直接交给播放器的视频流。 */
data class ResolvedStream(
    val url: String,
    val headers: Map<String, String>,
    val isHls: Boolean,
    val resolvedAt: Long = System.currentTimeMillis(),
    val elapsedMs: Long = 0,
    /** 非 GET 接口返回的播放列表只在本次播放使用，不能重新 GET 该地址。 */
    val playlist: String? = null,
)

class SniffException(message: String) : Exception(message)

/** 后台体检的嗅探被前台解析抢占。 */
class SniffPreemptedException : Exception("让给前台解析")

/**
 * 用无界面 WebView 打开播放页，从网络请求与页面脚本中嗅探 m3u8/mp4 地址。
 *
 * 加速手段：屏蔽图片/字体/样式表；最多 2 个 WebView 并行（对冲解析）；WebView 复用。
 * 因为样式表被拦，页面上本该隐藏的登录弹窗会"露出来"，所以登录识别不看密码框。
 *
 * 后台体检（[background] = true）给前台让路：前台解析开始时取消正在进行的后台嗅探。
 */
class VideoSniffer(private val context: Context, private val http: OkHttpClient) {
    private val checker = StreamChecker(http)
    private val pool = ArrayDeque<SnifferWebView>()
    private val permits = Semaphore(MAX_PARALLEL)
    private val foreground = AtomicInteger(0)
    @Volatile
    private var lastForegroundAt = 0L
    private val backgroundJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()

    /** 前台（用户播放）已经空闲了多久；正在解析时为 0。后台体检据此决定什么时候跑。 */
    fun foregroundIdleMs(): Long =
        if (foreground.get() > 0) 0 else System.currentTimeMillis() - lastForegroundAt
    private val docStartSupported by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }

    /** 提前创建一个 WebView，首次解析不用等 WebView 内核初始化。 */
    suspend fun prewarm() = withContext(Dispatchers.Main) {
        if (pool.isEmpty()) pool.addLast(create())
    }

    /**
     * 解析播放页得到视频地址。[background] 为 true 时是后台体检：等前台空闲再开始，
     * 前台解析一来就被取消（抛出 [SniffPreemptedException]），稍后重试。
     */
    suspend fun resolve(pageUrl: String, rule: KazumiRule, timeoutMs: Long = 15_000, background: Boolean = false): ResolvedStream {
        if (background) return resolveInBackground(pageUrl, rule, timeoutMs)
        foreground.incrementAndGet()
        lastForegroundAt = System.currentTimeMillis()
        backgroundJobs.forEach { it.cancel() }
        try {
            return resolveNow(pageUrl, rule, timeoutMs)
        } finally {
            foreground.decrementAndGet()
            lastForegroundAt = System.currentTimeMillis()
        }
    }

    private suspend fun resolveInBackground(pageUrl: String, rule: KazumiRule, timeoutMs: Long): ResolvedStream {
        while (foreground.get() > 0) delay(1_000)
        return coroutineScope {
            val job = async { resolveNow(pageUrl, rule, timeoutMs) }
            backgroundJobs += job
            try {
                job.await()
            } catch (e: CancellationException) {
                // 被前台抢占（本协程仍在运行）：报给调用方稍后重试；否则是调用方自己取消了
                if (isActive) throw SniffPreemptedException() else throw e
            } finally {
                backgroundJobs -= job
            }
        }
    }

    private suspend fun resolveNow(pageUrl: String, rule: KazumiRule, timeoutMs: Long): ResolvedStream {
        rule.playbackApiConfig?.let { api ->
            return withTimeoutOrNull(timeoutMs) { resolvePlaybackApi(pageUrl, rule, api) }
                ?: throw SniffException("播放接口超时（${timeoutMs / 1000}s）")
        }
        // 播放页地址本身就是直链，或在参数里夹带直链（部分 API 规则如此）
        MediaUrls.directOrEmbedded(pageUrl)?.let { media ->
            val stream = ResolvedStream(media, headersFor(rule, pageUrl), MediaUrls.isHls(media))
            when (val v = checker.check(stream)) {
                is StreamChecker.Verdict.Ok -> return v.stream.also { logChecked(rule, v) }
                StreamChecker.Verdict.Unknown -> return stream
                is StreamChecker.Verdict.Bad -> Log.d(TAG, "[${rule.name}] 页面直链不可用（${v.reason}），改为嗅探页面")
            }
        }
        // 快速通道与 WebView 赛跑：MacCMS 站点常把当前集直链写在页面的 player_aaaa 里，
        // 命中时无需等待 WebView 加载整页脚本。
        return coroutineScope {
            val started = System.currentTimeMillis()
            val result = CompletableDeferred<ResolvedStream>()
            val fast = launch(Dispatchers.IO) {
                runCatching { withTimeout(6_000) { htmlFastPath(pageUrl, rule) } }.getOrNull()
                    ?.let { result.complete(it.copy(elapsedMs = System.currentTimeMillis() - started)) }
            }
            val web = launch {
                // 给快速通道一点先手，减少低端盒子上不必要的 WebView 负载
                withTimeoutOrNull(FAST_HEADSTART_MS) { fast.join() }
                if (result.isCompleted) return@launch
                try {
                    result.complete(sniff(pageUrl, rule, timeoutMs))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fast.join()
                    result.completeExceptionally(e)
                }
            }
            try {
                result.await()
            } finally {
                fast.cancel()
                web.cancel()
            }
        }
    }

    private suspend fun resolvePlaybackApi(pageUrl: String, rule: KazumiRule, api: PlaybackApiConfig): ResolvedStream {
        val started = System.currentTimeMillis()
        val headers = headersFor(rule, rule.baseUrl)
        val request = Request.Builder().url(pageUrl).header("Accept", "application/json")
            .apply {
                headers.forEach { (name, value) -> header(name, value) }
                api.headers.forEach { (name, value) -> header(name, value) }
            }.build()
        val raw = http.fetchText(request)
        val json = AppJson.parseToJsonElement(raw)
        val urls = JsonPathLite.read(json, api.urlListPath)
            .map { RuleEngine.normalizeUrl(rule.baseUrl, it.asText()) }
            .filter { it.isNotBlank() && !MediaUrls.isAd(it) }
            .distinct()
        var rejected: String? = null
        for (url in urls) {
            val stream = ResolvedStream(url, headers, MediaUrls.isHls(url))
            val playable = when (val verdict = checker.check(stream)) {
                is StreamChecker.Verdict.Ok -> verdict.stream.also { logChecked(rule, verdict) }
                StreamChecker.Verdict.Unknown -> stream
                is StreamChecker.Verdict.Bad -> {
                    rejected = verdict.reason
                    continue
                }
            }
            return playable.copy(elapsedMs = System.currentTimeMillis() - started)
        }
        throw SniffException(rejected?.let { "播放线路不可用：$it" } ?: "播放接口没有返回可用线路")
    }

    private suspend fun sniff(pageUrl: String, rule: KazumiRule, timeoutMs: Long): ResolvedStream =
        permits.withPermit {
            val started = System.currentTimeMillis()
            val result = CompletableDeferred<ResolvedStream>()
            val view = withContext(Dispatchers.Main) { obtain() }
            var currentSession: SnifferWebView.Session? = null
            try {
                val s = withContext(Dispatchers.Main) { view.start(pageUrl, rule, result, started) }
                currentSession = s
                coroutineScope {
                    // 页面提示要登录：再等一小会儿，还没拿到视频就放弃，不用干等到超时
                    val watcher = launch {
                        while (!result.isCompleted) {
                            delay(500)
                            val hint = s.loginHint ?: continue
                            if (System.currentTimeMillis() - hint.second < LOGIN_GRACE_MS) continue
                            val error = hint.first == "error"
                            Log.d(TAG, "[${rule.name}] ${if (error) "播放页报错" else "页面要求登录"}（${hint.first}），跳过")
                            result.completeExceptionally(SniffException(if (error) "播放页报错（站点暂时不可用）" else "需要登录才能播放"))
                        }
                    }
                    try {
                        withTimeout(timeoutMs) { result.await() }
                    } finally {
                        watcher.cancel()
                    }
                }
            } catch (e: TimeoutCancellationException) {
                // 到点时还有地址在校验：先交给播放器（真不能播，播放器报错后会自动换源），不要白白判超时
                currentSession?.checking?.firstOrNull()?.let { p ->
                    Log.d(TAG, "[${rule.name}] 校验未完成，直接使用: ${p.url}")
                    return@withPermit p.copy(elapsedMs = System.currentTimeMillis() - started)
                }
                val rejected = currentSession?.lastRejected
                throw SniffException(if (rejected != null) "找到的地址不可用：$rejected" else "解析超时（${timeoutMs / 1000}s）")
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { recycle(view) }
            }
        }

    /** 读取 MacCMS 的 player_aaaa（encrypt 0/1/2），是直链就直接返回。 */
    private suspend fun htmlFastPath(pageUrl: String, rule: KazumiRule): ResolvedStream? {
        val req = Request.Builder().url(pageUrl)
            .header("User-Agent", rule.userAgent.ifBlank { Http.BROWSER_UA })
            .apply { rule.referer.ifBlank { rule.baseUrl }.takeIf { it.isNotBlank() }?.let { header("Referer", it) } }
            .build()
        val html = http.fetchText(req)
        val url = MediaUrls.fromMacCmsPlayer(html) ?: return null
        Log.d(TAG, "[${rule.name}] 快速通道命中: $url")
        val stream = ResolvedStream(url, headersFor(rule, pageUrl), MediaUrls.isHls(url))
        return when (val v = checker.check(stream)) {
            is StreamChecker.Verdict.Ok -> v.stream.also { logChecked(rule, v) }
            StreamChecker.Verdict.Unknown -> stream
            is StreamChecker.Verdict.Bad -> {
                Log.d(TAG, "[${rule.name}] 快速通道地址不可用（${v.reason}），交给 WebView")
                null
            }
        }
    }

    fun releaseAll() {
        pool.forEach { runCatching { it.webView.destroy() } }
        pool.clear()
    }

    private fun obtain(): SnifferWebView = pool.removeFirstOrNull() ?: create()

    private fun recycle(view: SnifferWebView) {
        view.stop()
        if (pool.size < MAX_PARALLEL) pool.addLast(view) else runCatching { view.webView.destroy() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): SnifferWebView {
        val wv = WebView(context.applicationContext)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            blockNetworkImage = true
            loadsImagesAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        // 给无界面 WebView 赋予标准 1280×720 视口尺寸，确保播放器 iframe 与可见性判断准确
        wv.measure(
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        wv.layout(0, 0, 1280, 720)
        val sv = SnifferWebView(wv)
        wv.addJavascriptInterface(sv.bridge, "TsukimiBridge")
        if (docStartSupported) {
            runCatching { WebViewCompat.addDocumentStartJavaScript(wv, HOOK_SCRIPT, setOf("*")) }
        }
        return sv
    }

    private fun logChecked(rule: KazumiRule, v: StreamChecker.Verdict.Ok) {
        Log.d(TAG, "[${rule.name}] 校验通过（${v.note}，${if (v.stream.isHls) "HLS" else "文件"}）")
    }

    private fun headersFor(rule: KazumiRule, referer: String?): Map<String, String> = buildMap {
        put("User-Agent", rule.userAgent.ifBlank { Http.BROWSER_UA })
        val ref = rule.referer.ifBlank { referer.orEmpty() }
        if (ref.isNotBlank()) put("Referer", ref)
    }

    private inner class SnifferWebView(val webView: WebView) {
        val bridge = Bridge()
        @Volatile
        private var session: Session? = null

        inner class Session(
            val pageUrl: String,
            val rule: KazumiRule,
            val result: CompletableDeferred<ResolvedStream>,
            val started: Long,
        ) {
            private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            private val seen = java.util.Collections.synchronizedSet(HashSet<String>())

            /** 本次嗅探中被校验否决的最后一个原因（超时时用来给出更准确的提示）。 */
            @Volatile
            var lastRejected: String? = null

            /** 页面（或其中的播放器 iframe）提示需要登录：原因 + 时间。 */
            @Volatile
            var loginHint: Pair<String, Long>? = null

            /** 已找到、还在校验的地址（超时时取最早的一个兜底）。 */
            val checking = java.util.concurrent.CopyOnWriteArrayList<ResolvedStream>()

            fun report(rawUrl: String, referer: String?, source: String) {
                if (result.isCompleted) return
                // DOM 已经给出了最终视频地址；站内代理的 url 参数可能不能直接访问。
                val media = if (source.startsWith("js")) rawUrl else MediaUrls.directOrEmbedded(rawUrl) ?: return
                if (!media.startsWith("http") || MediaUrls.isAd(media)) return
                if (!seen.add(media)) return
                Log.d(TAG, "[${rule.name}] 命中($source): $media")
                val stream = ResolvedStream(
                    url = media,
                    headers = headersFor(rule, referer ?: pageUrl),
                    isHls = MediaUrls.isHls(media) || source.contains("m3u8"),
                )
                // 先探一口再交出去：网页/错误地址直接丢弃，页面会继续加载，等下一个候选
                checking += stream
                sessionScope.launch {
                    val v = checker.check(stream)
                    if (result.isCompleted) return@launch
                    val ok = when (v) {
                        is StreamChecker.Verdict.Ok -> v.stream.also { logChecked(rule, v) }
                        StreamChecker.Verdict.Unknown -> stream.also { Log.d(TAG, "[${rule.name}] 校验无结论，直接使用: $media") }
                        is StreamChecker.Verdict.Bad -> {
                            Log.d(TAG, "[${rule.name}] 丢弃（${v.reason}）: $media")
                            lastRejected = v.reason
                            checking.removeAll { it.url == media }
                            return@launch
                        }
                    }
                    result.complete(ok.copy(elapsedMs = System.currentTimeMillis() - started))
                }
            }

            fun onPlaylist(url: String, body: String, referer: String?) {
                if (result.isCompleted || !CapturedPlaylist.valid(url, body) || MediaUrls.isAd(url)) return
                val stream = ResolvedStream(url, headersFor(rule, referer ?: pageUrl), isHls = true,
                    elapsedMs = System.currentTimeMillis() - started, playlist = body)
                if (result.complete(stream)) Log.d(TAG, "[${rule.name}] 使用页面返回的 HLS 播放列表")
            }

            fun onLogin(kind: String?, frameUrl: String?) {
                if (result.isCompleted || loginHint != null) return
                Log.d(TAG, "登录提示(${kind}) 来自 ${frameUrl?.take(120)}")
                loginHint = (kind ?: "?") to System.currentTimeMillis()
            }

            fun cancel() {
                sessionScope.cancel()
            }
        }

        inner class Bridge {
            @JavascriptInterface
            fun onMedia(url: String?, kind: String?, frameUrl: String?) {
                val u = url ?: return
                session?.report(u, frameUrl, "js-${kind ?: "?"}")
            }

            @JavascriptInterface
            fun onPlaylist(url: String?, body: String?, frameUrl: String?) {
                if (url != null && body != null) session?.onPlaylist(url, body, frameUrl)
            }

            @JavascriptInterface
            fun onLogin(kind: String?, frameUrl: String?) {
                val f = frameUrl.orEmpty()
                if (MediaUrls.isAd(f) || MediaUrls.isNonPlayerWidget(f)) return
                session?.onLogin(kind, frameUrl)
            }
        }

        fun start(pageUrl: String, rule: KazumiRule, result: CompletableDeferred<ResolvedStream>, started: Long): Session {
            session?.cancel()
            val s = Session(pageUrl, rule, result, started)
            session = s
            webView.settings.userAgentString = rule.userAgent.ifBlank { Http.BROWSER_UA }
            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url.toString()
                    if (MediaUrls.isBlockedResource(url)) return EMPTY()
                    if (com.panpan.tsukimi.BuildConfig.DEBUG) Log.v("SnifferNet", "[${rule.name}] ${request.method} ${url.take(200)}")
                    if (request.method == "GET" && MediaUrls.directOrEmbedded(url) != null) {
                        s.report(url, request.requestHeaders["Referer"] ?: request.requestHeaders["referer"], "net")
                        // 已拿到地址：不让页面继续下载视频数据
                        if (MediaUrls.isDirect(url) && s.result.isCompleted) return EMPTY()
                    }
                    return null
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme ?: return true
                    return scheme != "http" && scheme != "https"
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    if (!docStartSupported) view.evaluateJavascript(HOOK_SCRIPT, null)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (!docStartSupported) view.evaluateJavascript(HOOK_SCRIPT, null)
                }
            }
            val headers = buildMap {
                if (rule.referer.isNotBlank()) put("Referer", rule.referer)
            }
            webView.loadUrl(pageUrl, headers)
            return s
        }

        fun stop() {
            session?.cancel()
            session = null
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
            }
        }
    }

    companion object {
        private const val TAG = "VideoSniffer"
        private const val MAX_PARALLEL = 2
        private const val FAST_HEADSTART_MS = 900L
        /** 看到登录提示后再等多久（有的站点先弹登录框、随后仍会加载试看片段）。 */
        private const val LOGIN_GRACE_MS = 4_000L

        private fun EMPTY() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

        /** 在页面及所有 iframe 中注入：Hook XHR/fetch 识别 m3u8 响应，监听 video/source 的 src。 */
        val HOOK_SCRIPT = """
            (function(){
              if (window.__tsukimiHooked) return; window.__tsukimiHooked = true;
              var B = window.TsukimiBridge; if (!B) return;
              function abs(u){ try { return new URL(u, location.href).href } catch(e){ return String(u) } }
              function report(u, kind){ try { if (!u) return; u = String(u); if (u.indexOf('blob:')===0 || u.indexOf('data:')===0) return; B.onMedia(abs(u), kind, location.href) } catch(e){} }
              var maxPlaylist = ${CapturedPlaylist.MAX_CHARS};
              function playlist(url, method, text, kind) {
                if (!text || text.length > maxPlaylist || text.trimStart().indexOf('#EXTM3U') !== 0) return;
                if (method === 'GET') report(url, kind);
                else try { B.onPlaylist(abs(url), text, location.href); } catch(e){}
              }
              try {
                var _open = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function(m, u){
                  this.__tsu = u;
                  this.__tsm = String(m || 'GET').toUpperCase();
                  if (!this.__tsObserved) this.addEventListener('load', function(){
                    try {
                      var url = this.responseURL || this.__tsu, method = this.__tsm;
                      if (this.responseType === '' || this.responseType === 'text') {
                        playlist(url, method, this.responseText, 'xhr-m3u8');
                      } else if (method !== 'GET' && this.responseType === 'arraybuffer' && this.response.byteLength <= maxPlaylist) {
                        playlist(url, method, new TextDecoder().decode(this.response), 'xhr-m3u8');
                      } else if (method !== 'GET' && this.responseType === 'blob' && this.response.size <= maxPlaylist) {
                        this.response.text().then(function(t){ playlist(url, method, t, 'xhr-m3u8'); }).catch(function(){});
                      }
                    } catch(e){}
                  });
                  this.__tsObserved = true;
                  return _open.apply(this, arguments);
                };
              } catch(e){}
              try {
                if (window.fetch) {
                  var _fetch = window.fetch;
                  window.fetch = function(input, init){
                    var method = String((init && init.method) || (input && input.method) || 'GET').toUpperCase();
                    var p = _fetch.apply(this, arguments);
                    p.then(function(r){
                      try {
                        if (!r.ok) return;
                        var ct = (r.headers.get('content-type') || '').toLowerCase();
                        var hls = ct.indexOf('mpegurl') >= 0 || /\.m3u8(\?|#|$)/i.test(r.url);
                        if (method === 'GET' && hls) { report(r.url, 'fetch-m3u8'); return; }
                        if (Number(r.headers.get('content-length')) > maxPlaylist) return;
                        if (method === 'GET' && ct.indexOf('text') < 0 && ct.indexOf('octet') < 0) return;
                        // 限制读取量，不把整段视频复制到 WebView 内存。
                        var reader = r.clone().body.getReader(), decoder = new TextDecoder(), text = '';
                        function read(){
                          reader.read().then(function(chunk){
                            if (chunk.done) { playlist(r.url, method, text + decoder.decode(), 'fetch-m3u8'); return; }
                            text += decoder.decode(chunk.value, {stream:true});
                            if (text.length > maxPlaylist || (text.trimStart().length >= 7 && text.trimStart().indexOf('#EXTM3U') !== 0)) {
                              reader.cancel().catch(function(){}); return;
                            }
                            read();
                          }).catch(function(){});
                        }
                        read();
                      } catch(e){}
                    }).catch(function(){});
                    return p;
                  };
                }
              } catch(e){}
              function scanVideo(v){
                var s = v.getAttribute('src') || v.currentSrc || '';
                if (s && s.indexOf('blob:') !== 0) { report(v.src || s, 'video'); return; }
                var ss = v.getElementsByTagName('source');
                for (var i = 0; i < ss.length; i++) { var x = ss[i].getAttribute('src'); if (x && x.indexOf('blob:') !== 0) { report(ss[i].src || x, 'source'); return; } }
              }
              function scanAll(){ var vs = document.getElementsByTagName('video'); for (var i = 0; i < vs.length; i++) scanVideo(vs[i]); }
              function start(){
                scanAll();
                try {
                  new MutationObserver(function(ms){
                    ms.forEach(function(m){
                      if (m.type === 'attributes' && m.target.nodeName === 'VIDEO') scanVideo(m.target);
                      if (m.addedNodes) for (var i = 0; i < m.addedNodes.length; i++) {
                        var n = m.addedNodes[i];
                        if (n.nodeName === 'VIDEO') scanVideo(n);
                        else if (n.querySelectorAll) { var vs = n.querySelectorAll('video'); for (var j = 0; j < vs.length; j++) scanVideo(vs[j]); }
                      }
                    });
                  }).observe(document.documentElement || document, {childList: true, subtree: true, attributes: true, attributeFilter: ['src']});
                } catch(e){}
              }
              if (document.documentElement) start(); else document.addEventListener('DOMContentLoaded', start);
              // 登录墙 / 错误页：只看顶层页面，并且页面上还没有播放器（video / iframe）。
              // 评论区等 iframe 里的"登录后评论"不算；不看密码框——样式表被拦截时，本该隐藏的登录弹窗也会显示出来。
              function loginHint(){
                try {
                  var isTop = false;
                  try { isTop = (window === window.top); } catch(e){}
                  if (!isTop) return '';
                  var path = location.pathname + location.search + location.hash;
                  if (/(^|[\/#?=_-])(login|signin|sign-in|passport)([\/#?._-]|$)/i.test(path)) return 'url';
                  if (document.querySelector('video, iframe[src]')) return '';
                  var t = (document.body && document.body.innerText || '').slice(0, 20000);
                  if (/请先登[录入]|登[录入]后?(才能|即可|方可)?(观看|播放|继续观看)|登[录入]可见|会员(专享|才能观看|可看)|(sign|log) ?in to (watch|continue)/i.test(t)) return 'text';
                  if (/页面(暂时)?不可用|页面不存在|视频不存在|资源不存在|视频已下架|404 not found|page not found/i.test(t)) return 'error';
                } catch(e){}
                return '';
              }
              var loginChecks = 0;
              function pollLogin(){
                var h = loginHint();
                if (h) { try { B.onLogin(h, location.href) } catch(e){} return; }
                if (++loginChecks < 8) setTimeout(pollLogin, 2000);
              }
              setTimeout(pollLogin, 2500);
            })();
        """.trimIndent()
    }
}

/** 视频地址识别与资源屏蔽规则。 */
object MediaUrls {
    private val direct = Regex("(?i)^https?://[^\\s?#]+\\.(m3u8|mp4|flv|m4v|mkv|webm)(?:[?#].*)?$")
    private val directInPath = Regex("(?i)\\.m3u8(?:/|$)")
    private val blockedExt = Regex("(?i)\\.(png|jpe?g|gif|webp|ico|bmp|svg|woff2?|ttf|otf|eot|css)(?:[?#]|$)")
    private val adHosts = listOf(
        "googleads", "googlesyndication", "doubleclick", "adtrafficquality", "google-analytics",
        "googletagmanager", "cnzz.com", "hm.baidu.com", "umeng", "prestrain.html",
    )
    private val widgetHosts = listOf(
        "disqus.com", "changyan.sohu.com", "gitalk", "valine", "twikoo", "livere.com", "utteranc.es", "giscus.app",
    )

    fun isHls(url: String) = url.contains(".m3u8", ignoreCase = true) || url.contains("m3u8", ignoreCase = true)

    /** 只看路径部分：查询参数里带 .m3u8 的（如 player.php?url=xx.m3u8）是播放页，不是直链。 */
    fun isDirect(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?')
        return (direct.matches(url) || directInPath.containsMatchIn(path)) && !url.contains(".ts?") && !isAd(url)
    }

    fun isAd(url: String): Boolean = adHosts.any { url.contains(it, ignoreCase = true) }

    fun isNonPlayerWidget(url: String): Boolean = widgetHosts.any { url.contains(it, ignoreCase = true) }

    fun isBlockedResource(url: String): Boolean = blockedExt.containsMatchIn(url) || isAd(url)

    private val macCmsPlayer = Regex("player_aaaa\\s*=\\s*(\\{.*?\\})\\s*;?\\s*</script>", RegexOption.DOT_MATCHES_ALL)

    /** 解析 MacCMS 页面里的 player_aaaa，返回当前集直链（非直链返回 null）。 */
    fun fromMacCmsPlayer(html: String): String? {
        val json = macCmsPlayer.find(html)?.groupValues?.get(1) ?: return null
        val obj = runCatching { AppJson.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
        var url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (url.isEmpty()) return null
        val encrypt = (obj["encrypt"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        url = when (encrypt) {
            1 -> runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
            2 -> url.decodeBase64()?.utf8()?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) } ?: return null
            else -> url
        }
        url = url.replace("\\/", "/")
        return url.takeIf { it.startsWith("http") && isDirect(it) }
    }

    /** 直链，或者查询参数里夹带的直链（旧版播放器 iframe 常见写法）。 */
    fun directOrEmbedded(url: String): String? {
        if (isDirect(url)) return url
        if (url.substringBefore('?').trimEnd('/').endsWith("/__video_proxy__") &&
            (url.startsWith("https://") || url.startsWith("http://")) && !isAd(url)) return url
        val query = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
        for (pair in query.split('&')) {
            val v = pair.substringAfter('=', "")
            if (v.isEmpty()) continue
            val decoded = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            if (decoded.startsWith("http") && direct.matches(decoded) && !isAd(decoded)) return decoded
        }
        return null
    }
}
