package com.panpan.tsukimi.data.danmaku

import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.HttpException
import com.panpan.tsukimi.core.await
import com.panpan.tsukimi.data.store.DanmakuBinding
import com.panpan.tsukimi.data.store.JsonFileStore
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

internal fun parseDanmakuComments(text: String): List<DanmakuItem> {
    val resp = AppJson.decodeFromString(DdCommentResponse.serializer(), text)
    return resp.comments.mapNotNull { c ->
        val parts = c.p.split(',')
        val time = parts.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
        val mode = parts.getOrNull(1)?.toIntOrNull() ?: 1
        val color = parts.getOrNull(2)?.toIntOrNull() ?: 0xFFFFFF
        DanmakuItem((time * 1000).toLong(), c.m, color or 0xFF000000.toInt(), mode)
    }.sortedBy { it.timeMs }
}

class DandanCredentialsMissing : Exception("未配置弹弹play AppId/AppSecret")

/** 弹弹play 拒绝了凭证（403/401）。message 是给人看的原因，来自响应头 X-Error-Message。 */
class DandanAuthException(message: String) : java.io.IOException(message)

/** 弹幕搜索结果里的一部番（手动选择弹幕来源用）。 */
data class DanmakuAnime(
    val animeId: Long,
    val title: String,
    val episodes: List<DanmakuEpisode>,
    internal val connectionKey: String? = null,
)

data class DanmakuEpisode(val episodeId: Long, val number: String, val title: String)

/** 一次加载的结果：弹幕 + 来源说明。 */
data class DanmakuLoad(val items: List<DanmakuItem>, val source: String)

interface DanmakuProviderRepository {
    val configured: Boolean
    fun binding(bgmId: Int): DanmakuBinding?
    suspend fun search(keyword: String): List<DanmakuAnime>
    suspend fun bind(bgmId: Int, anime: DanmakuAnime, episodeIndex: Int, pickedIndex: Int)
    suspend fun unbind(bgmId: Int)
    suspend fun load(
        bgmId: Int,
        title: String,
        episodeNumber: Int,
        episodeIndex: Int,
        chConvert: Int,
        forceRefresh: Boolean = false,
    ): DanmakuLoad
}

internal fun DanmakuAnime.toBinding(episodeIndex: Int, pickedIndex: Int) = DanmakuBinding(
    animeId = animeId,
    animeTitle = title,
    episodeIds = episodes.map { it.episodeId },
    episodeTitles = episodes.map { it.title.ifBlank { "第${it.number}话" } },
    offset = pickedIndex - episodeIndex,
    updatedAt = System.currentTimeMillis(),
)

/**
 * 弹弹play 开放平台客户端（签名模式）。
 * X-Signature = Base64(SHA256(AppId + Timestamp + Path + AppSecret))
 */
class DandanplayClient(
    private val http: OkHttpClient,
    private val base: String = "https://api.dandanplay.net",
    private val credentials: () -> Pair<String, String>?,
) {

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
        http.newCall(req).await().use { r ->
            val body = r.body.string()
            if (r.code == 401 || r.code == 403) throw DandanAuthException(explainAuthError(r.header("X-Error-Message"), r.code))
            if (!r.isSuccessful) throw HttpException(r.code, "弹弹play 请求失败（HTTP ${r.code}）")
            return body
        }
    }

    /** 由 Bangumi 条目 ID 得到弹弹play 的番剧与分集。 */
    suspend fun episodesByBgmId(bgmId: Int): List<Pair<Long, String>> {
        val resp = AppJson.decodeFromString(DdBangumiResponse.serializer(), get("/api/v2/bangumi/bgmtv/$bgmId"))
        return resp.bangumi?.episodes.orEmpty().map { it.episodeId to it.episodeNumber }
    }

    /** 按名称搜索番剧及其分集（手动选择弹幕来源）。 */
    suspend fun searchAnime(keyword: String): List<DanmakuAnime> {
        val resp = AppJson.decodeFromString(DdSearchResponse.serializer(), get("/api/v2/search/episodes", mapOf("anime" to keyword)))
        return resp.animes.map { a ->
            DanmakuAnime(a.animeId, a.animeTitle, a.episodes.map { DanmakuEpisode(it.episodeId, it.episodeNumber, it.episodeTitle) })
        }
    }

    suspend fun searchEpisodes(title: String): List<Pair<Long, String>> {
        val resp = AppJson.decodeFromString(DdSearchResponse.serializer(), get("/api/v2/search/episodes", mapOf("anime" to title)))
        return resp.animes.firstOrNull()?.episodes.orEmpty().map { it.episodeId to it.episodeNumber }
    }

    suspend fun comments(episodeId: Long, chConvert: Int): List<DanmakuItem> {
        val text = get("/api/v2/comment/$episodeId", mapOf("withRelated" to "true", "chConvert" to chConvert.toString()))
        return parseDanmakuComments(text)
    }

    companion object {
        /** 把 X-Error-Message 翻译成能照着处理的提示。 */
        fun explainAuthError(header: String?, code: Int): String = when (header?.trim()) {
            "Invalid AppId" -> "弹弹play 不认这个 AppId：应用可能还在审核中（通过后才能用），或者 AppId 填错了"
            "Invalid Signature" -> "弹弹play 签名不对：AppSecret 可能填错了"
            "Invalid AppSecret" -> "弹弹play 的 AppSecret 无效"
            "Invalid Timestamp" -> "设备时间和标准时间相差太多，请校准电视的时间"
            "Missing Authentication Headers" -> "请求缺少弹弹play 认证信息"
            null, "" -> "弹弹play 拒绝访问（HTTP $code），可能是网络出口 IP 被限制"
            else -> "弹弹play 拒绝访问：$header"
        }

        fun sign(appId: String, timestamp: Long, path: String, secret: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest((appId + timestamp + path + secret).toByteArray())
            return digest.toByteString().base64()
        }
    }
}

