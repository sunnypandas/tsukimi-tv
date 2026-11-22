package com.panpan.tsukimi.server

import android.content.Context
import android.util.Log
import com.panpan.tsukimi.BuildConfig
import com.panpan.tsukimi.core.AppJson
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.random.Random

/** 手机控制台发来的指令。 */
sealed interface ConsoleEvent {
    data class BangumiToken(val token: String) : ConsoleEvent
    data class Dandan(val appId: String, val appSecret: String) : ConsoleEvent
    data class Search(val keyword: String) : ConsoleEvent
    data class RuleRepo(val url: String) : ConsoleEvent
    data class RuleJson(val json: String) : ConsoleEvent
}

/**
 * 局域网网页控制台：电视上显示二维码，手机扫码后在网页里粘贴令牌、输入搜索词、添加规则。
 * 访问需要携带随机口令 k，避免同一局域网内的其他设备误操作。
 */
class RemoteConsole(private val context: Context) {
    private val pin: String = (100000 + Random.nextInt(900000)).toString()
    private var server: Server? = null

    private val _events = MutableSharedFlow<ConsoleEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ConsoleEvent> = _events.asSharedFlow()

    private val _address = MutableStateFlow<String?>(null)
    /** 带口令的完整地址，用于生成二维码；null 表示未启动或没有局域网。 */
    val address: StateFlow<String?> = _address.asStateFlow()

    /** 网页上显示的状态行，由应用层提供。 */
    var statusProvider: () -> Map<String, String> = { emptyMap() }

    fun start() {
        if (server != null) {
            refreshAddress()
            return
        }
        for (port in PORTS) {
            try {
                val s = Server(port)
                s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
                server = s
                refreshAddress()
                Log.i(TAG, "控制台已启动: ${_address.value}")
                return
            } catch (e: Exception) {
                Log.w(TAG, "端口 $port 不可用: ${e.message}")
            }
        }
    }

    /** 当前地址（调试时打印到日志，便于在电脑上访问调试通道）。 */
    fun debugAddress(): String? = _address.value?.replace("/?k=", "/debug?k=")

    fun refreshAddress() {
        val port = server?.listeningPort ?: return
        _address.value = lanIp()?.let { "http://$it:$port/?k=$pin" }
    }

    fun stop() {
        server?.stop()
        server = null
        _address.value = null
    }

    private fun lanIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedBy { if (it.name.startsWith("eth")) 0 else if (it.name.startsWith("wlan")) 1 else 2 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private inner class Server(port: Int) : NanoHTTPD(port) {
        override fun serve(session: IHTTPSession): Response {
            val k = session.parameters["k"]?.firstOrNull() ?: session.headers["x-k"]
            if (k != pin) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "请扫描电视上的二维码访问")
            return when {
                session.method == Method.GET && session.uri == "/" -> {
                    val html = context.assets.open("console.html").bufferedReader().use { it.readText() }
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
                }
                session.method == Method.GET && session.uri == "/api/status" -> {
                    val obj = JsonObject(statusProvider().mapValues { JsonPrimitive(it.value) })
                    json(obj.toString())
                }
                session.method == Method.POST && session.uri.startsWith("/api/") -> handlePost(session)
                BuildConfig.DEBUG && session.uri.startsWith("/debug") -> handleDebug(session)
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "not found")
            }
        }

        private fun handlePost(session: IHTTPSession): Response {
            val files = HashMap<String, String>()
            session.parseBody(files)
            val body = files["postData"].orEmpty()
            val obj = runCatching { AppJson.parseToJsonElement(body) as JsonObject }.getOrNull()
                ?: return json("""{"ok":false,"msg":"请求格式错误"}""")
            fun s(key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val event = when (session.uri) {
                "/api/bangumi-token" -> s("token").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.BangumiToken(it) }
                "/api/dandan" -> if (s("appId").isNotEmpty() && s("appSecret").isNotEmpty()) ConsoleEvent.Dandan(s("appId"), s("appSecret")) else null
                "/api/search" -> s("keyword").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.Search(it) }
                "/api/rule-repo" -> ConsoleEvent.RuleRepo(s("url"))
                "/api/rule-json" -> s("json").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.RuleJson(it) }
                else -> null
            } ?: return json("""{"ok":false,"msg":"内容为空"}""")
            _events.tryEmit(event)
            return json("""{"ok":true,"msg":"已发送到电视"}""")
        }

        /** 调试通道（仅 debug 包）：/debug 页面、截屏、按键、日志。 */
        private fun handleDebug(session: IHTTPSession): Response {
            fun p(key: String) = session.parameters[key]?.firstOrNull()
            return when (session.uri) {
                "/debug" -> {
                    val html = context.assets.open("debug.html").bufferedReader().use { it.readText() }
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
                }
                "/debug/screen.jpg" -> image(DebugBridge.screenshot(p("max")?.toIntOrNull() ?: 1280))
                "/debug/do" -> {
                    p("tap")?.split(",")?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 2 }
                        ?.let { DebugBridge.tap(it[0], it[1]) }
                    p("text")?.let { DebugBridge.text(it) }
                    p("long")?.split(":")?.let { DebugBridge.longPress(it[0], it.getOrNull(1)?.toLongOrNull() ?: 1000) }
                    p("keys")?.let { DebugBridge.keys(it.split(","), p("gap")?.toLongOrNull() ?: 180) }
                    Thread.sleep((p("wait")?.toLongOrNull() ?: 600).coerceIn(0, 30_000))
                    if (p("img") == "0") newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "ok")
                    else image(DebugBridge.screenshot(p("max")?.toIntOrNull() ?: 1280))
                }
                "/debug/logcat" -> newFixedLengthResponse(
                    Response.Status.OK, "text/plain; charset=utf-8",
                    DebugBridge.logcat(p("n")?.toIntOrNull() ?: 300, p("grep")),
                )
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "not found")
            }.apply { addHeader("Cache-Control", "no-store") }
        }

        private fun image(bytes: ByteArray?): Response =
            if (bytes == null) newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, MIME_PLAINTEXT, "no activity")
            else newFixedLengthResponse(Response.Status.OK, "image/jpeg", bytes.inputStream(), bytes.size.toLong())

        private fun json(text: String) = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", text)
    }

    companion object {
        private const val TAG = "RemoteConsole"
        private val PORTS = listOf(9978, 9979, 9980, 9981)
    }
}
