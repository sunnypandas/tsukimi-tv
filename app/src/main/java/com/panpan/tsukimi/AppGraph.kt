package com.panpan.tsukimi

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.panpan.tsukimi.core.Diagnostics
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.Updater
import com.panpan.tsukimi.data.sync.WebDavSync
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import com.panpan.tsukimi.data.bangumi.BangumiApi
import com.panpan.tsukimi.data.danmaku.DanmuApiClient
import com.panpan.tsukimi.data.danmaku.DanmuApiRepository
import com.panpan.tsukimi.data.danmaku.DanmakuProviderRepository
import com.panpan.tsukimi.data.danmaku.DanmakuRepository
import com.panpan.tsukimi.data.danmaku.DandanplayClient
import com.panpan.tsukimi.core.WebViewCookieJar
import com.panpan.tsukimi.data.resolve.CaptchaSolver
import com.panpan.tsukimi.data.resolve.VideoSniffer
import com.panpan.tsukimi.data.rule.RuleEngine
import com.panpan.tsukimi.data.rule.RuleRepository
import com.panpan.tsukimi.data.store.DanmakuProvider
import com.panpan.tsukimi.data.store.LocalData
import com.panpan.tsukimi.data.store.SettingsStore
import com.panpan.tsukimi.server.ConsoleEvent
import com.panpan.tsukimi.server.RemoteConsole
import com.panpan.tsukimi.source.RuleProber
import com.panpan.tsukimi.source.SourceFinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** 手写的轻量依赖容器，整个应用一份。 */
class AppGraph(val app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val http = Http.createClient(app.cacheDir)
    /** 访问片源站点用：与 WebView 共用 Cookie（验证码、登录在 WebView 里完成）。 */
    val siteHttp = http.newBuilder().cookieJar(WebViewCookieJar).build()
    val settings = SettingsStore(app, appScope)
    val local = LocalData(app.filesDir)
    val bangumi = BangumiApi(http) { settings.current.bangumiToken }
    val rules = RuleRepository(http, settings, app.filesDir)
    val engine = RuleEngine(siteHttp)
    val sniffer = VideoSniffer(app, siteHttp)
    val captcha = CaptchaSolver(app, http)
    val finder = SourceFinder(rules, engine, sniffer, local, captcha)
    val prober = RuleProber(rules, engine, sniffer, local)

    /** 正在播放视频（后台体检等任务据此让路）。 */
    val playing = MutableStateFlow(false)

    val webdav = WebDavSync(http, settings, local, rules)

    /** 播放页上报的当前播放信息（手机遥控页显示）。 */
    val nowPlaying = MutableStateFlow<NowPlaying?>(null)

    /** 手机遥控发来的播放指令，播放页收集执行。 */
    val playerCommands = MutableSharedFlow<ConsoleEvent.Player>(extraBufferCapacity = 16)

    /** 检查更新 / 下载进度的提示文字。 */
    val updateStatus = MutableStateFlow("")
    val dandan = DandanplayClient(http) {
        val s = settings.current
        when {
            s.dandanAppId.isNotBlank() && s.dandanAppSecret.isNotBlank() -> s.dandanAppId to s.dandanAppSecret
            BuildConfig.DANDAN_APP_ID.isNotBlank() && BuildConfig.DANDAN_APP_SECRET.isNotBlank() ->
                BuildConfig.DANDAN_APP_ID to BuildConfig.DANDAN_APP_SECRET
            else -> null
        }
    }
    val danmuApi = DanmuApiClient(http) {
        val s = settings.current
        s.danmuApiUrl.takeIf { it.isNotBlank() }?.let { it to s.danmuApiToken }
    }
    private val directDanmaku = DanmakuRepository(dandan, local.danmakuBindings)
    private val aggregateDanmaku = DanmuApiRepository(danmuApi, local.danmuApiBindings)
    val danmaku: DanmakuProviderRepository
        get() = when (settings.current.danmakuProvider) {
            DanmakuProvider.DANDANPLAY -> directDanmaku
            DanmakuProvider.DANMU_API -> aggregateDanmaku
        }
    val console = RemoteConsole(app)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** 全局轻提示。 */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _networkBack = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** 网络从断开恢复时发出，页面据此自动重新加载。 */
    val networkBack: SharedFlow<Unit> = _networkBack.asSharedFlow()

    private val _bangumiUpdated = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    /** Bangumi 收藏状态或单集进度更新时发出 subjectId，详情页/首页据此自动刷新。 */
    val bangumiUpdated: SharedFlow<Int> = _bangumiUpdated.asSharedFlow()

    fun notifyBangumiUpdated(subjectId: Int) {
        _bangumiUpdated.tryEmit(subjectId)
    }

    @Volatile
    private var pendingInstallApk: java.io.File? = null

    /** 调试包：探测当前播放番剧的全部片源（由播放器设置，调试遥控器触发）。 */
    @Volatile
    var debugProbe: (suspend () -> Unit)? = null

    /** 来自手机控制台、尚未处理的搜索词（首页消费后置空）。 */
    val pendingSearch = MutableStateFlow<String?>(null)

    /** 遥控器搜索键：首页切到搜索 Tab（首页消费后置回 false）。 */
    val openSearch = MutableStateFlow(false)

    /** 等搜索页出现后立即开始语音输入。 */
    val pendingVoice = MutableStateFlow(false)

    fun toast(msg: String) {
        _messages.tryEmit(msg)
    }

    private var started = false

    fun start() {
        if (started) return
        started = true
        console.stateProvider = { consoleState() }
        console.logsProvider = { Diagnostics.report(app, mapOf("规则" to rules.rules.value.joinToString { it.rule.name + if (it.state.enabled) "" else "(停用)" })) }
        appScope.launch(Dispatchers.IO) { console.start() }
        watchNetwork()
        appScope.launch { console.events.collect { handle(it) } }
        appScope.launch {
            settings.awaitLoaded()
            rules.awaitLoaded()
            val stale = System.currentTimeMillis() - settings.current.lastRuleSyncAt > 24 * 3600_000L
            if (rules.rules.value.isEmpty() || stale) syncRules(silent = rules.rules.value.isNotEmpty())
            rules.enableCaptchaRulesOnce(java.io.File(app.filesDir, "rules_captcha_v1"))
        }
        scheduleProbe()
        Diagnostics.lastCrashSummary(app)?.let { t ->
            appScope.launch {
                kotlinx.coroutines.delay(2500)
                toast("上次在 $t 异常退出了，可以在手机控制台下载诊断日志")
            }
        }
        appScope.launch {
            settings.awaitLoaded()
            local.awaitLoaded()
            rules.awaitLoaded()
            if (webdav.configured && settings.current.webdavAutoSync) {
                kotlinx.coroutines.delay(5000)
                webdav.sync()
            }
        }
        appScope.launch {
            kotlinx.coroutines.delay(1500)
            runCatching { sniffer.prewarm() }
        }
        if (BuildConfig.DEBUG) {
            // 调试包定期打印调试通道地址，便于从 Logcat 拿到
            appScope.launch {
                while (true) {
                    kotlinx.coroutines.delay(60_000)
                    Log.i("TsukimiDebug", "调试通道: ${console.debugAddress()}")
                }
            }
        }
    }

    /** 每天体检一次片源：启动 3 分钟后检查，距上次超过 20 小时就在后台跑（播放时暂停）。 */
    private fun scheduleProbe() {
        appScope.launch {
            while (true) {
                kotlinx.coroutines.delay(3 * 60_000L)
                val last = local.ruleHealth.value.values.maxOfOrNull { it.probeAt } ?: 0L
                if (System.currentTimeMillis() - last > 20 * 3600_000L && rules.rules.value.isNotEmpty()) {
                    runCatching { prober.runAll(playing) }
                }
                kotlinx.coroutines.delay(60 * 60_000L)
            }
        }
    }

    fun probeNow() {
        appScope.launch { runCatching { prober.runAll(playing) } }
    }

    private fun watchNetwork() {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        var lost = false
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    lost = true
                }

                override fun onAvailable(network: Network) {
                    if (!lost) return
                    lost = false
                    appScope.launch {
                        // 等新网络稳定一下再刷新
                        kotlinx.coroutines.delay(1500)
                        console.refreshAddress()
                        _networkBack.emit(Unit)
                        if (rules.rules.value.isEmpty()) syncRules(silent = true)
                    }
                }
            })
        }
    }

    suspend fun syncRules(silent: Boolean = false) {
        try {
            val r = rules.sync(installNew = true)
            if (r.mirror.isEmpty()) {
                if (!silent) toast("规则正在同步中…")
                return
            }
            // 规则内容有更新时丢弃已有的找源结果；首次安装时等待中的会话会自动继续
            if (r.updated > 0) finder.invalidate()
            if (!silent || r.installed + r.updated > 0) {
                toast("规则已同步（${r.mirror}）：新增 ${r.installed}，更新 ${r.updated}" + if (r.failed > 0) "，失败 ${r.failed}" else "")
            }
        } catch (e: Exception) {
            Log.w("AppGraph", "规则同步失败", e)
            if (!silent || rules.rules.value.isEmpty()) toast("规则同步失败：${e.message}")
        }
    }

    suspend fun loginBangumi(token: String) {
        try {
            val me = bangumi.me(token)
            settings.update { it.copy(bangumiToken = token, bangumiUsername = me.username, bangumiNickname = me.nickname) }
            toast("Bangumi 已登录：${me.nickname.ifBlank { me.username }}")
        } catch (e: Exception) {
            toast("令牌无效：${e.message}")
        }
    }

    suspend fun logoutBangumi() {
        settings.update { it.copy(bangumiToken = "", bangumiUsername = "", bangumiNickname = "") }
        toast("已退出 Bangumi")
    }

    private fun consoleState(): JsonObject = buildJsonObject {
        val s = settings.current
        put("danmakuProvider", s.danmakuProvider.name)
        put("danmuApiConfigured", danmuApi.configured)
        putJsonObject("status") {
            put("版本", BuildConfig.VERSION_NAME)
            put("Bangumi", if (s.bangumiLoggedIn) "已登录 ${s.bangumiNickname.ifBlank { s.bangumiUsername }}" else "未登录")
            val configured = if (danmaku.configured) "已配置" else "未配置"
            put("弹幕", "${s.danmakuProvider.displayName} · $configured")
            put("规则", "${rules.rules.value.count { it.state.enabled }}/${rules.rules.value.size} 启用")
            put("WebDAV", if (s.webdavUrl.isBlank()) "未设置" else webdav.status.value.ifBlank { "已设置" })
        }
        nowPlaying.value?.let { p ->
            putJsonObject("player") {
                put("title", p.title)
                put("episode", p.episode)
                put("position", p.positionMs)
                put("duration", p.durationMs)
                put("playing", p.playing)
                put("danmaku", s.danmaku.enabled)
            }
        }
        (captcha.state.value as? CaptchaSolver.State.NeedInput)?.let { c ->
            putJsonObject("captcha") {
                put("rule", c.rule)
                put("image", c.dataUrl)
                put("wrong", c.wrong)
            }
        }
        putJsonArray("captchaPending") { captcha.pending.value.keys.sorted().forEach { add(it) } }
        putJsonObject("webdav") {
            put("url", s.webdavUrl)
            put("user", s.webdavUser)
            put("hasPassword", s.webdavPassword.isNotEmpty())
            put("auto", s.webdavAutoSync)
        }
        put("updateUrl", s.updateUrl)
    }

    /** 退出播放页：开启自动同步时把观看记录推到 WebDAV（合并后上传）。 */
    fun onPlaybackClosed() {
        if (!webdav.configured || !settings.current.webdavAutoSync) return
        appScope.launch { webdav.sync() }
    }

    fun installApk(file: java.io.File) {
        if (!Updater.canInstall(app)) {
            pendingInstallApk = file
            toast("请先允许「月见」安装应用，授权返回后会自动继续")
            runCatching { Updater.install(app, file) }.onFailure { toast("无法打开授权界面：${it.message}") }
            return
        }
        pendingInstallApk = null
        runCatching { Updater.install(app, file) }.onFailure { toast("无法打开安装界面：${it.message}") }
    }

    /** 从“安装未知应用”授权页返回后，若权限已开启则自动继续挂起的安装。 */
    fun resumePendingInstall() {
        val apk = pendingInstallApk ?: return
        if (!apk.exists()) {
            pendingInstallApk = null
            return
        }
        if (Updater.canInstall(app)) {
            pendingInstallApk = null
            runCatching { Updater.install(app, apk) }.onFailure { toast("无法打开安装界面：${it.message}") }
        }
    }

    /** 读取更新清单；有新版本时下载并调起安装。 */
    fun checkUpdate(install: Boolean) {
        val url = settings.current.updateUrl.trim()
        if (url.isBlank()) {
            updateStatus.value = "还没有设置更新地址（在手机控制台填写），也可以直接在手机控制台上传安装包"
            return
        }
        appScope.launch {
            updateStatus.value = "正在检查更新…"
            try {
                val m = Updater.fetchManifest(http, url)
                if (!Updater.isNewer(m)) {
                    updateStatus.value = "已是最新版本（${BuildConfig.VERSION_NAME}）"
                    return@launch
                }
                if (!install) {
                    updateStatus.value = "有新版本 ${m.versionName}：${m.notes.take(60)}"
                    return@launch
                }
                val file = Updater.download(app, http, url, m) { pct -> updateStatus.value = "正在下载 ${m.versionName}… $pct%" }
                updateStatus.value = "下载完成，请确认安装 ${m.versionName}"
                installApk(file)
            } catch (e: Exception) {
                updateStatus.value = "检查更新失败：${e.message}"
            }
        }
    }

    private suspend fun handle(e: ConsoleEvent) {
        when (e) {
            is ConsoleEvent.BangumiToken -> loginBangumi(e.token)
            is ConsoleEvent.Dandan -> {
                settings.update { it.copy(dandanAppId = e.appId.trim(), dandanAppSecret = e.appSecret.trim()) }
                // 保存后马上试一次，直接告诉用户能不能用、为什么不能用
                val check = runCatching { dandan.searchAnime("葬送的芙莉莲") }
                toast(check.fold({ "弹弹play 凭证已保存，验证通过" }, { "弹弹play 凭证已保存，但验证失败：${it.message}" }))
            }
            is ConsoleEvent.DanmuApi -> {
                if (e.url.isBlank()) {
                    settings.update { it.copy(danmuApiUrl = "", danmuApiToken = "") }
                    toast("已清除聚合弹幕 API 配置")
                } else {
                    val url = DanmuApiClient.normalizeBaseUrl(e.url)
                    if (url == null) {
                        toast("请输入有效的 HTTP 或 HTTPS 弹幕 API 地址")
                        return
                    }
                    settings.update { it.copy(danmuApiUrl = url, danmuApiToken = e.token.trim()) }
                    val check = runCatching { danmuApi.searchAnime("葬送的芙莉莲") }
                    toast(check.fold({ "聚合弹幕 API 已保存，连接成功" }, { "聚合弹幕 API 已保存，连接失败：${it.message}" }))
                }
            }
            is ConsoleEvent.SetDanmakuProvider -> {
                settings.update { it.copy(danmakuProvider = e.provider) }
                toast("已选择${e.provider.displayName}")
            }
            is ConsoleEvent.Search -> pendingSearch.value = e.keyword
            is ConsoleEvent.RuleRepo -> {
                settings.update { it.copy(ruleRepoUrl = e.url) }
                syncRules()
            }
            is ConsoleEvent.Captcha -> captcha.submit(e.code)
            is ConsoleEvent.CaptchaStart -> rules.find(e.rule)?.let { captcha.begin(it) }
            is ConsoleEvent.Player -> playerCommands.tryEmit(e)
            is ConsoleEvent.WebDav -> {
                settings.update {
                    it.copy(
                        webdavUrl = e.url.trim(), webdavUser = e.user.trim(),
                        // 密码留空表示不修改
                        webdavPassword = e.password.ifEmpty { it.webdavPassword },
                    )
                }
                if (e.url.isBlank()) toast("已清除 WebDAV 设置") else {
                    val r = webdav.sync()
                    toast(r.fold({ "WebDAV 已连接：$it" }, { "WebDAV 连接失败：${it.message}" }))
                }
            }
            is ConsoleEvent.WebDavAction -> {
                val r = when (e.action) {
                    "restore" -> webdav.restore()
                    else -> webdav.backup()
                }
                toast(r.fold({ it }, { "WebDAV：${it.message}" }))
            }
            is ConsoleEvent.UpdateUrl -> {
                settings.update { it.copy(updateUrl = e.url.trim()) }
                if (e.url.isNotBlank()) checkUpdate(install = false)
            }
            is ConsoleEvent.InstallApk -> installApk(e.file)
            is ConsoleEvent.RuleJson -> try {
                val r = rules.importRule(e.json)
                finder.invalidate()
                toast("已导入规则：${r.name}")
            } catch (ex: Exception) {
                toast("规则导入失败：${ex.message}")
            }
        }
    }
}

/** 手机遥控页显示的播放信息。 */
data class NowPlaying(
    val title: String,
    val episode: String,
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
)
