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
    val titleAliases: Map<String, String> = emptyMap(),
    val chapterLinkConfig: ChapterLinkConfig? = null,
    val playbackApiConfig: PlaybackApiConfig? = null,
) {
    val usesApiSearch get() = searchMode == MODE_API
    val usesApiChapter get() = chapterMode == MODE_API

    /** 站点有反爬验证：类型 2/3 后台自动通过，类型 1（图片验证码）需要用户输入一次。 */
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

/** 选集按钮携带 ID 时，用详情页和按钮的 ID 生成选集地址。 */
@Serializable
data class ChapterLinkConfig(
    val detailIdPattern: String,
    val episodeIdAttribute: String,
    val urlTemplate: String,
    val sortByEpisodeNumber: Boolean = false,
    val unnumberedAsRoads: Boolean = false,
)

/** 选集地址返回 JSON 播放线路时，从响应中读取视频地址。 */
@Serializable
data class PlaybackApiConfig(
    val urlListPath: String,
    val headers: Map<String, String> = emptyMap(),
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
    /** 1 图片验证码（需要用户输入）· 2 自动点击验证按钮 · 3 执行规则提供的脚本 */
    val captchaType: Int = TYPE_IMAGE,
    /** 1 XPath · 2 文本 · 3 正则；兼容数字与文字两种写法。 */
    val captchaDetectType: String? = null,
    val captchaDetectValue: String = "",
    val captchaImage: String = "",
    val captchaInput: String = "",
    val captchaButton: String = "",
    val captchaScript: String = "",
) {
    val detectKind: Int
        get() = when (captchaDetectType?.trim()?.lowercase()) {
            "2", "text" -> DETECT_TEXT
            "3", "regex" -> DETECT_REGEX
            else -> DETECT_XPATH
        }

    val needsUser: Boolean get() = captchaType != TYPE_BUTTON && captchaType != TYPE_SCRIPT

    companion object {
        const val TYPE_IMAGE = 1
        const val TYPE_BUTTON = 2
        const val TYPE_SCRIPT = 3
        const val DETECT_XPATH = 1
        const val DETECT_TEXT = 2
        const val DETECT_REGEX = 3
    }
}

/** 仓库 index.json 中的一项。 */
@Serializable
data class RuleIndexEntry(
    val name: String,
    val version: String = "",
    val useNativePlayer: Boolean = true,
    val antiCrawlerEnabled: Boolean = false,
    val author: String = "",
    val lastUpdate: Long = 0,
    val deprecated: Boolean = false,
)

data class SearchItem(val name: String, val src: String)

data class RuleEpisode(val name: String, val url: String)

data class RuleRoad(val name: String, val episodes: List<RuleEpisode>)

sealed class RuleException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NoResult(rule: String) : RuleException("$rule：没有搜索结果")
    /** [url] 是出现验证页的地址，验证时用 WebView 打开它。 */
    class Captcha(rule: String, val url: String = "") : RuleException("$rule：需要验证码")
    class Format(rule: String, detail: String) : RuleException("$rule：规则格式错误（$detail）")
    class Network(rule: String, cause: Throwable) : RuleException("$rule：网络错误（${cause.message}）", cause)
}
