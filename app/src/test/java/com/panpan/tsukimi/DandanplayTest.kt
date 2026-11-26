package com.panpan.tsukimi

import com.panpan.tsukimi.data.danmaku.DandanAuthException
import com.panpan.tsukimi.data.danmaku.DandanplayClient
import com.panpan.tsukimi.data.danmaku.DanmakuRepository
import com.panpan.tsukimi.data.store.DanmakuBinding
import com.panpan.tsukimi.data.store.JsonFileStore
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** 弹弹play 签名算法，以及 403 时把 X-Error-Message 翻译成可操作的提示。 */
class DandanplayTest {
    private lateinit var server: NanoHTTPD

    @Before
    fun start() {
        server = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response =
                newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "").apply {
                    addHeader("X-Error-Message", "Invalid AppId")
                }
        }
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
    }

    @After
    fun stop() = server.stop()

    @Test
    fun signatureMatchesDocAlgorithm() {
        // base64(sha256(AppId + Timestamp + Path + AppSecret))，Path 不含查询参数
        assertEquals(
            "xTBDPIDKEWp4x9CBkFe/rUk8O7DQtcInPlSZEKxwNlw=",
            DandanplayClient.sign("testapp", 1700000000, "/api/v2/comment/123450001", "testsecret"),
        )
    }

    @Test
    fun forbiddenExplainsReason() = runBlocking {
        val client = DandanplayClient(OkHttpClient(), "http://127.0.0.1:${server.listeningPort}") { "id" to "secret" }
        val e = runCatching { client.searchAnime("青之箱") }.exceptionOrNull()
        assertTrue("应抛出 DandanAuthException：$e", e is DandanAuthException)
        assertTrue(e!!.message!!.contains("审核中"))
    }

    @Test
    fun cacheDistinguishesChConvertAndSupportsForceRefresh() = runBlocking {
        val commentHits = AtomicInteger(0)
        val api = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response = when {
                session.uri.startsWith("/api/v2/bangumi/bgmtv/") -> newFixedLengthResponse(
                    Response.Status.OK,
                    "application/json",
                    """{"success":true,"bangumi":{"animeId":1,"animeTitle":"测试","episodes":[{"episodeId":101,"episodeNumber":"1"}]}}""",
                )
                session.uri.startsWith("/api/v2/comment/101") -> {
                    val n = commentHits.incrementAndGet()
                    val ch = session.parameters["chConvert"]?.firstOrNull() ?: "0"
                    newFixedLengthResponse(
                        Response.Status.OK,
                        "application/json",
                        """{"count":1,"comments":[{"cid":$n,"p":"1.5,1,16777215","m":"弹幕-ch$ch-#$n"}]}""",
                    )
                }
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
            }
        }
        api.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        val tmpDir = Files.createTempDirectory("dandan-test").toFile()
        try {
            val store = JsonFileStore(
                java.io.File(tmpDir, "bindings.json"),
                MapSerializer(Int.serializer(), DanmakuBinding.serializer()),
            ) { emptyMap() }
            store.awaitLoaded()
            val client = DandanplayClient(OkHttpClient(), "http://127.0.0.1:${api.listeningPort}") { "id" to "secret" }
            val repo = DanmakuRepository(client, store)

            val simp = repo.load(400602, "测试", 1, 0, chConvert = 1)
            assertEquals("弹幕-ch1-#1", simp.items.single().text)

            // 相同简繁模式命中缓存，不再请求网络
            val simpCached = repo.load(400602, "测试", 1, 0, chConvert = 1)
            assertEquals("弹幕-ch1-#1", simpCached.items.single().text)
            assertEquals(1, commentHits.get())

            // 切换到繁体（chConvert=2）应重新请求，不能返回简体的旧缓存
            val trad = repo.load(400602, "测试", 1, 0, chConvert = 2)
            assertEquals("弹幕-ch2-#2", trad.items.single().text)
            assertEquals(2, commentHits.get())

            // 手动点击“重新加载弹幕”（forceRefresh=true）应跳过缓存重拉
            val refreshed = repo.load(400602, "测试", 1, 0, chConvert = 2, forceRefresh = true)
            assertEquals("弹幕-ch2-#3", refreshed.items.single().text)
            assertEquals(3, commentHits.get())
        } finally {
            api.stop()
            tmpDir.deleteRecursively()
        }
    }
}
