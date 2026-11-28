package com.panpan.tsukimi

import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.data.danmaku.DanmuApiClient
import com.panpan.tsukimi.data.danmaku.DanmuApiRepository
import com.panpan.tsukimi.data.danmaku.danmuApiConfiguration
import com.panpan.tsukimi.data.store.AppSettings
import com.panpan.tsukimi.data.store.DanmakuBinding
import com.panpan.tsukimi.data.store.JsonFileStore
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class DanmuApiTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun bundledConfigurationRespectsOverridesAndExplicitClear() {
        val bundledUrl = "http://lan.example:9321"
        val bundledToken = "bundled-fixture"
        val serializer = AppSettings.serializer()
        val unset = AppJson.decodeFromString(serializer, "{}")
        assertEquals(bundledUrl to bundledToken, unset.danmuApiConfiguration(bundledUrl, bundledToken))
        assertNull(unset.danmuApiConfiguration("", bundledToken))

        val manual = AppJson.decodeFromString(serializer, """{"danmuApiUrl":"https://relay.example"}""")
        assertEquals("https://relay.example" to "", manual.danmuApiConfiguration(bundledUrl, bundledToken))
        assertEquals(
            "https://relay.example" to "manual-fixture",
            manual.copy(danmuApiToken = "manual-fixture").danmuApiConfiguration(bundledUrl, bundledToken),
        )

        val cleared = unset.copy(danmuApiUrl = "")
        val restored = AppJson.decodeFromString(serializer, AppJson.encodeToString(serializer, cleared))
        assertNull(restored.danmuApiConfiguration(bundledUrl, bundledToken))
    }

    @Test
    fun normalizesBaseAndKeepsSeasonInMatch() {
        assertEquals("https://example.com/relay%20path/token", DanmuApiClient.normalizeBaseUrl(" https://example.com/relay%20path/token/api/v2/ "))
        assertNull(DanmuApiClient.normalizeBaseUrl("file:///tmp/danmu"))
        assertNull(DanmuApiClient.normalizeBaseUrl("https://user:secret@example.com"))
        assertNull(DanmuApiClient.normalizeBaseUrl("https://example.com?token=secret"))
        assertEquals("测试 S03E05 @dandan", DanmuApiClient.matchFileName("测试（第三季）", 5))
        assertEquals("测试 S02E05 @dandan", DanmuApiClient.matchFileName("测试 S02E09", 5))
        assertEquals("测试 S04E01 @dandan", DanmuApiClient.matchFileName("测试Ⅳ", 1))
        assertEquals("THE IDOLM＠STER S01E02 @dandan", DanmuApiClient.matchFileName("THE IDOLM@STER", 2))
    }

    @Test
    fun autoMatchRetriesExpiredIdsAndUsesServerTextConversion() = runBlocking {
        val matchHits = AtomicInteger()
        val commentHits = AtomicInteger()
        val fileName = AtomicReference<String>()
        val format = AtomicReference<String>()
        val api = server { req ->
            when (req.uri) {
                "/relay/token/api/v2/match" -> {
                    val body = mutableMapOf<String, String>().also(req::parseBody)
                    fileName.set(AppJson.parseToJsonElement(body.getValue("postData")).jsonObject.getValue("fileName").jsonPrimitive.content)
                    val id = if (matchHits.incrementAndGet() == 1) 101 else 102
                    json("""{"success":true,"isMatched":true,"matches":[{"episodeId":$id,"animeTitle":"测试 · 360","episodeTitle":"第 5 集"}]}""")
                }
                "/relay/token/api/v2/comment/101" -> json("{}", NanoHTTPD.Response.Status.NOT_FOUND)
                "/relay/token/api/v2/comment/102" -> {
                    format.set(req.parameters["format"]?.singleOrNull())
                    commentHits.incrementAndGet()
                    comments("弹幕")
                }
                else -> json("{}", NanoHTTPD.Response.Status.NOT_FOUND)
            }
        }
        try {
            val client = DanmuApiClient(OkHttpClient()) { "${base(api)}/relay/token/api/v2/" to "token" }
            val repo = DanmuApiRepository(client, bindings())
            val first = repo.load(123, "测试 第二季", 5, 4, 1)
            assertEquals("测试 S02E05 @dandan", fileName.get())
            assertEquals("json", format.get())
            assertEquals(1500L, first.items.single().timeMs)
            assertTrue(first.source.contains("360"))
            assertEquals(first, repo.load(123, "测试 第二季", 5, 4, 2))
            assertEquals(2, matchHits.get())
            assertEquals(1, commentHits.get())
        } finally {
            api.stop()
        }
    }

    @Test
    fun bindingsAndCommentsAreIsolatedByEndpoint() = runBlocking {
        val expired = AtomicBoolean()
        val api = server { req ->
            when {
                req.uri.endsWith("/search/episodes") -> json(
                    """{"success":true,"animes":[{"animeId":1,"animeTitle":"测试","episodes":[{"episodeId":17,"episodeNumber":1,"episodeTitle":"第1集"}]}]}""",
                )
                req.uri.endsWith("/comment/17") && !expired.get() -> comments(req.uri.substringBefore("/api/v2"))
                else -> json("{}", NanoHTTPD.Response.Status.NOT_FOUND)
            }
        }
        try {
            var token = "first-token"
            val store = bindings()
            val client = DanmuApiClient(OkHttpClient()) { base(api) to token }
            val repo = DanmuApiRepository(client, store)
            val first = repo.search("测试").single()
            assertEquals("1", first.episodes.single().number)
            repo.bind(123, first, 0, 0)
            val firstScope = store.value.keys.single()
            assertTrue(firstScope.matches(Regex("[0-9a-f]{64}")))
            assertEquals("/first-token", repo.load(123, "测试", 1, 0, 0).items.single().text)

            token = "second-token"
            assertNull(repo.binding(123))
            assertTrue(runCatching { repo.bind(123, first, 0, 0) }.isFailure)
            repo.bind(123, repo.search("测试").single(), 0, 0)
            assertEquals("/second-token", repo.load(123, "测试", 1, 0, 0).items.single().text)

            expired.set(true)
            val error = runCatching { repo.load(123, "测试", 1, 0, 0, forceRefresh = true) }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("重新搜索并绑定"))
            repo.unbind(123)
            assertEquals(setOf(firstScope), store.value.keys)
        } finally {
            api.stop()
        }
    }

    @Test
    fun doesNotFollowRedirectsOrMentionTokenInFailures() = runBlocking {
        val redirectedHits = AtomicInteger()
        val target = server { redirectedHits.incrementAndGet(); json("{}") }
        val origin = server {
            json("{}", NanoHTTPD.Response.Status.REDIRECT).apply { addHeader("Location", "${base(target)}/private-token") }
        }
        try {
            val client = DanmuApiClient(OkHttpClient()) { base(origin) to "private-token" }
            val error = runCatching { client.searchAnime("测试") }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("最终服务地址"))
            assertFalse(error.toString().contains("private-token"))
            assertEquals(0, redirectedHits.get())
        } finally {
            origin.stop()
            target.stop()
        }
    }

    private fun bindings() = JsonFileStore(
        temp.newFolder().resolve("bindings.json"),
        MapSerializer(String.serializer(), MapSerializer(Int.serializer(), DanmakuBinding.serializer())),
    ) { emptyMap() }

    private fun server(handler: (NanoHTTPD.IHTTPSession) -> NanoHTTPD.Response): NanoHTTPD =
        object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response = handler(session)
        }.apply { start(NanoHTTPD.SOCKET_READ_TIMEOUT, true) }

    private fun base(server: NanoHTTPD) = "http://127.0.0.1:${server.listeningPort}"

    private fun comments(text: String) = json("""{"comments":[{"cid":1,"p":"1.5,1,16777215","m":"$text"}]}""")

    private fun json(body: String, status: NanoHTTPD.Response.Status = NanoHTTPD.Response.Status.OK) =
        NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", body)
}
