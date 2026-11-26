package com.panpan.tsukimi

import com.panpan.tsukimi.data.bangumi.FilterCatalog
import com.panpan.tsukimi.data.bangumi.SearchSort
import com.panpan.tsukimi.data.bangumi.Season
import com.panpan.tsukimi.data.bangumi.SubjectFilters
import com.panpan.tsukimi.data.bangumi.SubjectSearchRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFiltersTest {
    private fun JsonObject.filter() = this["filter"] as JsonObject
    private fun JsonObject.strings(key: String) = (this[key] as? JsonArray)?.map { it.jsonPrimitive.content }

    @Test
    fun defaultSortDependsOnKeyword() {
        assertEquals("match", SubjectSearchRequest.body("芙莉莲", SubjectFilters())["sort"]!!.jsonPrimitive.content)
        assertEquals("heat", SubjectSearchRequest.body("  ", SubjectFilters(region = "中国"))["sort"]!!.jsonPrimitive.content)
        assertEquals("score", SubjectSearchRequest.body("x", SubjectFilters(sort = SearchSort.Score))["sort"]!!.jsonPrimitive.content)
    }

    @Test
    fun metaTagsAndUserTagsAreSplit() {
        val f = SubjectFilters(region = "日本", format = "TV", source = "漫画改", genres = setOf("恋爱", "异世界", "治愈"))
        val filter = SubjectSearchRequest.body("", f).filter()
        assertEquals(listOf("日本", "TV", "漫画改", "恋爱"), filter.strings("meta_tags"))
        assertEquals(setOf("异世界", "治愈"), filter.strings("tag")!!.toSet())
        assertEquals(listOf("2"), filter.strings("type"))
        assertEquals("false", filter["nsfw"]!!.jsonPrimitive.content)
    }

    @Test
    fun emptyFiltersOmitOptionalFields() {
        val filter = SubjectSearchRequest.body("abc", SubjectFilters()).filter()
        assertNull(filter["meta_tags"]); assertNull(filter["tag"]); assertNull(filter["air_date"]); assertNull(filter["rating"]); assertNull(filter["rank"])
    }

    @Test
    fun yearAndSeasonBecomeDateRange() {
        assertEquals(listOf(">=2025-01-01", "<2026-01-01"), SubjectSearchRequest.airDate(SubjectFilters(year = 2025)))
        assertEquals(listOf(">=2025-10-01", "<2026-01-01"), SubjectSearchRequest.airDate(SubjectFilters(year = 2025, season = Season.Autumn)))
        assertEquals(listOf(">=2026-04-01", "<2026-07-01"), SubjectSearchRequest.airDate(SubjectFilters(year = 2026, season = Season.Spring)))
        assertEquals(listOf("<2000-01-01"), SubjectSearchRequest.airDate(SubjectFilters(year = FilterCatalog.YEAR_BEFORE, season = Season.Spring)))
        assertNull(SubjectSearchRequest.airDate(SubjectFilters(season = Season.Spring)))
    }

    @Test
    fun scoreAndRankSort() {
        val filter = SubjectSearchRequest.body("", SubjectFilters(minScore = 8, sort = SearchSort.Rank)).filter()
        assertEquals(listOf(">=8"), filter.strings("rating"))
        assertEquals(listOf(">0"), filter.strings("rank"))
    }

    @Test
    fun conditionsFlag() {
        assertFalse(SubjectFilters(sort = SearchSort.Heat).hasConditions)
        assertTrue(SubjectFilters(genres = setOf("百合")).hasConditions)
        assertEquals(Season.Autumn, Season.of(11))
        assertEquals(Season.Winter, Season.of(2))
    }
}
