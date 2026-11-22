package com.panpan.tsukimi.data.resolve

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 解析出的地址交给播放器之前先"探一口"（只读开头几 KB）：
 * - 确认真的是视频/播放列表，而不是网页、JSON 错误页；
 * - 按内容修正是不是 HLS（很多地址没有 .m3u8 后缀，或者后缀在查询参数里）；
 * - 处理防盗链：不少站点页面设置了 no-referrer，CDN 遇到外站 Referer 会返回 403/404，
 *   这时去掉 Referer 再试一次。
 */
class StreamChecker(http: OkHttpClient) {
    private val client = http.newBuilder()
        .callTimeout(5, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    sealed interface Verdict {
        /** 能播；[stream] 可能修正了请求头和 HLS 标记。 */
        data class Ok(val stream: ResolvedStream, val note: String) : Verdict

        /** 明确不能播（网页、错误码等）。 */
        data class Bad(val reason: String) : Verdict

        /** 网络问题判断不了，按原样交给播放器。 */
        data object Unknown : Verdict
    }

    private sealed interface Probe {
        data class Media(val hls: Boolean) : Probe
        data class NotMedia(val reason: String) : Probe
        data class HttpError(val code: Int) : Probe
        data object Failed : Probe
    }

    suspend fun check(stream: ResolvedStream): Verdict = withContext(Dispatchers.IO) {
        val variants = buildList {
            add("原样" to stream.headers)
            val noRef = stream.headers.filterKeys { !it.equals("Referer", true) && !it.equals("Origin", true) }
            if (noRef.size != stream.headers.size) add("去掉 Referer" to noRef)
        }
        var lastError: String? = null
        var networkFailed = false
        for ((note, headers) in variants) {
            when (val p = probe(stream.url, headers)) {
                is Probe.Media -> return@withContext Verdict.Ok(stream.copy(headers = headers, isHls = p.hls), note)
                is Probe.NotMedia -> lastError = p.reason
                is Probe.HttpError -> lastError = "HTTP ${p.code}"
                Probe.Failed -> networkFailed = true
            }
        }
        if (lastError != null && !networkFailed) Verdict.Bad(lastError) else Verdict.Unknown
    }

    private fun probe(url: String, headers: Map<String, String>): Probe = try {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            header("Range", "bytes=0-4095")
        }.build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return Probe.HttpError(resp.code)
            val src = resp.body.source()
            src.request(4096)
            val bytes = src.buffer.readByteArray(minOf(src.buffer.size, 4096L))
            classify(bytes, resp.header("Content-Type").orEmpty())
        }
    } catch (e: Exception) {
        Probe.Failed
    }

    private fun classify(bytes: ByteArray, contentType: String): Probe {
        val ct = contentType.lowercase()
        val head = String(bytes, Charsets.ISO_8859_1).removePrefix("ï»¿").trimStart()
        return when {
            head.startsWith("#EXTM3U") -> Probe.Media(hls = true)
            bytes.size >= 8 && String(bytes, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> Probe.Media(hls = false)
            bytes.isNotEmpty() && bytes[0] == 0x47.toByte() -> Probe.Media(hls = false) // MPEG-TS
            head.startsWith("FLV") -> Probe.Media(hls = false)
            bytes.size >= 4 && bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte() -> Probe.Media(hls = false) // MKV/WebM
            head.startsWith("<") || ct.contains("text/html") -> Probe.NotMedia("返回的是网页，不是视频")
            head.startsWith("{") || head.startsWith("[") || ct.contains("json") -> Probe.NotMedia("返回的是接口数据，不是视频")
            ct.contains("mpegurl") -> Probe.Media(hls = true)
            bytes.isEmpty() -> Probe.NotMedia("内容为空")
            // 其他二进制（如 video/*、octet-stream）交给播放器
            else -> Probe.Media(hls = false)
        }
    }
}
