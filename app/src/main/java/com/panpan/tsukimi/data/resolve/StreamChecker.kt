package com.panpan.tsukimi.data.resolve

import com.panpan.tsukimi.core.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

    /**
     * 探一口。原样请求头和"去掉 Referer"两种同时发出，整体最多等 [deadlineMs]：
     * 校验只是把明显不能播的地址（网页、错误码）挡在外面，不能拖慢起播——
     * 到点还没结论就按"判断不了"交给播放器（和 Kazumi 一样直接播），播放器出错会自动换源。
     */
    suspend fun check(stream: ResolvedStream, deadlineMs: Long = DEADLINE_MS): Verdict = withContext(Dispatchers.IO) {
        val noRefHeaders = stream.headers.filterKeys { !it.equals("Referer", true) && !it.equals("Origin", true) }
        coroutineScope {
            val original = async { probe(stream.url, stream.headers) }
            val noRef = if (noRefHeaders.size != stream.headers.size) async { probe(stream.url, noRefHeaders) } else null
            try {
                val started = System.currentTimeMillis()
                // 优先用原样请求头：有的 CDN 播放列表不校验 Referer，分片却要校验
                val o = withTimeoutOrNull(deadlineMs) { original.await() }
                if (o is Probe.Media) return@coroutineScope Verdict.Ok(stream.copy(isHls = o.hls), "原样")
                val remain = (deadlineMs - (System.currentTimeMillis() - started)).coerceAtLeast(0)
                val n = noRef?.let { d -> if (d.isCompleted) d.await() else withTimeoutOrNull(remain) { d.await() } }
                if (n is Probe.Media) return@coroutineScope Verdict.Ok(stream.copy(headers = noRefHeaders, isHls = n.hls), "去掉 Referer")
                // 只有每种请求头都明确不行（网页/接口数据/错误码）才判定不能播
                val definitive = listOfNotNull(o, n).takeIf { it.size == (if (noRef != null) 2 else 1) }
                    ?.all { it is Probe.NotMedia || it is Probe.HttpError } == true
                if (!definitive) return@coroutineScope Verdict.Unknown
                when (val last = n ?: o) {
                    is Probe.NotMedia -> Verdict.Bad(last.reason)
                    is Probe.HttpError -> Verdict.Bad("HTTP ${last.code}")
                    else -> Verdict.Unknown
                }
            } finally {
                original.cancel()
                noRef?.cancel()
            }
        }
    }

    private suspend fun probe(url: String, headers: Map<String, String>): Probe = try {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            header("Range", "bytes=0-4095")
        }.build()
        client.newCall(req).await().use { resp ->
            if (!resp.isSuccessful) return Probe.HttpError(resp.code)
            val src = resp.body.source()
            src.request(4096)
            val bytes = src.buffer.readByteArray(minOf(src.buffer.size, 4096L))
            classify(bytes, resp.header("Content-Type").orEmpty())
        }
    } catch (e: CancellationException) {
        throw e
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

    companion object {
        /** 校验最多占用的时间；超过就不再等，直接交给播放器。 */
        const val DEADLINE_MS = 2_500L
    }
}
