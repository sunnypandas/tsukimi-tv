package com.panpan.tsukimi

import com.panpan.tsukimi.core.Episodes
import com.panpan.tsukimi.core.Titles
import com.panpan.tsukimi.data.danmaku.DandanplayClient
import com.panpan.tsukimi.data.resolve.MediaUrls
import com.panpan.tsukimi.data.rule.RuleEpisode
import com.panpan.tsukimi.data.rule.RuleRoad
import com.panpan.tsukimi.source.SourceSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchingTest {
    @Test
    fun seasonDetection() {
        assertEquals(2, Titles.seasonOf("葬送的芙莉莲 第二季"))
        assertEquals(3, Titles.seasonOf("Season 3"))
        assertEquals(12, Titles.seasonOf("第十二期"))
        assertNull(Titles.seasonOf("孤独摇滚！"))
        assertEquals("葬送的芙莉莲", Titles.stripSeason("葬送的芙莉莲 第二季"))
    }

    @Test
    fun matchPrefersSameSeason() {
        val names = listOf("葬送的芙莉莲 第二季", "葬送のフリーレン 第2期")
        val s2 = Titles.matchScore(names, "葬送的芙莉莲 第二季")
        val s1 = Titles.matchScore(names, "葬送的芙莉莲")
        val other = Titles.matchScore(names, "间谍过家家")
        assertTrue("same season should win: $s2 vs $s1", s2 > s1)
        assertTrue(s2 >= 0.9)
        assertTrue(other < SourceSession.MIN_MATCH)
    }

    @Test
    fun matchToleratesPunctuationAndWidth() {
        assertTrue(Titles.matchScore(listOf("孤独摇滚！"), "孤独摇滚") > 0.9)
        assertTrue(Titles.matchScore(listOf("ＳＰＹ×ＦＡＭＩＬＹ"), "SPY×FAMILY") > 0.9)
        assertTrue(Titles.matchScore(listOf("间谍过家家"), "间谍过家家 第二季") < 0.7)
    }

    @Test
    fun spinOffsDoNotMatch() {
        val names = listOf("航海王", "ONE PIECE", "海贼王")
        assertTrue(Titles.matchScore(names, "海贼王") >= 0.99)
        assertTrue(Titles.matchScore(names, "海贼王[800+]") >= 0.99)
        assertTrue(Titles.matchScore(listOf("葬送的芙莉莲"), "葬送的芙莉莲（TV版）") >= 0.99)
        assertTrue(Titles.matchScore(names, "海贼王谈恋爱") < SourceSession.MIN_MATCH)
        assertTrue(Titles.matchScore(names, "航海王 粉丝来信") < SourceSession.MIN_MATCH)
        assertTrue(Titles.matchScore(listOf("葬送的芙莉莲"), "剧场版 葬送的芙莉莲") < SourceSession.MIN_MATCH)
        // 站点省略副标题仍应匹配
        assertTrue(Titles.matchScore(listOf("关于我转生变成史莱姆这档事 第三季"), "转生史莱姆 第三季") < 1.0)
        assertTrue(Titles.matchScore(listOf("Re：从零开始的异世界生活 第三季"), "Re:从零开始的异世界生活 第三季") >= 0.99)
    }

    @Test
    fun episodeNumbers() {
        assertEquals(1.0, Episodes.parseNumber("第01集")!!, 0.0)
        assertEquals(12.0, Episodes.parseNumber("12")!!, 0.0)
        assertEquals(3.0, Episodes.parseNumber("EP03")!!, 0.0)
        assertEquals(13.0, Episodes.parseNumber("13 完结")!!, 0.0)
        assertEquals(5.0, Episodes.parseNumber("第5话")!!, 0.0)
    }

    @Test
    fun pickEpisodeByNumberThenIndex() {
        val roads = listOf(
            RuleRoad("A", listOf(RuleEpisode("第01集", "a1"), RuleEpisode("第03集", "a3"))),
            RuleRoad("B", listOf(RuleEpisode("01", "b1"), RuleEpisode("02", "b2"), RuleEpisode("03", "b3"))),
        )
        assertEquals(1 to 1, SourceSession.pickEpisode(roads, roadHint = 1, number = 2, index = 1))
        assertEquals(0 to 1, SourceSession.pickEpisode(roads, roadHint = 0, number = 3, index = 2))
        assertEquals(1 to 1, SourceSession.pickEpisode(roads, roadHint = 0, number = 2, index = 1))
    }

    @Test
    fun strictEpisodeSelectionSkipsMissingNumbersAndKeepsMovieAlternatives() {
        val series = listOf(RuleRoad("默认", listOf(RuleEpisode("第01集", "a1"), RuleEpisode("第03集", "a3"))))
        assertNull(SourceSession.pickEpisode(series, roadHint = 0, number = 2, index = 1, strictNumbers = true))
        assertEquals(0 to 1, SourceSession.pickEpisode(series, roadHint = 0, number = 3, index = 2, strictNumbers = true))

        val movie = listOf(
            RuleRoad("TC中字", listOf(RuleEpisode("TC中字", "first"))),
            RuleRoad("抢先版", listOf(RuleEpisode("抢先版", "second"))),
        )
        assertEquals(
            listOf(1 to 0, 0 to 0),
            SourceSession.episodeChoices(movie, roadHint = 1, number = 1, index = 0, strictNumbers = true),
        )
    }

    @Test
    fun mediaUrlDetection() {
        assertTrue(MediaUrls.isDirect("https://cdn.x.com/a/index.m3u8?t=1"))
        assertTrue(MediaUrls.isDirect("https://cdn.x.com/v.mp4"))
        assertEquals(
            "https://cdn.x.com/a/index.m3u8",
            MediaUrls.directOrEmbedded("https://p.x.com/player/?url=https%3A%2F%2Fcdn.x.com%2Fa%2Findex.m3u8&next=1"),
        )
        assertNull(MediaUrls.directOrEmbedded("https://p.x.com/play/12.html"))
        // 查询参数里夹带 m3u8 的播放页本身不是直链（真机上 giriGiriLove 的 atom.php 曾被误判）
        val page = "https://pl.girigirilove.com/addons/aplyer/atom.php?key=0&url=https://akua.girigirilove.com/a/26/playlist.m3u8"
        assertFalse(MediaUrls.isDirect(page))
        assertEquals("https://akua.girigirilove.com/a/26/playlist.m3u8", MediaUrls.directOrEmbedded(page))
        assertTrue(MediaUrls.isDirect("https://cdn.x.com/hls/abc.m3u8/index"))
        assertTrue(MediaUrls.isBlockedResource("https://x.com/a.png?x=1"))
    }

    @Test
    fun macCmsFastPath() {
        val enc0 = """<script type="text/javascript">var player_aaaa={"flag":"play","encrypt":0,"link":"/watch/44/1/1.html","url":"https:\\/\\/play.xfvod.pro:8088\\/Z\\/S1\\/01.mp4","from":"xfy2","vod_data":{"vod_name":"x"}}</script>"""
        assertEquals("https://play.xfvod.pro:8088/Z/S1/01.mp4", MediaUrls.fromMacCmsPlayer(enc0))
        val enc2 = """<script>var player_aaaa={"encrypt":2,"url":"aHR0cHMlM0ElMkYlMkZjZG4ueC5jb20lMkZhJTJGaW5kZXgubTN1OA==","from":"lmm"};</script>"""
        assertEquals("https://cdn.x.com/a/index.m3u8", MediaUrls.fromMacCmsPlayer(enc2))
        val id = """<script>var player_aaaa={"encrypt":0,"url":"1071_0bc3bubemaac7yagxva7fnss2dieiygqersa","from":"vxdev"}</script>"""
        assertNull(MediaUrls.fromMacCmsPlayer(id))
    }

    @Test
    fun dandanSignature() {
        // python3: base64(sha256(b"app1700000000/api/v2/comment/123secret"))
        assertEquals(
            "3091E9aIzUKueZQo40ziVgMWhqU/Mjc2BN83n8u3W1c=",
            DandanplayClient.sign("app", 1700000000, "/api/v2/comment/123", "secret"),
        )
    }
}
