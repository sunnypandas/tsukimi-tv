package com.panpan.tsukimi

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.data.bangumi.BangumiApi
import com.panpan.tsukimi.data.danmaku.DanmakuRepository
import com.panpan.tsukimi.data.danmaku.DandanplayClient
import com.panpan.tsukimi.data.resolve.VideoSniffer
import com.panpan.tsukimi.data.rule.RuleEngine
import com.panpan.tsukimi.data.rule.RuleRepository
import com.panpan.tsukimi.data.store.LocalData
import com.panpan.tsukimi.data.store.SettingsStore
import com.panpan.tsukimi.server.ConsoleEvent
import com.panpan.tsukimi.server.RemoteConsole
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
    val settings = SettingsStore(app, appScope)
    val local = LocalData(app.filesDir)
    val bangumi = BangumiApi(http) { settings.current.bangumiToken }
    val rules = RuleRepository(http, settings, app.filesDir)
    val engine = RuleEngine(http)
    val sniffer = VideoSniffer(app, http)
    val finder = SourceFinder(rules, engine, sniffer, local)
    val dandan = DandanplayClient(http) {
        val s = settings.current
        when {
            s.dandanAppId.isNotBlank() && s.dandanAppSecret.isNotBlank() -> s.dandanAppId to s.dandanAppSecret
            BuildConfig.DANDAN_APP_ID.isNotBlank() && BuildConfig.DANDAN_APP_SECRET.isNotBlank() ->
                BuildConfig.DANDAN_APP_ID to BuildConfig.DANDAN_APP_SECRET
            else -> null
        }
    }
    val danmaku = DanmakuRepository(dandan)
    val console = RemoteConsole(app)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** 全局轻提示。 */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _networkBack = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** 网络从断开恢复时发出，页面据此自动重新加载。 */
    val networkBack: SharedFlow<Unit> = _networkBack.asSharedFlow()

    /** 调试包：探测当前播放番剧的全部片源（由播放器设置，调试遥控器触发）。 */
    @Volatile
    var debugProbe: (suspend () -> Unit)? = null

    /** 来自手机控制台、尚未处理的搜索词（首页消费后置空）。 */
    val pendingSearch = MutableStateFlow<String?>(null)

    fun toast(msg: String) {
        _messages.tryEmit(msg)
    }

    private var started = false

    fun start() {
        if (started) return
        started = true
        console.statusProvider = {
            val s = settings.current
            mapOf(
                "Bangumi" to if (s.bangumiLoggedIn) "已登录 ${s.bangumiNickname.ifBlank { s.bangumiUsername }}" else "未登录",
                "弹幕" to if (dandan.configured) "已配置" else "未配置",
                "规则" to "${rules.rules.value.count { it.state.enabled }}/${rules.rules.value.size} 启用",
            )
        }
        appScope.launch(Dispatchers.IO) { console.start() }
        watchNetwork()
        appScope.launch { console.events.collect { handle(it) } }
        appScope.launch {
            val stale = System.currentTimeMillis() - settings.current.lastRuleSyncAt > 24 * 3600_000L
            if (rules.rules.value.isEmpty() || stale) syncRules(silent = rules.rules.value.isNotEmpty())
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

    private suspend fun handle(e: ConsoleEvent) {
        when (e) {
            is ConsoleEvent.BangumiToken -> loginBangumi(e.token)
            is ConsoleEvent.Dandan -> {
                settings.update { it.copy(dandanAppId = e.appId, dandanAppSecret = e.appSecret) }
                toast("弹弹play 凭证已保存")
            }
            is ConsoleEvent.Search -> pendingSearch.value = e.keyword
            is ConsoleEvent.RuleRepo -> {
                settings.update { it.copy(ruleRepoUrl = e.url) }
                syncRules()
            }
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
