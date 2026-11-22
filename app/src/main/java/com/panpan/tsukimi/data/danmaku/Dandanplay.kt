package com.panpan.tsukimi.data.danmaku

import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.fetchText
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import java.security.MessageDigest

/** 一条弹幕。mode：1 滚动，4 底部，5 顶部。 */
data class DanmakuItem(
    val timeMs: Long,
    val text: String,
    val color: Int,
    val mode: Int,
)

@Serializable
private data class DdEpisode(val episodeId: Long, val episodeTitle: String = "", val episodeNumber: String = "")

@Serializable
private data class DdBangumi(val animeId: Long = 0, val animeTitle: String = "", val episodes: List<DdEpisode> = emptyList())

@Serializable
private data class DdBangumiResponse(val bangumi: DdBangumi? = null, val success: Boolean = true, val errorMessage: String? = null)

@Serializable
private data class DdSearchAnime(val animeId: Long = 0, val animeTitle: String = "", val episodes: List<DdEpisode> = emptyList())

@Serializable
private data class DdSearchResponse(val animes: List<DdSearchAnime> = emptyList())

@Serializable
private data class DdComment(val cid: Long = 0, val p: String = "", val m: String = "")

@Serializable
private data class DdCommentResponse(val count: Int = 0, val comments: List<DdComment> = emptyList())

class DandanCredentialsMissing : Exception("未配置弹弹play AppId/AppSecret")

/**
 * 弹弹play 开放平台客户端（签名模式）。
 * X-Signature = Base64(SHA256(AppId + Timestamp + Path + AppSecret))
 */
class DandanplayClient(
    private val http: OkHttpClient,
    private val credentials: () -> Pair<String, String>?,
) {
    private val base = "https://api.dandanplay.net"

    val configured: Boolean get() = credentials() != null

    private suspend fun get(path: String, query: Map<String, String> = emptyMap()): String {
        val (appId, secret) = credentials() ?: throw DandanCredentialsMissing()
        val ts = System.currentTimeMillis() / 1000
        val url = (base + path).toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val req = Request.Builder().url(url)
            .header("User-Agent", Http.BANGUMI_UA)
            .header("Accept", "application/json")
            .header("X-AppId", appId)
            .header("X-Timestamp", ts.toString())
            .header("X-Signature", sign(appId, ts, path, secret))
            .build()
        return http.fetchText(req)
    }

    /** 由 Bangumi 条目 ID 得到弹弹play 的番剧与分集。 */
    suspend fun episodesByBgmId(bgmId: Int): List<Pair<Long, String>> {
        val resp = AppJson.decodeFromString(DdBangumiResponse.serializer(), get("/api/v2/bangumi/bgmtv/$bgmId"))
        return resp.bangumi?.episodes.orEmpty().map { it.episodeId to it.episodeNumber }
    }

    suspend fun searchEpisodes(title: String): List<Pair<Long, String>> {
        val resp = AppJson.decodeFromString(DdSearchResponse.serializer(), get("/api/v2/search/episodes", mapOf("anime" to title)))
        return resp.animes.firstOrNull()?.episodes.orEmpty().map { it.episodeId to it.episodeNumber }
    }

    suspend fun comments(episodeId: Long, chConvert: Int): List<DanmakuItem> {
        val text = get("/api/v2/comment/$episodeId", mapOf("withRelated" to "true", "chConvert" to chConvert.toString()))
        val resp = AppJson.decodeFromString(DdCommentResponse.serializer(), text)
        return resp.comments.mapNotNull { c ->
            val parts = c.p.split(',')
            val time = parts.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
            val mode = parts.getOrNull(1)?.toIntOrNull() ?: 1
            val color = parts.getOrNull(2)?.toIntOrNull() ?: 0xFFFFFF
            DanmakuItem((time * 1000).toLong(), c.m, color or 0xFF000000.toInt(), mode)
        }.sortedBy { it.timeMs }
    }

    companion object {
        fun sign(appId: String, timestamp: Long, path: String, secret: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest((appId + timestamp + path + secret).toByteArray())
            return digest.toByteString().base64()
        }
    }
}

/** 按“Bangumi 条目 + 集数”加载弹幕，带内存缓存。 */
class DanmakuRepository(private val client: DandanplayClient) {
    private val episodeMap = HashMap<Int, List<Pair<Long, String>>>()
    private val cache = object : LinkedHashMap<Long, List<DanmakuItem>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<DanmakuItem>>?) = size > 6
    }

    val configured get() = client.configured

    suspend fun load(bgmId: Int, title: String, episodeNumber: Int, episodeIndex: Int, chConvert: Int): List<DanmakuItem> {
        val episodes = episodeMap[bgmId] ?: runCatching { client.episodesByBgmId(bgmId) }.getOrDefault(emptyList())
            .ifEmpty { runCatching { client.searchEpisodes(title) }.getOrDefault(emptyList()) }
            .also { if (it.isNotEmpty()) episodeMap[bgmId] = it }
        val episodeId = episodes.firstOrNull { it.second.trim().toIntOrNull() == episodeNumber }?.first
            ?: episodes.getOrNull(episodeIndex)?.first
            ?: return emptyList()
        synchronized(cache) { cache[episodeId] }?.let { return it }
        val items = client.comments(episodeId, chConvert)
        synchronized(cache) { cache[episodeId] = items }
        return items
    }
}
