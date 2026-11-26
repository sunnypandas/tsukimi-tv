package com.panpan.tsukimi.data.bangumi

import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.HttpException
import com.panpan.tsukimi.core.fetchText
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Bangumi API（https://api.bgm.tv）。读取接口匿名可用，收藏与进度需要个人访问令牌。
 */
/** Bangumi 搜索每页最多返回 20 条。 */
const val SEARCH_PAGE_SIZE = 20

/** Bangumi 搜索最多能翻到的位置（服务端限制）。 */
const val SEARCH_MAX_OFFSET = 1000

class BangumiApi(
    private val http: OkHttpClient,
    private val tokenProvider: () -> String?,
) {
    private val base = "https://api.bgm.tv"
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun request(url: String, auth: Boolean = true): Request.Builder {
        val b = Request.Builder().url(url).header("User-Agent", Http.BANGUMI_UA).header("Accept", "application/json")
        if (auth) tokenProvider()?.takeIf { it.isNotBlank() }?.let { b.header("Authorization", "Bearer $it") }
        return b
    }

    suspend fun calendar(): List<BgmCalendarDay> {
        val text = http.fetchText(request("$base/calendar", auth = false).build())
        return AppJson.decodeFromString(ListSerializer(BgmCalendarDay.serializer()), text)
    }

    suspend fun subject(id: Int): BgmSubject =
        AppJson.decodeFromString(BgmSubject.serializer(), http.fetchText(request("$base/v0/subjects/$id").build()))

    /** 关联的动画条目，按关系排序（前传、续集在前）。 */
    suspend fun related(subjectId: Int): List<BgmRelated> {
        val text = http.fetchText(request("$base/v0/subjects/$subjectId/subjects").build())
        return AppJson.decodeFromString(ListSerializer(BgmRelated.serializer()), text)
            .filter { it.type == 2 }
            .sortedBy { it.order }
    }

    /** 正片（type=0）全部分集。 */
    suspend fun episodes(subjectId: Int): List<BgmEpisode> {
        val all = mutableListOf<BgmEpisode>()
        var offset = 0
        while (true) {
            val url = "$base/v0/episodes".toHttpUrl().newBuilder()
                .addQueryParameter("subject_id", subjectId.toString())
                .addQueryParameter("type", "0")
                .addQueryParameter("limit", "200")
                .addQueryParameter("offset", offset.toString())
                .build().toString()
            val page = AppJson.decodeFromString(
                BgmPaged.serializer(BgmEpisode.serializer()),
                http.fetchText(request(url).build()),
            )
            all += page.data
            offset += page.data.size
            if (page.data.isEmpty() || offset >= page.total) break
        }
        return all.sortedBy { it.sort }
    }

    /**
     * 条目搜索（支持筛选）。Bangumi 每页最多 20 条，最多只能翻到第 1000 条左右；
     * 关键词可以为空，此时就是“按条件浏览”。
     */
    suspend fun searchPage(
        keyword: String,
        filters: SubjectFilters = SubjectFilters(),
        offset: Int = 0,
        limit: Int = SEARCH_PAGE_SIZE,
    ): BgmPaged<BgmSlimSubject> {
        val body = SubjectSearchRequest.body(keyword, filters).toString()
        val url = "$base/v0/search/subjects?limit=$limit&offset=$offset"
        val text = http.fetchText(request(url).post(body.toRequestBody(jsonType)).build())
        return AppJson.decodeFromString(BgmPaged.serializer(BgmSlimSubject.serializer()), text)
    }

    /** 只按关键词搜第一页（选源匹配等场景用）。 */
    suspend fun search(keyword: String): List<BgmSlimSubject> =
        searchPage(keyword, SubjectFilters(sort = SearchSort.Match)).data

    suspend fun me(token: String): BgmUser {
        val req = Request.Builder().url("$base/v0/me")
            .header("User-Agent", Http.BANGUMI_UA)
            .header("Authorization", "Bearer $token").build()
        return AppJson.decodeFromString(BgmUser.serializer(), http.fetchText(req))
    }

    suspend fun collections(username: String, type: CollectionType, offset: Int = 0, limit: Int = 50): BgmPaged<BgmUserCollection> {
        val url = "$base/v0/users".toHttpUrl().newBuilder()
            .addPathSegment(username)
            .addPathSegment("collections")
            .addQueryParameter("subject_type", "2")
            .addQueryParameter("type", type.code.toString())
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", offset.toString())
            .build().toString()
        return AppJson.decodeFromString(
            BgmPaged.serializer(BgmUserCollection.serializer()),
            http.fetchText(request(url).build()),
        )
    }

    /** 当前用户对某条目的收藏；未收藏返回 null。 */
    suspend fun collectionOf(username: String, subjectId: Int): BgmUserCollection? = try {
        val url = "$base/v0/users".toHttpUrl().newBuilder()
            .addPathSegment(username)
            .addPathSegment("collections")
            .addPathSegment(subjectId.toString())
            .build().toString()
        AppJson.decodeFromString(
            BgmUserCollection.serializer(),
            http.fetchText(request(url).build()),
        )
    } catch (e: HttpException) {
        if (e.code == 404) null else throw e
    }

    suspend fun setCollection(subjectId: Int, type: CollectionType) {
        val body = buildJsonObject { put("type", type.code) }.toString()
        http.fetchText(request("$base/v0/users/-/collections/$subjectId").post(body.toRequestBody(jsonType)).build())
    }

    suspend fun episodeStatus(subjectId: Int): List<BgmUserEpisode> {
        val url = "$base/v0/users/-/collections/$subjectId/episodes?episode_type=0&limit=1000"
        return AppJson.decodeFromString(
            BgmPaged.serializer(BgmUserEpisode.serializer()),
            http.fetchText(request(url).build()),
        ).data
    }

    /** 标记单集为看过（type=2）。 */
    suspend fun markEpisodeWatched(episodeId: Int) {
        val body = buildJsonObject { put("type", 2) }.toString()
        http.fetchText(request("$base/v0/users/-/collections/-/episodes/$episodeId").put(body.toRequestBody(jsonType)).build())
    }
}
