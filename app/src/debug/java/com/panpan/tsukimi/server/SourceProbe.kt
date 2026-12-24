package com.panpan.tsukimi.server

import android.util.Log
import com.panpan.tsukimi.source.SourceSession
import com.panpan.tsukimi.data.resolve.CapturedPlaylist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 调试包专用：把当前番剧的每个候选源都解析一遍，并用 HTTP 探测拿到的流地址，
 * 结果打到日志（标签 SourceProbe），用来批量定位"能搜到但播不了"的源。
 */
object SourceProbe {
    private const val TAG = "SourceProbe"

    suspend fun run(http: OkHttpClient, session: SourceSession, episodeNumber: Int, episodeIndex: Int) {
        val candidates = session.state.value.ranked
        Log.i(TAG, "开始探测 ${candidates.size} 个源，第 $episodeNumber 集")
        val summary = mutableListOf<String>()
        for (c in candidates) {
            val t0 = System.currentTimeMillis()
            val line = try {
                val ps = withTimeout(30_000) { session.debugAttempt(c, episodeNumber, episodeIndex) }
                val client = ps.stream.playlist?.let { CapturedPlaylist.client(http, ps.stream.url, it) } ?: http
                val probe = withContext(Dispatchers.IO) { probe(client, ps.stream.url, ps.stream.headers) }
                "${c.key}: 解析 ${System.currentTimeMillis() - t0}ms hls=${ps.stream.isHls} → $probe | ${ps.stream.url.take(160)}"
            } catch (e: Exception) {
                "${c.key}: 失败 ${System.currentTimeMillis() - t0}ms ${e.javaClass.simpleName}: ${e.message?.take(120)}"
            }
            Log.i(TAG, line)
            summary += line.substringBefore(" | ")
        }
        Log.i(TAG, "探测完成：\n" + summary.joinToString("\n"))
    }

    private fun probe(http: OkHttpClient, url: String, headers: Map<String, String>): String = runCatching {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            header("Range", "bytes=0-4095")
        }.build()
        http.newCall(req).execute().use { resp ->
            val src = resp.body.source()
            src.request(4096)
            val bytes = src.buffer.readByteArray(minOf(src.buffer.size, 4096L))
            val head = String(bytes, Charsets.ISO_8859_1)
            val kind = when {
                head.startsWith("#EXTM3U") -> {
                    val lines = String(bytes, Charsets.UTF_8).lines().filter { it.isNotBlank() }
                    val firstUri = lines.firstOrNull { !it.startsWith("#") }.orEmpty()
                    "m3u8(${if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) "master" else "media"}) 首项=${firstUri.take(80)}"
                }
                bytes.size > 8 && head.substring(4, 8) == "ftyp" -> "mp4"
                bytes.isNotEmpty() && bytes[0] == 0x47.toByte() -> "ts"
                head.trimStart().startsWith("<") -> "html:${head.trim().take(60).replace("\n", " ")}"
                head.trimStart().startsWith("{") -> "json:${head.trim().take(60)}"
                else -> "bytes:" + bytes.take(8).joinToString("") { "%02x".format(it) }
            }
            "HTTP ${resp.code} ${resp.header("Content-Type").orEmpty()} $kind"
        }
    }.getOrElse { "探测失败 ${it.javaClass.simpleName}: ${it.message?.take(80)}" }
}
