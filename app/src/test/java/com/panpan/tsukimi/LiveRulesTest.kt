package com.panpan.tsukimi

import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.Titles
import com.panpan.tsukimi.core.fetchText
import com.panpan.tsukimi.data.bangumi.BangumiApi
import com.panpan.tsukimi.data.rule.KazumiRule
import com.panpan.tsukimi.data.rule.RuleEngine
import com.panpan.tsukimi.data.rule.RuleIndexEntry
import com.panpan.tsukimi.source.SourceSession
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * 联网冒烟测试：用真实的 KazumiRules 与 Bangumi 数据跑一遍“搜索 → 匹配 → 剧集列表”。
 * 默认跳过；运行：LIVE_TEST=1 ./gradlew :app:testDebugUnitTest --tests '*LiveRulesTest*'
 */
class LiveRulesTest {
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
    private val engine = RuleEngine(http)
    private val base = "https://raw.githubusercontent.com/Predidit/KazumiRules/main/"

    private suspend fun get(url: String) = http.fetchText(Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).build())

    @Test
    fun searchAllRules() = runBlocking {
        assumeTrue(System.getenv("LIVE_TEST") == "1")
        val index = AppJson.decodeFromString(ListSerializer(RuleIndexEntry.serializer()), get(base + "index.json"))
        val rules = index.map { e -> async { runCatching { AppJson.decodeFromString(KazumiRule.serializer(), get(base + e.name + ".json")) }.getOrNull() } }
            .awaitAll().filterNotNull()
        println("规则数：${rules.size}")

        val bgm = BangumiApi(http) { null }
        val calendar = bgm.calendar()
        val hot = calendar.flatMap { it.items }.sortedByDescending { it.doingCount }.take(2)
        val subjects = (hot.map { it.id } + 400602 /* 葬送的芙莉莲 */).distinct().map { bgm.subject(it) }

        for (s in subjects) {
            println("\n=== ${s.displayName}  names=${s.searchNames.take(3)}")
            val results = rules.map { rule ->
                async {
                    val t0 = System.currentTimeMillis()
                    val line = try {
                        withTimeout(15_000) {
                            val items = runCatching { engine.search(rule, s.searchNames.first()) }.getOrNull()
                                ?: s.searchNames.drop(2).firstOrNull { n -> n.any { it.code in 0x4E00..0x9FFF } }?.let { engine.search(rule, it) }
                                ?: engine.search(rule, s.searchNames.first())
                            val best = items.maxByOrNull { Titles.matchScore(s.searchNames, it.name) }!!
                            val score = Titles.matchScore(s.searchNames, best.name)
                            if (score < SourceSession.MIN_MATCH) "未匹配（${items.size} 条，最佳「${best.name}」${"%.2f".format(score)}）"
                            else {
                                val roads = engine.chapters(rule, best.src)
                                "✓「${best.name}」${"%.2f".format(score)} · ${roads.size} 线路 · ${roads.firstOrNull()?.episodes?.size ?: 0} 集 · 例 ${roads.firstOrNull()?.episodes?.firstOrNull()?.url}"
                            }
                        }
                    } catch (e: Throwable) {
                        "✗ ${e.javaClass.simpleName}: ${e.message?.take(80)}"
                    }
                    "%-14s %5dms  %s".format(rule.name + (if (rule.usesApiSearch) "[API]" else ""), System.currentTimeMillis() - t0, line)
                }
            }.awaitAll()
            results.forEach(::println)
        }
    }
}
