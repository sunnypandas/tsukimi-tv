package com.panpan.tsukimi.ui.player

import com.panpan.tsukimi.core.Episodes
import com.panpan.tsukimi.data.bangumi.BgmEpisode
import com.panpan.tsukimi.data.rule.RuleRoad
import com.panpan.tsukimi.data.bangumi.BgmSubject
import com.panpan.tsukimi.data.store.WatchRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal data class PlaybackInfo(
    val subject: BgmSubject,
    val episodes: List<BgmEpisode>,
    val historyOnly: WatchRecord? = null,
)

/** 先用历史记录恢复当前集，等解析出实际线路后再补选集。 */
internal suspend fun playbackInfo(
    record: WatchRecord?,
    requestedIndex: Int,
    load: suspend () -> PlaybackInfo,
): PlaybackInfo {
    if (record == null || record.subjectName.isBlank() || record.episodeNumber <= 0 ||
        record.episodeIndex < 0 || (requestedIndex >= 0 && record.episodeIndex != requestedIndex)
    ) return load()
    val remote = try {
        withTimeoutOrNull(5_000) { load() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    if (remote != null && remote.episodes.isNotEmpty()) return remote
    return PlaybackInfo(
        BgmSubject(record.subjectId, name = record.subjectName),
        listOf(BgmEpisode(id = -record.episodeNumber, name = record.episodeTitle, sort = record.episodeNumber.toDouble())),
        record,
    )
}

/** 选集面板可能缺集，且续作的集号不一定从 1 开始。历史、解析和弹幕仍用本季下标。 */
internal fun WatchRecord.indexFor(number: Int): Int = episodeIndex + (number - episodeNumber)

private val extraEpisode = Regex("""(?i)^(?:SP|OVA|OAD|PV|预告|花絮|特典|番外)|\d+\.\d+""")

/** 只使用命中线路的实际条目。负数 ID 仅作本地列表的稳定键，不能提交给 Bangumi。 */
internal fun sourceEpisodes(
    record: WatchRecord,
    current: BgmEpisode,
    road: RuleRoad,
    selected: Int,
): List<BgmEpisode> {
    if (selected !in road.episodes.indices || road.episodes.size < 2) return emptyList()
    val numbers = road.episodes.map { ep ->
        if (extraEpisode.containsMatchIn(ep.name.trim())) null
        else Episodes.parseNumber(ep.name)?.takeIf { it > 0 && it % 1.0 == 0.0 }?.toInt()
    }
    val unnumbered = numbers.all { it == null } &&
        road.episodes.none { extraEpisode.containsMatchIn(it.name.trim()) }
    // 同一季有的源从 01 起，有的接上季编号。以实际命中的集对齐两边。
    val anchor = if (unnumbered) selected else numbers[selected] ?: return emptyList()
    return road.episodes.mapIndexedNotNull { i, episode ->
        val raw = if (unnumbered) i else numbers[i] ?: return@mapIndexedNotNull null
        val number = current.number + (raw - anchor)
        when {
            number <= 0 || record.indexFor(number) < 0 -> null
            number == current.number -> current
            else -> BgmEpisode(id = -number, name = episode.name, sort = number.toDouble())
        }
    }.distinctBy { it.number }.sortedBy { it.number }
}

/** 后台结果回来时用户可能已切集，按此刻的集号定位，避免短线路把已有列表截断。 */
internal fun replacementIndex(
    previous: List<BgmEpisode>,
    index: Int,
    replacement: List<BgmEpisode>,
): Int? {
    if (replacement.size < previous.size) return null
    val number = previous.getOrNull(index)?.number ?: return null
    return replacement.indices.singleOrNull { replacement[it].number == number }
}
