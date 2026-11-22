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

    suspend fun search(keyword: String, limit: Int = 40): List<BgmSlimSubject> {
        val body = buildJsonObject {
            put("keyword", keyword)
            put("sort", "match")
            putJsonObject("filter") { put("type", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(2)) }) }
        }.toString()
        val url = "$base/v0/search/subjects?limit=$limit"
        val text = http.fetchText(request(url).post(body.toRequestBody(jsonType)).build())
        return AppJson.decodeFromString(BgmPaged.serializer(BgmSlimSubject.serializer()), text).data
    }

    suspend fun me(token: String): BgmUser {
        val req = Request.Builder().url("$base/v0/me")
            .header("User-Agent", Http.BANGUMI_UA)
            .header("Authorization", "Bearer $token").build()
        return AppJson.decodeFromString(BgmUser.serializer(), http.fetchText(req))
    }

    suspend fun collections(username: String, type: CollectionType, offset: Int = 0, limit: Int = 50): BgmPaged<BgmUserCollection> {
        val url = "$base/v0/users/$username/collections?subject_type=2&type=${type.code}&limit=$limit&offset=$offset"
        return AppJson.decodeFromString(
            BgmPaged.serializer(BgmUserCollection.serializer()),
            http.fetchText(request(url).build()),
        )
    }

    /** 当前用户对某条目的收藏；未收藏返回 null。 */
    suspend fun collectionOf(username: String, subjectId: Int): BgmUserCollection? = try {
        AppJson.decodeFromString(
            BgmUserCollection.serializer(),
            http.fetchText(request("$base/v0/users/$username/collections/$subjectId").build()),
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
