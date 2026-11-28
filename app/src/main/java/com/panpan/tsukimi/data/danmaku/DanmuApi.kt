package com.panpan.tsukimi.data.danmaku

import com.panpan.tsukimi.BuildConfig
import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.HttpException
import com.panpan.tsukimi.core.await
import com.panpan.tsukimi.data.store.AppSettings
import com.panpan.tsukimi.data.store.DanmakuBinding
import com.panpan.tsukimi.data.store.JsonFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.encodeUtf8
import java.io.IOException

@Serializable
private data class ApiEpisode(val episodeId: Long, val episodeTitle: String = "", val episodeNumber: JsonPrimitive? = null)

@Serializable
private data class ApiSearchAnime(val animeId: Long, val animeTitle: String, val episodes: List<ApiEpisode> = emptyList())

@Serializable
private data class ApiSearchResponse(val success: Boolean, val animes: List<ApiSearchAnime> = emptyList())

@Serializable
private data class ApiMatchRequest(val fileName: String)

@Serializable
internal data class ApiMatch(val episodeId: Long, val animeTitle: String = "", val episodeTitle: String = "")

@Serializable
private data class ApiMatchResponse(val success: Boolean, val isMatched: Boolean = false, val matches: List<ApiMatch> = emptyList())

internal fun AppSettings.danmuApiConfiguration(
    defaultUrl: String = BuildConfig.DANMU_API_URL,
    defaultToken: String = BuildConfig.DANMU_API_TOKEN,
): Pair<String, String>? {
    // 手动地址始终使用手动填写的 Token，避免把预置 Token 发给其他实例。
    val url = danmuApiUrl ?: defaultUrl
    val token = if (danmuApiUrl == null) defaultToken else danmuApiToken
    return url.takeIf { it.isNotBlank() }?.let { it to token }
}