/** 按“Bangumi 条目 + 集数”加载弹幕，带内存缓存（区分简繁转换）；用户手动指定过来源的番优先用指定的。 */
class DanmakuRepository(
    private val client: DandanplayClient,
    private val bindings: JsonFileStore<Map<Int, DanmakuBinding>>,
) : DanmakuProviderRepository {
    private val episodeMap = HashMap<Int, List<Pair<Long, String>>>()
    private val cache = object : LinkedHashMap<Pair<Long, Int>, List<DanmakuItem>>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Long, Int>, List<DanmakuItem>>?) = size > 8
    }

    override val configured get() = client.configured

    override fun binding(bgmId: Int): DanmakuBinding? = bindings.value[bgmId]

    override suspend fun search(keyword: String): List<DanmakuAnime> = client.searchAnime(keyword)

    /** 指定这部番的弹幕来源：Bangumi 第 [episodeIndex] 集对应 [anime] 的第 [pickedIndex] 集。 */
    override suspend fun bind(bgmId: Int, anime: DanmakuAnime, episodeIndex: Int, pickedIndex: Int) {
        bindings.update {
            it + (bgmId to anime.toBinding(episodeIndex, pickedIndex))
        }
    }

    override suspend fun unbind(bgmId: Int) {
        bindings.update { it - bgmId }
        synchronized(episodeMap) { episodeMap.remove(bgmId) }
    }

    /** 找不到番剧之类的错误当作"没有结果"；凭证被拒绝要直接报出来，不然只会看到"没有找到这部番"。 */
    private suspend fun <T> soft(block: suspend () -> List<T>): List<T> = try {
        block()
    } catch (e: DandanAuthException) {
        throw e
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    override suspend fun load(
        bgmId: Int,
        title: String,
        episodeNumber: Int,
        episodeIndex: Int,
        chConvert: Int,
        forceRefresh: Boolean,
    ): DanmakuLoad {
        val bound = bindings.value[bgmId]
        val (episodeId, source) = if (bound != null) {
            val i = episodeIndex + bound.offset
            val id = bound.episodeIds.getOrNull(i) ?: return DanmakuLoad(emptyList(), "手动指定：${bound.animeTitle} 没有对应的这一集")
            id to "手动指定：${bound.animeTitle} · ${bound.episodeTitles.getOrNull(i).orEmpty()}"
        } else {
            if (forceRefresh) synchronized(episodeMap) { episodeMap.remove(bgmId) }
            val episodes = synchronized(episodeMap) { episodeMap[bgmId] }
                ?: soft { client.episodesByBgmId(bgmId) }
                    .ifEmpty { soft { client.searchEpisodes(title) } }
                    .also { if (it.isNotEmpty()) synchronized(episodeMap) { episodeMap[bgmId] = it } }
            val id = episodes.firstOrNull { it.second.trim().toIntOrNull() == episodeNumber }?.first
                ?: episodes.getOrNull(episodeIndex)?.first
                ?: return DanmakuLoad(emptyList(), "自动匹配：没有找到这部番")
            id to "自动匹配"
        }
        val cacheKey = episodeId to chConvert
        if (!forceRefresh) {
            synchronized(cache) { cache[cacheKey] }?.let { return DanmakuLoad(it, source) }
        }
        val items = client.comments(episodeId, chConvert)
        synchronized(cache) { cache[cacheKey] = items }
        return DanmakuLoad(items, source)
    }
}
