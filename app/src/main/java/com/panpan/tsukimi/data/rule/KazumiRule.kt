package com.panpan.tsukimi.data.rule

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Kazumi 规则（与 Predidit/KazumiRules 的 JSON 格式兼容）。
 * 只声明本应用用到的字段，其余字段在解析时忽略。
 */
@Serializable
data class KazumiRule(
    val api: String = "1",
    val type: String = "anime",
    val name: String,
    val version: String = "",
    val muliSources: Boolean = true,
    val useWebview: Boolean = true,
    val useNativePlayer: Boolean = true,
    val usePost: Boolean = false,
    val useLegacyParser: Boolean = false,
    val adBlocker: Boolean = false,
    val userAgent: String = "",
    @SerialName("baseURL") val baseUrl: String = "",
    @SerialName("searchURL") val searchUrl: String = "",
    val searchList: String = "",
    val searchName: String = "",
    val searchResult: String = "",
    val chapterRoads: String = "",
    val chapterResult: String = "",
    val referer: String = "",
    val searchMode: String = MODE_XPATH,
    val chapterMode: String = MODE_XPATH,
    val searchApiConfig: ApiSearchConfig? = null,
    val chapterApiConfig: ApiChapterConfig? = null,
    val antiCrawlerConfig: AntiCrawlerConfig? = null,
) {
    val usesApiSearch get() = searchMode == MODE_API
    val usesApiChapter get() = chapterMode == MODE_API

    /** 需要验证码的站点在电视上无法自动通过，默认不参与自动搜索。 */
    val needsCaptcha get() = antiCrawlerConfig?.enabled == true

    companion object {
        const val MODE_XPATH = "xpath"
        const val MODE_API = "api"
    }
}

@Serializable
data class ApiRequestConfig(
    val method: String = "GET",
    val url: String = "",
    val headers: Map<String, JsonElement> = emptyMap(),
    val query: Map<String, JsonElement> = emptyMap(),
    val bodyType: String = "none",
    val body: JsonElement? = null,
)

@Serializable
data class ApiSearchConfig(
    val request: ApiRequestConfig = ApiRequestConfig(),
    val listPath: String = "\$.data[*]",
    val namePath: String = "\$.name",
    val sourcePath: String = "\$.url",
    val sourceTemplate: String = "",
)

@Serializable
data class ApiEpisodePageConfig(
    val url: String = "",
    val query: Map<String, JsonElement> = emptyMap(),
)

@Serializable
data class ApiChapterConfig(
    val request: ApiRequestConfig = ApiRequestConfig(),
    val format: String = "nested",
    val roadsPath: String = "\$.data.roads[*]",
    val roadNamePath: String = "\$.name",
    val episodesPath: String = "\$.episodes[*]",
    val episodeNamePath: String = "\$.name",
    val episodeUrlPath: String = "\$.url",
    val roadNamesPath: String = "",
    val roadEpisodesPath: String = "",
    val roadSeparator: String = "\$\$\$",
    val episodeSeparator: String = "#",
    val fieldSeparator: String = "\$",
    val variables: Map<String, String> = emptyMap(),
    val episodePage: ApiEpisodePageConfig? = null,
)

@Serializable
data class AntiCrawlerConfig(
    val enabled: Boolean = false,
    val captchaType: Int? = null,
    val captchaDetectType: String? = null,
    val captchaDetectValue: String = "",
    val captchaImage: String = "",
    val captchaButton: String = "",
)

/** 仓库 index.json 中的一项。 */
@Serializable
data class RuleIndexEntry(
    val name: String,
    val version: String = "",
    val useNativePlayer: Boolean = true,
    val antiCrawlerEnabled: Boolean = false,
    val author: String = "",
    val lastUpdate: Long = 0,
)

data class SearchItem(val name: String, val src: String)

data class RuleEpisode(val name: String, val url: String)

data class RuleRoad(val name: String, val episodes: List<RuleEpisode>)

sealed class RuleException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NoResult(rule: String) : RuleException("$rule：没有搜索结果")
    class Captcha(rule: String) : RuleException("$rule：需要验证码")
    class Format(rule: String, detail: String) : RuleException("$rule：规则格式错误（$detail）")
    class Network(rule: String, cause: Throwable) : RuleException("$rule：网络错误（${cause.message}）", cause)
}
