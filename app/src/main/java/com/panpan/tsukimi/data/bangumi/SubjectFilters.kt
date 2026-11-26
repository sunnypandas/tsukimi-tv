package com.panpan.tsukimi.data.bangumi

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.Calendar

/** 搜索排序。[Auto]：有关键词按匹配度，没有关键词按热度。 */
enum class SearchSort(val label: String, val api: String?) {
    Auto("默认", null),
    Heat("热度", "heat"),
    Rank("排名", "rank"),
    Score("评分", "score"),
    Match("匹配度", "match"),
}

/** 季度，按开播月份划分（与 Bangumi 的“2025年10月”这类季度标签一致）。 */
enum class Season(val label: String, val startMonth: Int) {
    Winter("冬季（1月）", 1),
    Spring("春季（4月）", 4),
    Summer("夏季（7月）", 7),
    Autumn("秋季（10月）", 10),
    ;

    val shortLabel: String get() = label.substringBefore('（')

    companion object {
        fun of(month: Int): Season = entries.last { month >= it.startMonth }
    }
}

/**
 * 番剧筛选条件。地区、类型、来源和大部分题材走 Bangumi 的公共标签（meta_tags，维基维护、较准确）；
 * “异世界”“治愈”这类不在公共标签里的题材走用户标签（tag）。
 */
@kotlinx.serialization.Serializable
data class SubjectFilters(
    /** [FilterCatalog.YEAR_BEFORE] 表示“更早”（2000 年以前）。 */
    val year: Int? = null,
    /** 只在选了具体年份时生效。 */
    val season: Season? = null,
    val region: String? = null,
    val format: String? = null,
    val source: String? = null,
    val genres: Set<String> = emptySet(),
    /** 最低评分（含）。 */
    val minScore: Int? = null,
    val sort: SearchSort = SearchSort.Auto,
) {
    /** 除排序外是否设置了任何筛选（排序本身不构成“按条件浏览”）。 */
    val hasConditions: Boolean
        get() = year != null || region != null || format != null || source != null || genres.isNotEmpty() || minScore != null

    val isDefault: Boolean get() = this == SubjectFilters()
}

/** 筛选项的可选值（均已对 Bangumi 实测有结果）。 */
object FilterCatalog {
    /** 年份列表里的“更早”。 */
    const val YEAR_BEFORE = 1999

    val regions = listOf("日本", "中国", "欧美", "美国", "韩国")
    val formats = listOf("TV", "剧场版", "OVA", "WEB", "短片")
    val sources = listOf("原创", "漫画改", "小说改", "游戏改")

    /** 公共标签里的题材。 */
    val metaGenres = listOf(
        "恋爱", "校园", "日常", "奇幻", "科幻", "战斗", "冒险", "悬疑", "推理", "喜剧",
        "百合", "后宫", "运动", "音乐", "机战", "穿越", "玄幻", "历史", "美食", "职场",
    )

    /** 不在公共标签里、按用户标签筛的题材。 */
    val tagGenres = listOf("异世界", "治愈", "热血", "搞笑", "偶像", "魔法少女", "催泪", "泡面番")

    val genres = metaGenres + tagGenres
    val scores = listOf(6, 7, 8)

    fun years(now: Int = currentYear()): List<Int> = (now downTo 2000).toList() + YEAR_BEFORE

    fun yearLabel(y: Int) = if (y == YEAR_BEFORE) "2000 年以前" else "$y 年"

    fun currentYear(): Int = Calendar.getInstance().get(Calendar.YEAR)
    fun currentSeason(): Season = Season.of(Calendar.getInstance().get(Calendar.MONTH) + 1)
}

/** 组装 POST /v0/search/subjects 的请求体（纯函数，便于测试）。 */
object SubjectSearchRequest {
    fun body(keyword: String, f: SubjectFilters): JsonObject = buildJsonObject {
        val kw = keyword.trim()
        put("keyword", kw)
        val sort = f.sort.api ?: if (kw.isEmpty()) "heat" else "match"
        put("sort", sort)
        putJsonObject("filter") {
            put("type", JsonArray(listOf(JsonPrimitive(2))))
            put("nsfw", false)
            val meta = listOfNotNull(f.region, f.format, f.source) + f.genres.filter { it !in FilterCatalog.tagGenres }
            if (meta.isNotEmpty()) put("meta_tags", meta.toJsonArray())
            val tags = f.genres.filter { it in FilterCatalog.tagGenres }
            if (tags.isNotEmpty()) put("tag", tags.toJsonArray())
            airDate(f)?.let { put("air_date", it.toJsonArray()) }
            f.minScore?.let { put("rating", listOf(">=$it").toJsonArray()) }
            // 按排名排序时排除没有排名的条目，否则它们会排在最前面
            if (sort == "rank") put("rank", listOf(">0").toJsonArray())
        }
    }

    /** 年份 / 季度 → 播出日期范围（左闭右开）。 */
    fun airDate(f: SubjectFilters): List<String>? {
        val y = f.year ?: return null
        if (y == FilterCatalog.YEAR_BEFORE) return listOf("<2000-01-01")
        val s = f.season ?: return listOf(">=$y-01-01", "<${y + 1}-01-01")
        val start = "%04d-%02d-01".format(y, s.startMonth)
        val endMonth = s.startMonth + 3
        val end = if (endMonth > 12) "%04d-01-01".format(y + 1) else "%04d-%02d-01".format(y, endMonth)
        return listOf(">=$start", "<$end")
    }

    private fun List<String>.toJsonArray() = JsonArray(map { JsonPrimitive(it) })
}

/** 收藏的一组筛选条件。 */
@kotlinx.serialization.Serializable
data class SavedFilter(val name: String, val filters: SubjectFilters)
