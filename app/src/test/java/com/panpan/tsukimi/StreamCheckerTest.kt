package com.panpan.tsukimi

import com.panpan.tsukimi.data.resolve.ResolvedStream
import com.panpan.tsukimi.data.resolve.StreamChecker
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 校验不能拖慢起播：慢 CDN 按"判断不了"放行，两种请求头并行探。 */
class StreamCheckerTest {
    private lateinit var server: NanoHTTPD
    private val checker = StreamChecker(OkHttpClient())

    @Before
    fun start() {
        server = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response {
                val hasReferer = session.headers.containsKey("referer")
                return when (session.uri) {
                    "/ok.m3u8" -> newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXT-X-VERSION:3\n")
                    "/slow.m3u8" -> {
                        Thread.sleep(4_500)
                        newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", "#EXTM3U\n")
                    }
                    // 防盗链：带外站 Referer 返回 404，不带才给
                    "/noref.mp4" -> if (hasReferer) newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
                    else newFixedLengthResponse(Response.Status.OK, "video/mp4", "\u0000\u0000\u0000\u0018ftypmp42")
                    "/page.m3u8" -> newFixedLengthResponse(Response.Status.OK, "text/html", "<html><body>404</body></html>")
                    else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
                }
            }
        }
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
    }

    @After
    fun stop() = server.stop()

    private fun stream(path: String) = ResolvedStream(
        url = "http://127.0.0.1:${server.listeningPort}$path",
        headers = mapOf("Referer" to "https://example.com/play/1", "User-Agent" to "test"),
        isHls = path.endsWith(".m3u8"),
    )

    @Test
    fun playableIsOk() = runBlocking {
        val v = checker.check(stream("/ok.m3u8"))
        assertTrue("$v", v is StreamChecker.Verdict.Ok)
        assertEquals("https://example.com/play/1", (v as StreamChecker.Verdict.Ok).stream.headers["Referer"])
    }

    @Test
    fun slowCdnDoesNotEatTheBudget() = runBlocking {
        val t0 = System.currentTimeMillis()
        val v = checker.check(stream("/slow.m3u8"))
        val took = System.currentTimeMillis() - t0
        assertEquals(StreamChecker.Verdict.Unknown, v)
        assertTrue("校验用了 ${took}ms，应在 ${StreamChecker.DEADLINE_MS}ms 左右放行", took < StreamChecker.DEADLINE_MS + 800)
    }

    @Test
    fun refererBlockedFallsBackToNoReferer() = runBlocking {
        val v = checker.check(stream("/noref.mp4"))
        assertTrue("$v", v is StreamChecker.Verdict.Ok)
        assertTrue((v as StreamChecker.Verdict.Ok).stream.headers.keys.none { it.equals("Referer", true) })
    }

    @Test
    fun webPageIsRejected() = runBlocking {
        val v = checker.check(stream("/page.m3u8"))
        assertTrue("$v", v is StreamChecker.Verdict.Bad)
    }
}
