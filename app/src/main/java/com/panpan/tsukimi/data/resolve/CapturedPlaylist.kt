package com.panpan.tsukimi.data.resolve

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** 仅替换本次播放的入口清单，Media3 仍以响应的原始网址解析相对分片、子清单和密钥。 */
internal object CapturedPlaylist {
    const val MAX_CHARS = 1024 * 1024

    fun valid(url: String, body: String): Boolean =
        url.toHttpUrlOrNull() != null && body.length <= MAX_CHARS &&
            body.removePrefix("\uFEFF").trimStart().lineSequence().first().trimEnd() == "#EXTM3U"

    fun client(http: OkHttpClient, url: String, body: String): OkHttpClient {
        require(valid(url, body))
        val root = url.toHttpUrlOrNull()!!
        val bytes = body.removePrefix("\uFEFF").trimStart().toByteArray()
        return http.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            if (request.method == "GET" && request.url == root) {
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .header("Content-Type", "application/vnd.apple.mpegurl")
                    .body(bytes.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
            } else chain.proceed(request)
        }.build()
    }
}
