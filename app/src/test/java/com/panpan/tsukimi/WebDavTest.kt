package com.panpan.tsukimi

import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.data.bangumi.SavedFilter
import com.panpan.tsukimi.data.bangumi.SearchSort
import com.panpan.tsukimi.data.bangumi.SubjectFilters
import com.panpan.tsukimi.data.store.AppSettings
import com.panpan.tsukimi.data.store.SeriesPrefs
import com.panpan.tsukimi.data.store.WatchRecord
import com.panpan.tsukimi.data.sync.Backup
import com.panpan.tsukimi.data.sync.WebDavClient
import com.panpan.tsukimi.data.sync.WebDavSync
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** 用本地的迷你 WebDAV 服务验证读写、建目录、认证，以及备份文件的序列化。 */
class WebDavTest {
    private val files = ConcurrentHashMap<String, String>()
    private val dirs = ConcurrentHashMap.newKeySet<String>()
    private lateinit var server: NanoHTTPD

    @Before
    fun start() {
        server = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response {
                val auth = session.headers["authorization"].orEmpty()
                val expected = "Basic " + Base64.getEncoder().encodeToString("me:pw".toByteArray())
                if (auth != expected) return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "")
                val path = session.uri.trimEnd('/')
                return when (session.method.name) {
                    "GET" -> files[path]?.let { newFixedLengthResponse(Response.Status.OK, "application/json", it) }
                        ?: newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
                    "PUT" -> {
                        val parent = path.substringBeforeLast('/')
                        if (parent.isNotEmpty() && parent != "/dav" && parent !in dirs) {
                            return newFixedLengthResponse(Response.Status.CONFLICT, MIME_PLAINTEXT, "")
                        }
                        val len = session.headers["content-length"]?.toInt() ?: 0
                        val buf = ByteArray(len)
                        var read = 0
                        while (read < len) read += session.inputStream.read(buf, read, len - read)
                        files[path] = String(buf, Charsets.UTF_8)
                        newFixedLengthResponse(Response.Status.CREATED, MIME_PLAINTEXT, "")
                    }
                    "MKCOL" -> if (dirs.add(path)) newFixedLengthResponse(Response.Status.CREATED, MIME_PLAINTEXT, "")
                    else newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "")
                    else -> newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "")
                }
            }
        }
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
    }

    @After
    fun stop() = server.stop()

    @Test
    fun putGetMkdir() = runBlocking {
        val c = WebDavClient(OkHttpClient(), "http://127.0.0.1:${server.listeningPort}/dav/", "me", "pw")
        assertNull(c.get("tsukimi/backup.json"))
        c.mkdir("tsukimi")
        c.mkdir("tsukimi") // 已存在（405）也算成功
        c.put("tsukimi/backup.json", """{"a":1}""")
        assertEquals("""{"a":1}""", c.get("tsukimi/backup.json"))
    }

    @Test
    fun backupRoundTrip() {
        val b = Backup(
            device = "test",
            settings = AppSettings(
                uiScale = 1.25f,
                savedFilters = listOf(SavedFilter("2025 · 日本", SubjectFilters(year = 2025, region = "日本", genres = setOf("恋爱"), sort = SearchSort.Heat))),
            ),
            history = listOf(WatchRecord(400602, "葬送的芙莉莲", episodeIndex = 2, episodeNumber = 3, positionMs = 1000, durationMs = 2000, updatedAt = 5)),
            seriesPrefs = mapOf(400602 to SeriesPrefs(introEndMs = 90_000, outroMs = 85_000)),
        )
        val text = AppJson.encodeToString(Backup.serializer(), b)
        val back = AppJson.decodeFromString(Backup.serializer(), text)
        assertEquals(b, back)
    }

    @Test
    fun mergeMapsByTimestampKeepsNewestAcrossDevices() {
        val local = mapOf(
            1 to SeriesPrefs(introEndMs = 85_000, updatedAt = 100),
            2 to SeriesPrefs(introEndMs = 90_000, updatedAt = 300),
        )
        val remote = mapOf(
            1 to SeriesPrefs(introEndMs = 95_000, updatedAt = 200),
            2 to SeriesPrefs(introEndMs = 70_000, updatedAt = 150),
            3 to SeriesPrefs(outroMs = 60_000, updatedAt = 50),
        )
        val merged = WebDavSync.mergeMapsByTime(local, remote, preferRemoteOnTie = true) { it.updatedAt }
        assertEquals(95_000L, merged[1]?.introEndMs)
        assertEquals(90_000L, merged[2]?.introEndMs)
        assertEquals(60_000L, merged[3]?.outroMs)
    }
}
