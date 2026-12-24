package com.panpan.tsukimi

import com.panpan.tsukimi.data.bangumi.BgmEpisode
import com.panpan.tsukimi.data.rule.RuleEpisode
import com.panpan.tsukimi.data.rule.RuleRoad
import com.panpan.tsukimi.data.resolve.CapturedPlaylist
import com.panpan.tsukimi.data.resolve.MediaUrls
import com.panpan.tsukimi.data.store.WatchRecord
import com.panpan.tsukimi.ui.player.indexFor
import com.panpan.tsukimi.ui.player.playbackInfo
import com.panpan.tsukimi.ui.player.replacementIndex
import com.panpan.tsukimi.ui.player.sourceEpisodes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PlaybackCompatibilityTest {
    private val record = WatchRecord(42, "test", episodeIndex = 5, episodeNumber = 18, positionMs = 610000, durationMs = 1400000)

    @Test
    fun resumeKeepsSeasonIndexAndEpisodeNumberOnMetadataTimeout() = runTest {
        val info = playbackInfo(record, 5) { delay(15000); error("late") }
        assertEquals(18, info.episodes.single().number)
        assertEquals(5, info.historyOnly?.episodeIndex)
        assertEquals(610000L, info.historyOnly?.positionMs)
        assertEquals(listOf("test"), info.subject.searchNames)
        assertEquals(record, playbackInfo(record, -1) { throw IOException() }.historyOnly)
    }

    @Test
    fun historyNeverReplacesADifferentEpisodeOrSwallowsCancellation() = runTest {
        val failure = IOException()
        val cancel = CancellationException("leave player")
        assertSame(failure, runCatching { playbackInfo(record, 4) { throw failure } }.exceptionOrNull())
        val propagated = runCatching { playbackInfo(record, 5) { throw cancel } }.exceptionOrNull()
        assertTrue(propagated is CancellationException)
        assertEquals(cancel.message, propagated?.message)
    }

    private fun road(names: List<String>) = RuleRoad("test", names.map { RuleEpisode(it, "/$it") })

    @Test
    fun restoredRoadKeepsCurrentEpisodeAndAllowsNextAndPrevious() = runTest {
        val history = record.copy(episodeNumber = 6, episodeTitle = "第六集")
        val initial = playbackInfo(history, 5) { throw IOException() }.episodes
        val road = road((12 downTo 1).map { "第${it}集" })
        val list = sourceEpisodes(history, initial.single(), road, 6)
        assertEquals((1..12).toList(), list.map { it.number })
        assertEquals(12, list.map { it.id }.distinct().size)
        assertTrue(list.all { it.id < 0 })
        assertEquals(5, replacementIndex(initial, 0, list))
        assertSame(initial.single(), list[5])
        assertEquals(4, history.indexFor(list[4].number))
        assertEquals(6, history.indexFor(list[6].number))
        assertNull(replacementIndex(list, 5, initial))
    }

    @Test
    fun sourceSeasonNumbersUseOriginalHistoryOffset() = runTest {
        val current = playbackInfo(record, -1) { throw IOException() }.episodes.single()
        for (names in listOf((1..12).map { "EP$it" }, (13..24).map { "$it" }, List(12) { "正片" })) {
            val list = sourceEpisodes(record, current, road(names), 5)
            assertEquals((13..24).toList(), list.map { it.number })
            assertEquals((0..11).toList(), list.map { record.indexFor(it.number) })
        }
    }

    @Test
    fun skipSpecialsDuplicatesAndGapsWithoutInventingEpisodes() {
        val history = record.copy(episodeNumber = 6)
        val current = BgmEpisode(-6, sort = 6.0)
        val road = road(listOf("SP01", "第5集", "第5.5集", "6", "6", "8", "预告09"))
        val list = sourceEpisodes(history, current, road, 3)
        assertEquals(listOf(5, 6, 8), list.map { it.number })
        assertEquals(7, history.indexFor(list.last().number))
        assertTrue(sourceEpisodes(history, current, road, 0).isEmpty())
        assertTrue(sourceEpisodes(history, current, road(listOf("正片")), 0).isEmpty())
    }

    @Test
    fun lateMetadataFollowsCurrentSelectionAndRejectsAmbiguity() {
        val list = listOf(5, 6, 8).map { BgmEpisode(-it, sort = it.toDouble()) }
        val full = (1..12).map { BgmEpisode(it, sort = it.toDouble()) }
        assertEquals(7, replacementIndex(list, 2, full))
        assertNull(replacementIndex(list, 2, full.take(7)))
        assertNull(replacementIndex(list, 2, full + full[7]))
    }

    @Test
    fun postPlaylistIsServedOnlyAtItsOriginalAddress() {
        val url = "https://cdn.invalid/vod/playlist?key=1"
        val text = "#EXTM3U\n#EXTINF:3,\n1.ts\n#EXT-X-ENDLIST"
        val client = CapturedPlaylist.client(OkHttpClient(), url, text).newBuilder()
            .addInterceptor { throw IOException("network") }.build()
        fun read(u: String) = client.newCall(Request.Builder().url(u).build()).execute().use { it.body.string() }
        assertEquals(text, read(url))
        assertEquals("network", runCatching { read("https://cdn.invalid/vod/1.ts") }.exceptionOrNull()?.message)
        assertFalse(CapturedPlaylist.valid("file:///private/entry", text))
        assertFalse(CapturedPlaylist.valid(url, "#EXTM3U-invalid"))
        assertFalse(CapturedPlaylist.valid(url, text + " ".repeat(CapturedPlaylist.MAX_CHARS)))
    }

    @Test
    fun proxyIsPreservedWhilePlayerPageStillYieldsEmbeddedMedia() {
        val proxy = "https://video.test/__video_proxy__?url=https%3A%2F%2Fcdn.test%2Fa.mp4"
        assertEquals(proxy, MediaUrls.directOrEmbedded(proxy))
        assertEquals("https://cdn.test/a.mp4", MediaUrls.directOrEmbedded(proxy.replace("__video_proxy__", "player")))
    }
}
