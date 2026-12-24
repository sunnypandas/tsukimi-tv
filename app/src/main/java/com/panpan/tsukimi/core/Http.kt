package com.panpan.tsukimi.core

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

object Http {
    /** 抓取片源站点时使用的桌面浏览器 UA（多数站点对桌面端给出完整播放器）。 */
    const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    /** Bangumi API 要求带有可识别的 UA。 */
    const val BANGUMI_UA = "panpan/tsukimi-tv/0.1 (Android TV)"

    fun createClient(cacheDir: File): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .cache(Cache(File(cacheDir, "http"), 50L * 1024 * 1024))
        .build()

    /** 视频长连接可能持续整集。保留连接和单次读取超时，不给整个响应体设截止时间。 */
    fun playbackClient(siteHttp: OkHttpClient): OkHttpClient = siteHttp.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .cache(null)
        .build()
}

val AppJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}

class HttpException(val code: Int, message: String) : IOException(message)

/** 以协程方式执行 OkHttp 请求，协程取消时取消请求。 */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, _, _ -> response.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

/** 执行请求并返回响应体文本；非 2xx 抛出 [HttpException]。 */
suspend fun OkHttpClient.fetchText(request: Request): String = suspendCancellableCoroutine { cont ->
    val call = newCall(request)
    // 收到响应头后仍可能卡在读正文。让整个读取留在 OkHttp 线程，超时可随时取消。
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resumeWith(runCatching {
                response.use {
                    if (!it.isSuccessful) throw HttpException(it.code, "HTTP ${it.code}: ${request.url}")
                    it.body.string()
                }
            })
        }
    })
}
