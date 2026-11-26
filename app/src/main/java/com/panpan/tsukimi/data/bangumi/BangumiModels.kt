package com.panpan.tsukimi.data.bangumi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class BgmImages(
    val large: String? = null,
    val common: String? = null,
    val medium: String? = null,
    val small: String? = null,
    val grid: String? = null,
) {
    val poster: String? get() = (common ?: large ?: medium)?.https()
    val backdrop: String? get() = (large ?: common)?.https()
}

private fun String.https() = if (startsWith("http://")) "https://" + removePrefix("http://") else this

@Serializable
data class BgmRating(val rank: Int? = null, val total: Int? = null, val score: Double? = null)

@Serializable
data class BgmCollectionStat(
    val wish: Int = 0,
    val collect: Int = 0,
    val doing: Int = 0,
    @SerialName("on_hold") val onHold: Int = 0,
    val dropped: Int = 0,
)

@Serializable
data class BgmTag(val name: String, val count: Int = 0)

@Serializable
data class InfoboxItem(val key: String, val value: JsonElement? = null)

/** v0 条目详情。 */
@Serializable
data class BgmSubject(
    val id: Int,
    val type: Int = 2,
    val name: String = "",
    @SerialName("name_cn") val nameCn: String = "",
    val summary: String = "",
    val date: String? = null,
    val images: BgmImages? = null,
    val rating: BgmRating? = null,
    val collection: BgmCollectionStat? = null,
    val tags: List<BgmTag> = emptyList(),
    val eps: Int = 0,
    @SerialName("total_episodes") val totalEpisodes: Int = 0,
    val infobox: List<InfoboxItem> = emptyList(),
) {
    val displayName: String get() = nameCn.ifBlank { name }

    /** 中文名、原名与 infobox 里的“别名”，用于在片源站搜索与匹配。 */
    val searchNames: List<String>
        get() {
            val aliases = infobox.firstOrNull { it.key == "别名" }?.value.let { v ->
                when (v) {
                    is JsonArray -> v.mapNotNull { e ->
                        when (e) {
                            is JsonObject -> (e["v"] as? JsonPrimitive)?.contentOrNull
                            is JsonPrimitive -> e.contentOrNull
                            else -> null
                        }
                    }
                    is JsonPrimitive -> listOfNotNull(v.contentOrNull)
                    else -> emptyList()
                }
            }
            return (listOf(nameCn, name) + aliases).map { it.trim() }.filter { it.isNotBlank() }.distinct()
        }
}

/** 时间表 /calendar 与搜索结果里的精简条目。 */
@Serializable
data class BgmSlimSubject(
    val id: Int,
    val name: String = "",
    @SerialName("name_cn") val nameCn: String = "",
    val images: BgmImages? = null,
    val rating: BgmRating? = null,
    val score: Double? = null,
    val date: String? = null,
    @SerialName("air_date") val airDate: String? = null,
    val eps: Int? = null,
    val collection: JsonElement? = null,
) {
    val displayName: String get() = nameCn.ifBlank { name }
    val displayScore: Double? get() = rating?.score?.takeIf { it > 0 } ?: score?.takeIf { it > 0 }

    /** 时间表条目带有“在看人数”，用于排出本季热门。 */
    val doingCount: Int
        get() = ((collection as? JsonObject)?.get("doing") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
}

@Serializable
data class BgmWeekday(val id: Int, val cn: String = "")

@Serializable
data class BgmCalendarDay(val weekday: BgmWeekday, val items: List<BgmSlimSubject> = emptyList())

@Serializable
data class BgmEpisode(
    val id: Int,
    val type: Int = 0,
    val name: String = "",
    @SerialName("name_cn") val nameCn: String = "",
    val sort: Double = 0.0,
    val ep: Double? = null,
    val airdate: String = "",
    val duration: String = "",
    val desc: String = "",
) {
    /** 本季内的集数（续作条目 sort 可能从 13 开始，ep 从 1 开始）。 */
    val number: Int get() = (ep?.takeIf { it > 0 } ?: sort).toInt()
    val title: String get() = nameCn.ifBlank { name }
}

@Serializable
data class BgmPaged<T>(
    val total: Int = 0,
    val limit: Int = 0,
    val offset: Int = 0,
    val data: List<T> = emptyList(),
)

@Serializable
data class BgmUser(
    val id: Int = 0,
    val username: String = "",
    val nickname: String = "",
    val avatar: BgmImages? = null,
)

/** 收藏类型：1 想看 2 看过 3 在看 4 搁置 5 抛弃。 */
enum class CollectionType(val code: Int, val label: String) {
    Wish(1, "想看"), Done(2, "看过"), Doing(3, "在看"), OnHold(4, "搁置"), Dropped(5, "抛弃");

    companion object {
        fun of(code: Int?) = entries.firstOrNull { it.code == code }
    }
}

@Serializable
data class BgmUserCollection(
    @SerialName("subject_id") val subjectId: Int,
    val type: Int = 0,
    @SerialName("ep_status") val epStatus: Int = 0,
    @SerialName("updated_at") val updatedAt: String = "",
    val subject: BgmSlimSubject? = null,
)

@Serializable
data class BgmUserEpisode(val episode: BgmEpisode, val type: Int = 0)

/** 关联条目（前传、续集、剧场版等）。 */
@Serializable
data class BgmRelated(
    val id: Int,
    val type: Int = 0,
    val name: String = "",
    @SerialName("name_cn") val nameCn: String = "",
    val images: BgmImages? = null,
    val relation: String = "",
) {
    val displayName: String get() = nameCn.ifBlank { name }

    /** 越小越靠前：先前传/续集，再剧场版、番外，最后衍生。 */
    val order: Int
        get() = RELATION_ORDER.indexOf(relation).let { if (it < 0) RELATION_ORDER.size else it }

    companion object {
        private val RELATION_ORDER = listOf("前传", "续集", "主线故事", "剧场版", "总集篇", "番外篇", "全集", "不同演绎", "角色出演", "相同世界观", "衍生", "其他")
    }
}