class DanmuApiClient(http: OkHttpClient, private val configuration: () -> Pair<String, String>?) {
    // 访问令牌可能在 URL 中。避免转发到重定向目标或写入共享 HTTP 磁盘缓存。
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).cache(null).build()

    internal class Connection(val url: HttpUrl) {
        val key = url.toString().encodeUtf8().sha256().hex()
    }

    val configured: Boolean get() = connection() != null

    internal fun connection(): Connection? {
        val (rawUrl, rawToken) = configuration() ?: return null
        val base = normalizeBaseUrl(rawUrl)?.toHttpUrl() ?: return null
        val token = rawToken.trim()
        if (token == "." || token == "..") return null
        val url = if (token.isEmpty() || base.pathSegments.lastOrNull() == token) base
        else base.newBuilder().addPathSegment(token).build()
        return Connection(url)
    }

    internal fun requireConnection(): Connection = connection() ?: throw IOException("请先配置弹幕 API 地址")

    suspend fun searchAnime(keyword: String): List<DanmakuAnime> {
        val connection = requireConnection()
        val request = request(connection, "search/episodes") { addQueryParameter("anime", keyword) }.build()
        return execute(request) { json ->
            val result = AppJson.decodeFromString(ApiSearchResponse.serializer(), json)
            checkSuccess(result.success)
            result.animes.mapNotNull { anime ->
                val episodes = anime.episodes.mapIndexedNotNull { index, episode ->
                    if (episode.episodeId <= 0) return@mapIndexedNotNull null
                    val number = episode.episodeNumber?.contentOrNull.orEmpty().ifBlank { (index + 1).toString() }
                    DanmakuEpisode(episode.episodeId, number, episode.episodeTitle)
                }
                if (episodes.isEmpty()) null else DanmakuAnime(anime.animeId, anime.animeTitle, episodes, connection.key)
            }
        }
    }

    internal suspend fun match(connection: Connection, title: String, episodeNumber: Int): ApiMatch? {
        val body = AppJson.encodeToString(ApiMatchRequest.serializer(), ApiMatchRequest(matchFileName(title, episodeNumber)))
        val request = request(connection, "match").post(body.toRequestBody("application/json".toMediaType())).build()
        return execute(request) { json ->
            val result = AppJson.decodeFromString(ApiMatchResponse.serializer(), json)
            checkSuccess(result.success)
            if (result.isMatched) result.matches.firstOrNull { it.episodeId > 0 } else null
        }
    }

    internal suspend fun comments(connection: Connection, episodeId: Long): List<DanmakuItem> {
        val request = request(connection, "comment/$episodeId") { addQueryParameter("format", "json") }.build()
        return execute(request, ::parseDanmakuComments)
    }

    private fun request(connection: Connection, path: String, query: HttpUrl.Builder.() -> Unit = {}): Request.Builder {
        val url = connection.url.newBuilder().addPathSegments("api/v2/$path").apply(query).build()
        return Request.Builder().url(url).header("User-Agent", Http.BANGUMI_UA).header("Accept", "application/json")
    }

    private suspend fun <T> execute(request: Request, decode: (String) -> T): T = withContext(Dispatchers.IO) {
        val body = try {
            http.newCall(request).await().use { response ->
                if (!response.isSuccessful) {
                    val message = when (response.code) {
                        401, 403 -> "弹幕 API 拒绝访问，请检查 Token 和服务器访问设置"
                        in 300..399 -> "弹幕 API 地址发生跳转，请填写最终服务地址"
                        429 -> "弹幕 API 请求过于频繁，请稍后重试"
                        else -> "弹幕 API 请求失败（HTTP ${response.code}）"
                    }
                    throw HttpException(response.code, message)
                }
                response.body.string()
            }
        } catch (e: HttpException) {
            throw e
        } catch (_: IOException) {
            throw IOException("无法连接弹幕 API，请检查服务器地址和网络")
        }
        try {
            decode(body)
        } catch (_: SerializationException) {
            throw IOException("弹幕 API 返回了无法识别的数据")
        }
    }

    private fun checkSuccess(success: Boolean) {
        if (!success) throw IOException("弹幕 API 未能处理请求，请检查服务器配置")
    }

    companion object {
        private val apiScheme = Regex("^https?://", RegexOption.IGNORE_CASE)
        private val hanSeason = Regex("第\\s*([0-9]{1,2}|[一二两三四五六七八九十]{1,3})\\s*(?:季|期|部分?)")
        private val latinSeason = Regex(
            "(?<![A-Za-z0-9])(?:Season\\s*|Part\\s*|S\\s*)([0-9]{1,2})(?:\\s*E\\s*[0-9]+)?(?![A-Za-z0-9])",
            RegexOption.IGNORE_CASE,
        )
        private val romanSeason = Regex("([Ⅰ-Ⅻ])(?=\\s*$)")
        private val emptyBrackets = Regex("\\(\\s*\\)|（\\s*）|\\[\\s*]|【\\s*】")
        private const val SEASON_DIGITS = "零一二三四五六七八九"

        fun normalizeBaseUrl(raw: String): String? {
            val value = raw.trim()
            if (!apiScheme.containsMatchIn(value)) return null
            val url = value.toHttpUrlOrNull() ?: return null
            if (url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty() || url.query != null || url.fragment != null) {
                return null
            }
            val path = url.encodedPath.trimEnd('/').removeSuffix("/api/v2").trimEnd('/')
            return url.newBuilder().encodedPath(path.ifEmpty { "/" }).build().toString().trimEnd('/')
        }

        internal fun matchFileName(title: String, episodeNumber: Int): String {
            // 上游以第一个 @ 分隔平台指令，先保留标题中 @ 的可见字形。
            val safeTitle = title.trim().replace('@', '＠')
            val marker = hanSeason.find(safeTitle) ?: latinSeason.find(safeTitle) ?: romanSeason.find(safeTitle)
            val season = marker?.groupValues?.get(1)?.let(::seasonNumber)?.takeIf { it in 0..99 }
            val baseTitle = if (marker != null && season != null) {
                safeTitle.replaceRange(marker.range, " ").replace(emptyBrackets, " ")
                    .trim { it.isWhitespace() || it in "-－—:：" }.ifEmpty { safeTitle }
            } else safeTitle
            val seasonTag = (season ?: 1).toString().padStart(2, '0')
            val episodeTag = episodeNumber.coerceAtLeast(1).toString().padStart(2, '0')
            return "$baseTitle S${seasonTag}E$episodeTag @dandan"
        }

        private fun seasonNumber(text: String): Int? {
            text.toIntOrNull()?.let { return it }
            val roman = text.singleOrNull()
            if (roman != null && roman in 'Ⅰ'..'Ⅻ') return roman - 'Ⅰ' + 1
            val parts = text.replace('两', '二').split('十', limit = 2)
            fun digit(value: String): Int? = value.singleOrNull()?.let { SEASON_DIGITS.indexOf(it) }?.takeIf { it >= 0 }
            if (parts.size == 1) return digit(parts[0])
            val tens = if (parts[0].isEmpty()) 1 else digit(parts[0]) ?: return null
            val units = if (parts[1].isEmpty()) 0 else digit(parts[1]) ?: return null
            return tens * 10 + units
        }
    }
}

