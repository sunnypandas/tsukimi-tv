package com.panpan.tsukimi

import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.data.rule.ChapterLinkConfig
import com.panpan.tsukimi.data.rule.JsonPathLite
import com.panpan.tsukimi.data.rule.KazumiRule
import com.panpan.tsukimi.data.rule.RuleEngine
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleEngineTest {
    private val engine = RuleEngine(OkHttpClient())

    // 与 KazumiRules 中 AGE 规则同构的页面结构
    private val ageRule = AppJson.decodeFromString(
        KazumiRule.serializer(),
        """
        {"api":"5","type":"anime","name":"AGE","version":"1.6","muliSources":true,"adBlocker":true,
         "useWebview":true,"useNativePlayer":true,"userAgent":"","baseURL":"https://www.agedm.io/",
         "searchURL":"https://www.agedm.io/search?query=@keyword",
         "searchList":"//div[2]/div/section/div/div/div/div",
         "searchName":"//div/div[2]/h5/a","searchResult":"//div/div[2]/h5/a",
         "chapterRoads":"//div[2]/div/section/div/div[2]/div[2]/div[2]/div",
         "chapterResult":"//ul/li/a"}
        """.trimIndent(),
    )

    private val searchHtml = """
        <html><body>
          <div id="top">nav</div>
          <div><div><section><div><div><div>
            <div class="card"><div><div>img</div><div><h5><a href="/detail/2024001">葬送的芙莉莲</a></h5></div></div></div>
            <div class="card"><div><div>img</div><div><h5><a href="https://www.agedm.io/detail/2026010/">葬送的芙莉莲 第二季</a></h5></div></div></div>
          </div></div></div></section></div></div>
        </body></html>
    """.trimIndent()

    @Test
    fun xpathSearchUsesRelativeSelectors() {
        val items = engine.parseXpathSearch(ageRule, searchHtml)
        assertEquals(2, items.size)
        assertEquals("葬送的芙莉莲", items[0].name)
        assertEquals("/detail/2024001", items[0].src)
        assertEquals("葬送的芙莉莲 第二季", items[1].name)
    }

    @Test
    fun xpathChaptersParseRoads() {
        val html = """
            <html><body><div>x</div><div><div><section><div>
              <div>info</div>
              <div><div>a</div><div><div>tabs</div><div>
                <div><ul><li><a href="/play/1/1/1">第01集</a></li><li><a href="/play/1/1/2"> 第02集 </a></li></ul></div>
                <div><ul><li><a href="/play/1/2/1">01</a></li></ul></div>
              </div></div></div>
            </div></section></div></div></body></html>
        """.trimIndent()
        val roads = engine.parseXpathChapters(ageRule, html)
        assertEquals(2, roads.size)
        assertEquals(2, roads[0].episodes.size)
        assertEquals("第02集", roads[0].episodes[1].name)
        assertEquals("https://www.agedm.io/play/1/1/2", roads[0].episodes[1].url)
    }

    @Test
    fun buttonChaptersKeepFilmVersionsAndSortNumberedEpisodes() {
        val rule = ageRule.copy(
            chapterRoads = "//ul[@id='eps-ul']",
            chapterResult = "//li[@ep_slug]",
            chapterLinkConfig = ChapterLinkConfig(
                detailIdPattern = "/([0-9]+)\\.html(?:[?#]|$)",
                episodeIdAttribute = "ep_slug",
                urlTemplate = "/_gp/@detailId/@episodeId",
                sortByEpisodeNumber = true,
                unnumberedAsRoads = true,
            ),
        )
        val movie = """
            <ul id="eps-ul">
              <li ep_slug="tc"><a href="javascript:;">TC中字</a></li>
              <li ep_slug="preview"><a href="javascript:;">抢先版</a></li>
            </ul>
        """.trimIndent()
        val movieRoads = engine.parseXpathChapters(rule, movie, "/dongman/42.html")
        assertEquals(listOf("TC中字", "抢先版"), movieRoads.map { it.name })
        assertEquals("https://www.agedm.io/_gp/42/tc", movieRoads.first().episodes.single().url)

        val series = """
            <ul id="eps-ul">
              <li ep_slug="ep03"><a href="javascript:;">第03集</a></li>
              <li ep_slug="ep01"><a href="javascript:;">第01集</a></li>
            </ul>
        """.trimIndent()
        val episodes = engine.parseXpathChapters(rule, series, "/dongman/43.html?ref=search").single().episodes
        assertEquals(listOf("第01集", "第03集"), episodes.map { it.name })
        assertEquals("https://www.agedm.io/_gp/43/ep03", episodes.last().url)
    }

    @Test
    fun apiDelimitedChapters() {
        val rule = AppJson.decodeFromString(
            KazumiRule.serializer(),
            """
            {"api":"9","name":"G","baseURL":"https://ani.example.com","searchMode":"api","chapterMode":"api",
             "searchApiConfig":{"request":{"method":"GET","url":"https://m.example.com/api.php/Vod/get_list","query":{"vod_name":"@keyword"}},
               "listPath":"${'$'}.info.rows[*]","namePath":"${'$'}.vod_name","sourcePath":"${'$'}.vod_id"},
             "chapterApiConfig":{"request":{"method":"GET","url":"https://m.example.com/api.php/Vod/get_detail","query":{"vod_id":"@source"}},
               "format":"delimited","roadNamesPath":"${'$'}.info.vod_play_from","roadEpisodesPath":"${'$'}.info.vod_play_url",
               "roadSeparator":"${'$'}${'$'}${'$'}","episodeSeparator":"#","fieldSeparator":"${'$'}",
               "episodePage":{"url":"https://pl.example.com/atom.php","query":{"key":"0","url":"@episodeUrl"}}}}
            """.trimIndent(),
        )
        val search = engine.parseApiSearch(rule, """{"info":{"rows":[{"vod_name":"孤独摇滚","vod_id":42}]}}""")
        assertEquals("42", search.single().src)

        val detail = """{"info":{"vod_play_from":"A${'$'}${'$'}${'$'}B","vod_play_url":"第1集${'$'}u1#第2集${'$'}u2${'$'}${'$'}${'$'}第1集${'$'}v1"}}"""
        val roads = engine.parseApiChapters(rule, detail, "42")
        assertEquals(listOf("A", "B"), roads.map { it.name })
        assertEquals(2, roads[0].episodes.size)
        assertTrue(roads[0].episodes[1].url.startsWith("https://pl.example.com/atom.php?"))
        assertTrue(roads[0].episodes[1].url.contains("url=u2"))

        val req = engine.buildApiRequest(rule, rule.searchApiConfig!!.request, mapOf("keyword" to "孤独 摇滚"))
        assertEquals("孤独 摇滚", req.url.queryParameter("vod_name"))
    }

    @Test
    fun jsonPathLite() {
        val doc = AppJson.parseToJsonElement("""{"data":{"roads":[{"name":"r1","eps":[{"n":"1"},{"n":"2"}]}],"x y":3}}""")
        assertEquals(2, JsonPathLite.read(doc, "${'$'}.data.roads[*].eps[*]").size)
        assertEquals(JsonPrimitive("r1"), JsonPathLite.readFirst(doc, "${'$'}.data.roads[0].name"))
        assertEquals("3", JsonPathLite.readString(doc, "${'$'}.data['x y']"))
    }

    @Test
    fun normalizeUrl() {
        assertEquals("https://a.com/play/1/", RuleEngine.normalizeUrl("https://a.com/", "/play/1/"))
        assertEquals("https://a.com/post/1/?p=2", RuleEngine.normalizeUrl("https://a.com/", "/post/1/?p=2"))
        assertEquals("https://a.com/play/1", RuleEngine.normalizeUrl("https://a.com", "http://a.com/play/1"))
        assertEquals("https://cdn.b.com/x", RuleEngine.normalizeUrl("https://a.com", "//cdn.b.com/x"))
        assertEquals("http://b.com/x", RuleEngine.normalizeUrl("https://a.com", "http://b.com/x"))
    }

    @Test
    fun xpathSearchRequestEncodesKeyword() {
        val req = engine.buildXpathSearchRequest(ageRule, "孤独摇滚 第二季")
        assertEquals("孤独摇滚 第二季", req.url.queryParameter("query"))
    }

    // KazumiRules 里 mutefun 的反爬配置（图片验证码，数字写法的 detectType）
    private val mutefunRule = AppJson.decodeFromString(
        KazumiRule.serializer(),
        """
        {"api":"9","name":"mutefun","version":"1.6","baseURL":"https://www.mutedm.com",
         "searchURL":"https://www.mutedm.com/search?q=@keyword",
         "searchList":"//section[contains(@class,'search-results-section')]//a[contains(@class,'video-card')]",
         "searchName":"//span[contains(@class,'video-card-title')]","searchResult":".",
         "antiCrawlerConfig":{"enabled":true,"captchaType":1,
           "captchaImage":"//form[contains(@action,'/captcha/verify')]//img",
           "captchaInput":"//input[@id='gate-answer']",
           "captchaButton":"//form[contains(@action,'/captcha/verify')]//button[@type='submit']",
           "captchaDetectType":1,"captchaDetectValue":"//form[contains(@action,'/captcha/verify')]","captchaScript":""}}
        """.trimIndent(),
    )

    @Test
    fun antiCrawlerConfigParses() {
        val cfg = mutefunRule.antiCrawlerConfig!!
        assertTrue(mutefunRule.needsCaptcha)
        assertTrue(cfg.needsUser)
        assertEquals(com.panpan.tsukimi.data.rule.AntiCrawlerConfig.DETECT_XPATH, cfg.detectKind)
        assertEquals("//input[@id='gate-answer']", cfg.captchaInput)
    }

    @Test
    fun captchaPageIsDetected() {
        val html = """
            <html><body><form action="/captcha/verify" method="post">
              <img src="/captcha/image?t=1"><input id="gate-answer" name="answer"><button type="submit">验证</button>
            </form></body></html>
        """.trimIndent()
        val e = runCatching { engine.parseXpathSearch(mutefunRule, html) }.exceptionOrNull()
        assertTrue("应识别为验证页：$e", e is com.panpan.tsukimi.data.rule.RuleException.Captcha)
        // 正常结果页不误判
        val ok = """
            <html><body><section class="search-results-section">
              <a class="video-card" href="/v/1"><span class="video-card-title">葬送的芙莉莲</span></a>
            </section></body></html>
        """.trimIndent()
        assertEquals(1, engine.parseXpathSearch(mutefunRule, ok).size)
    }
}
