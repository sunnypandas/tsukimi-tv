package com.panpan.tsukimi.server

import android.content.Context
import android.util.Log
import com.panpan.tsukimi.BuildConfig
import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.data.store.DanmakuProvider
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
import okio.ByteString.Companion.toByteString
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom

/** 手机控制台发来的指令。 */
sealed interface ConsoleEvent {
    data class BangumiToken(val token: String) : ConsoleEvent
    data class Dandan(val appId: String, val appSecret: String) : ConsoleEvent
    data class DanmuApi(val url: String, val token: String) : ConsoleEvent
    data class SetDanmakuProvider(val provider: DanmakuProvider) : ConsoleEvent
    data class Search(val keyword: String) : ConsoleEvent
    data class RuleRepo(val url: String) : ConsoleEvent
    data class RuleJson(val json: String) : ConsoleEvent
    /** 验证码：提交输入 / 开始验证某个站点。 */
    data class Captcha(val code: String) : ConsoleEvent
    data class CaptchaStart(val rule: String) : ConsoleEvent
    /** 遥控：toggle / seek（相对毫秒）/ seekTo（绝对毫秒）/ next / prev / danmaku / skipIntro。 */
    data class Player(val cmd: String, val value: Long) : ConsoleEvent
    data class WebDav(val url: String, val user: String, val password: String) : ConsoleEvent
    data class WebDavAction(val action: String) : ConsoleEvent
    data class UpdateUrl(val url: String) : ConsoleEvent
    data class InstallApk(val file: java.io.File) : ConsoleEvent
}

/**
 * 局域网网页控制台：电视上显示二维码，手机扫码后在网页里粘贴令牌、输入搜索词、添加规则。
 * 访问需要携带随机口令 k，避免同一局域网内的其他设备误操作。
 */
class RemoteConsole(private val context: Context) {
    private val pin: String = generateToken()
    private var server: Server? = null

    internal fun verifyToken(candidate: String?): Boolean {
        if (candidate.isNullOrEmpty()) return false
        return MessageDigest.isEqual(candidate.toByteArray(Charsets.UTF_8), pin.toByteArray(Charsets.UTF_8))
    }

    private val _events = MutableSharedFlow<ConsoleEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ConsoleEvent> = _events.asSharedFlow()

    private val _address = MutableStateFlow<String?>(null)
    /** 带口令的完整地址，用于生成二维码；null 表示未启动或没有局域网。 */
    val address: StateFlow<String?> = _address.asStateFlow()

    /** 网页轮询的状态（状态行、正在播放、验证码等），由应用层提供。 */
    var stateProvider: () -> JsonObject = { JsonObject(emptyMap()) }

    /** 诊断日志全文。 */
    var logsProvider: () -> String = { "" }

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
                Log.i(TAG, "控制台已启动: ${_address.value?.substringBefore('?')}")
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
            if (!verifyToken(k)) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "请扫描电视上的二维码访问")
            return when {
                session.method == Method.GET && session.uri == "/" -> {
                    val html = context.assets.open("console.html").bufferedReader().use { it.readText() }
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
                }
                session.method == Method.GET && session.uri == "/api/status" -> json(runCatching { stateProvider() }.getOrDefault(JsonObject(emptyMap())).toString())
                session.method == Method.GET && session.uri == "/api/logs" -> {
                    val text = runCatching { logsProvider() }.getOrElse { "导出失败：${it.message}" }
                    newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", text).apply {
                        addHeader("Content-Disposition", "attachment; filename=\"tsukimi-log.txt\"")
                    }
                }
                session.method == Method.POST && session.uri == "/api/upload-apk" -> handleUpload(session)
                session.method == Method.POST && session.uri.startsWith("/api/") -> handlePost(session)
                BuildConfig.DEBUG && session.uri.startsWith("/debug") ->
                    DebugHooks.serve(context, session) ?: newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "not found")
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
                "/api/danmu-api" -> (obj["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    ?.let { ConsoleEvent.DanmuApi(it, s("token")) }
                "/api/danmaku-provider" -> DanmakuProvider.entries.firstOrNull { it.name == s("provider") }
                    ?.let { ConsoleEvent.SetDanmakuProvider(it) }
                "/api/search" -> s("keyword").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.Search(it) }
                "/api/rule-repo" -> ConsoleEvent.RuleRepo(s("url"))
                "/api/rule-json" -> s("json").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.RuleJson(it) }
                "/api/captcha" -> s("code").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.Captcha(it) }
                "/api/captcha-start" -> s("rule").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.CaptchaStart(it) }
                "/api/player" -> s("cmd").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.Player(it, s("value").toDoubleOrNull()?.toLong() ?: 0L) }
                "/api/webdav" -> ConsoleEvent.WebDav(s("url"), s("user"), (obj["password"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                "/api/webdav-action" -> s("action").takeIf { it.isNotEmpty() }?.let { ConsoleEvent.WebDavAction(it) }
                "/api/update-url" -> ConsoleEvent.UpdateUrl(s("url"))
                else -> null
            } ?: return json("""{"ok":false,"msg":"内容为空"}""")
            _events.tryEmit(event)
            val msg = if (event is ConsoleEvent.Player) "ok" else "已发送到电视"
            return json("""{"ok":true,"msg":"$msg"}""")
        }

        /** 手机上传新版本安装包：校验包名后交给电视确认安装。 */
        private fun handleUpload(session: IHTTPSession): Response {
            val files = HashMap<String, String>()
            return try {
                session.parseBody(files)
                val tmp = files["apk"]?.let { java.io.File(it) } ?: return json("""{"ok":false,"msg":"没有收到文件"}""")
                val target = java.io.File(com.panpan.tsukimi.core.Updater.updatesDir(context), "upload.apk")
                tmp.copyTo(target, overwrite = true)
                runCatching { tmp.delete() }
                val version = com.panpan.tsukimi.core.Updater.inspect(context, target).getOrElse {
                    target.delete()
                    return json(JsonObject(mapOf("ok" to JsonPrimitive(false), "msg" to JsonPrimitive(it.message ?: "安装包无效"))).toString())
                }
                _events.tryEmit(ConsoleEvent.InstallApk(target))
                json(JsonObject(mapOf("ok" to JsonPrimitive(true), "msg" to JsonPrimitive("已收到 $version，请在电视上确认安装"))).toString())
            } catch (e: Exception) {
                Log.w(TAG, "上传失败", e)
                json(JsonObject(mapOf("ok" to JsonPrimitive(false), "msg" to JsonPrimitive("上传失败：${e.message}"))).toString())
            }
        }

        private fun json(text: String) = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", text)
    }

    companion object {
        private const val TAG = "RemoteConsole"
        private val PORTS = listOf(9978, 9979, 9980, 9981)

        internal fun generateToken(): String =
            ByteArray(16).also { SecureRandom().nextBytes(it) }.toByteString().base64Url().trimEnd('=')
    }
}