class DanmuApiRepository(
    private val client: DanmuApiClient,
    private val bindings: JsonFileStore<Map<String, Map<Int, DanmakuBinding>>>,
) : DanmakuProviderRepository {
    private data class MatchKey(val connection: String, val bgmId: Int, val title: String, val episode: Int)
    private data class CommentKey(val connection: String, val episodeId: Long)

    private val matches = object : LinkedHashMap<MatchKey, ApiMatch>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MatchKey, ApiMatch>?) = size > 64
    }
    private val cache = object : LinkedHashMap<CommentKey, List<DanmakuItem>>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CommentKey, List<DanmakuItem>>?) = size > 8
    }

    override val configured get() = client.configured

    override fun binding(bgmId: Int): DanmakuBinding? = client.connection()?.let { bindings.value[it.key]?.get(bgmId) }

    override suspend fun search(keyword: String): List<DanmakuAnime> = client.searchAnime(keyword)

    override suspend fun bind(bgmId: Int, anime: DanmakuAnime, episodeIndex: Int, pickedIndex: Int) {
        val key = client.requireConnection().key
        if (anime.connectionKey != null && anime.connectionKey != key) throw IOException("弹幕 API 地址已变更，请重新搜索")
        bindings.update { all -> all + (key to (all[key].orEmpty() + (bgmId to anime.toBinding(episodeIndex, pickedIndex)))) }
    }

    override suspend fun unbind(bgmId: Int) {
        val key = client.connection()?.key ?: return
        bindings.update { all ->
            val remaining = all[key].orEmpty() - bgmId
            if (remaining.isEmpty()) all - key else all + (key to remaining)
        }
        synchronized(matches) { matches.keys.removeAll { it.connection == key && it.bgmId == bgmId } }
    }

    override suspend fun load(
        bgmId: Int,
        title: String,
        episodeNumber: Int,
        episodeIndex: Int,
        chConvert: Int,
        forceRefresh: Boolean,
    ): DanmakuLoad {
        val connection = client.requireConnection()
        bindings.awaitLoaded()
        val binding = bindings.value[connection.key]?.get(bgmId)
        if (binding != null) {
            val index = episodeIndex + binding.offset
            val id = binding.episodeIds.getOrNull(index)
                ?: return DanmakuLoad(emptyList(), "手动指定：${binding.animeTitle} 没有对应的这一集")
            val source = "手动指定 · ${binding.animeTitle} · ${binding.episodeTitles.getOrNull(index).orEmpty()}"
            return try {
                DanmakuLoad(comments(connection, id, forceRefresh), source)
            } catch (e: HttpException) {
                if (e.code != 404) throw e
                throw IOException("手动绑定的弹幕已失效，请重新搜索并绑定")
            }
        }

        val key = MatchKey(connection.key, bgmId, title, episodeNumber)
        if (forceRefresh) synchronized(matches) { matches.remove(key) }
        val initial = synchronized(matches) { matches[key] } ?: client.match(connection, title, episodeNumber)
            ?: return DanmakuLoad(emptyList(), "自动匹配：没有找到对应的剧集")
        val (match, items) = try {
            initial to comments(connection, initial.episodeId, forceRefresh)
        } catch (e: HttpException) {
            if (e.code != 404) throw e
            synchronized(matches) { if (matches[key] == initial) matches.remove(key) }
            val refreshed = client.match(connection, title, episodeNumber)
                ?: return DanmakuLoad(emptyList(), "自动匹配：没有找到对应的剧集")
            refreshed to comments(connection, refreshed.episodeId, forceRefresh = true)
        }
        synchronized(matches) { matches[key] = match }
        return DanmakuLoad(items, listOf("自动匹配", match.animeTitle, match.episodeTitle).filter { it.isNotBlank() }.joinToString(" · "))
    }

    private suspend fun comments(connection: DanmuApiClient.Connection, episodeId: Long, forceRefresh: Boolean): List<DanmakuItem> {
        // 聚合服务由服务端配置控制简繁转换，评论缓存不按客户端选项重复保存。
        val key = CommentKey(connection.key, episodeId)
        if (!forceRefresh) synchronized(cache) { cache[key] }?.let { return it }
        return client.comments(connection, episodeId).also { items -> synchronized(cache) { cache[key] = items } }
    }
}
