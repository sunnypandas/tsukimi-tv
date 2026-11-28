package com.panpan.tsukimi.data.rule

import com.panpan.tsukimi.core.AppJson
import com.panpan.tsukimi.core.Episodes
import com.panpan.tsukimi.core.Http
import com.panpan.tsukimi.core.HttpException
import com.panpan.tsukimi.core.fetchText
import com.panpan.tsukimi.data.rule.JsonPathLite.asText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.seimicrawler.xpath.JXDocument
import org.seimicrawler.xpath.JXNode
import java.io.IOException
import java.net.URLEncoder

/**
 * 执行 Kazumi 规则：搜索条目、解析播放线路与剧集。
 * 支持 XPath 模式（HTML）与 API 模式（JSON + 受限 JSONPath）。
 */
class RuleEngine(private val http: OkHttpClient) {

    suspend fun search(rule: KazumiRule, keyword: String): List<SearchItem> = withContext(Dispatchers.IO) {
        val request = if (rule.usesApiSearch) {
            val cfg = rule.searchApiConfig ?: throw RuleException.Format(rule.name, "缺少 searchApiConfig")
            buildApiRequest(rule, cfg.request, mapOf("keyword" to keyword))
        } else {
            buildXpathSearchRequest(rule, keyword)
        }
        // 验证页用 GET 打开：POST 搜索的站点退回到首页
        val verifyUrl = if (request.method == "GET") request.url.toString() else rule.baseUrl
        val raw = try {
            execute(rule, request)
        } catch (e: RuleException.Captcha) {
            throw RuleException.Captcha(rule.name, verifyUrl)
        } catch (e: RuleException) {
            throw e
        } catch (e: IOException) {
            throw RuleException.Network(rule.name, e)
        }
        val items = try {
            if (rule.usesApiSearch) parseApiSearch(rule, raw) else parseXpathSearch(rule, raw)
        } catch (e: RuleException.Captcha) {
            throw RuleException.Captcha(rule.name, verifyUrl)
        } catch (e: RuleException) {
            throw e
        } catch (e: Exception) {
            throw RuleException.Format(rule.name, e.message ?: e.javaClass.simpleName)
        }
        if (items.isEmpty()) throw RuleException.NoResult(rule.name)
        if (rule.titleAliases.isEmpty()) items else items.map { item ->
            rule.titleAliases[item.name]?.let { item.copy(name = it) } ?: item
        }
    }

    suspend fun chapters(rule: KazumiRule, source: String): List<RuleRoad> = withContext(Dispatchers.IO) {
        val raw = try {
            if (rule.usesApiChapter) {
                val cfg = rule.chapterApiConfig ?: throw RuleException.Format(rule.name, "缺少 chapterApiConfig")
                execute(rule, buildApiRequest(rule, cfg.request, mapOf("source" to source)))
            } else {
                val url = normalizeUrl(rule.baseUrl, source)
                if (url.isEmpty()) throw RuleException.Format(rule.name, "章节 URL 无效: $source")
                execute(rule, baseRequest(rule, url).build())
            }
        } catch (e: RuleException) {
            throw e
        } catch (e: IOException) {
            throw RuleException.Network(rule.name, e)
        }
        val roads = try {
            if (rule.usesApiChapter) parseApiChapters(rule, raw, source) else parseXpathChapters(rule, raw, source)
        } catch (e: RuleException) {
            throw e
        } catch (e: Exception) {
            throw RuleException.Format(rule.name, e.message ?: e.javaClass.simpleName)
        }
        if (roads.isEmpty()) throw RuleException.NoResult(rule.name)
        roads
    }

    // ---------------------------------------------------------------- 请求

    private fun userAgent(rule: KazumiRule) = rule.userAgent.ifBlank { Http.BROWSER_UA }

    private fun baseRequest(rule: KazumiRule, url: String): Request.Builder {
        val b = Request.Builder().url(url).header("User-Agent", userAgent(rule))
            .header("Accept-Language", "zh-CN,zh;q=0.9")
        val referer = rule.referer.ifBlank { rule.baseUrl }
        if (referer.isNotBlank()) b.header("Referer", referer)
        return b
    }

    private suspend fun execute(rule: KazumiRule, request: Request): String = try {
        http.fetchText(request)
    } catch (e: HttpException) {
        if (rule.needsCaptcha && (e.code == 403 || e.code == 503)) throw RuleException.Captcha(rule.name)
        throw RuleException.Network(rule.name, e)
    }

    internal fun buildXpathSearchRequest(rule: KazumiRule, keyword: String): Request {
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        val queryUrl = rule.searchUrl.replace("@keyword", encoded)
        val url = queryUrl.toHttpUrlOrNull() ?: throw RuleException.Format(rule.name, "搜索 URL 无效: $queryUrl")
        if (!rule.usePost) return baseRequest(rule, url.toString()).build()
        val form = FormBody.Builder()
        for (i in 0 until url.querySize) form.add(url.queryParameterName(i), url.queryParameterValue(i) ?: "")
        val target = url.newBuilder().query(null).build()
        return baseRequest(rule, target.toString()).post(form.build()).build()
    }

    internal fun buildApiRequest(rule: KazumiRule, cfg: ApiRequestConfig, vars: Map<String, String>): Request {
        val method = cfg.method.uppercase()
        if (method != "GET" && method != "POST") throw RuleException.Format(rule.name, "仅支持 GET/POST")
        val urlText = render(rule, cfg.url.trim(), vars, encode = true)
        val url: HttpUrl = urlText.toHttpUrlOrNull() ?: throw RuleException.Format(rule.name, "API URL 无效: $urlText")
        val builder = url.newBuilder()
        for ((k, v) in cfg.query) builder.addQueryParameter(render(rule, k, vars), renderElement(rule, v, vars))
        val req = baseRequest(rule, builder.build().toString())
        req.header("Accept", "application/json, text/plain, */*")
        for ((k, v) in cfg.headers) req.header(render(rule, k, vars), renderElement(rule, v, vars))
        if (method == "POST") {
            val body = when (cfg.bodyType) {
                "json" -> renderJson(rule, cfg.body ?: JsonObject(emptyMap()), vars).toString()
                    .toRequestBody("application/json; charset=utf-8".toMediaType())
                "form" -> FormBody.Builder().apply {
                    (cfg.body as? JsonObject)?.forEach { (k, v) -> add(render(rule, k, vars), renderElement(rule, v, vars)) }
                }.build()
                else -> ByteArray(0).toRequestBody(null)
            }
            req.post(body)
        }
        return req.build()
    }

    private val varPattern = Regex("(?<![A-Za-z0-9_])@([A-Za-z_][A-Za-z0-9_]*)")

    internal fun render(rule: KazumiRule, template: String, vars: Map<String, String>, encode: Boolean = false): String =
        varPattern.replace(template) { m ->
            val name = m.groupValues[1]
            val value = vars[name] ?: throw RuleException.Format(rule.name, "缺少模板变量 @$name")
            if (encode) URLEncoder.encode(value, "UTF-8").replace("+", "%20") else value
        }

    private fun renderElement(rule: KazumiRule, v: JsonElement, vars: Map<String, String>): String = when (v) {
        is JsonPrimitive -> if (v.isString) render(rule, v.content, vars) else v.content
        else -> renderJson(rule, v, vars).toString()
    }

    private fun renderJson(rule: KazumiRule, v: JsonElement, vars: Map<String, String>): JsonElement = when (v) {
        is JsonPrimitive -> if (v.isString) JsonPrimitive(render(rule, v.content, vars)) else v
        is JsonArray -> JsonArray(v.map { renderJson(rule, it, vars) })
        is JsonObject -> JsonObject(v.mapValues { renderJson(rule, it.value, vars) })
    }

    // ---------------------------------------------------------------- XPath

    internal fun parseXpathSearch(rule: KazumiRule, html: String): List<SearchItem> {
        val doc = JXDocument.create(html)
        detectCaptcha(rule, html, doc)
        val nodes = doc.selN(rule.searchList)
        return nodes.mapNotNull { node ->
            runCatching {
                val name = node.selFirst(rule.searchName)?.text()?.trim().orEmpty()
                val src = node.selFirst(rule.searchResult)?.attr("href")?.trim().orEmpty()
                if (name.isEmpty() || src.isEmpty()) null else SearchItem(name, src)
            }.getOrNull()
        }
    }

    internal fun parseXpathChapters(rule: KazumiRule, html: String, source: String = ""): List<RuleRoad> {
        val document = Jsoup.parse(html)
        val doc = JXDocument.create(document)
        val links = rule.chapterLinkConfig
        val detailId = links?.let {
            Regex(it.detailIdPattern).find(source)?.groupValues?.getOrNull(1)?.takeIf(String::isNotBlank)
                ?: throw RuleException.Format(rule.name, "详情地址没有匹配到作品 ID")
        }
        val roads = mutableListOf<RuleRoad>()
        // 个别规则用 "//" 表示“整页就是一条线路”
        val roadNodes = if (rule.chapterRoads.trim() in setOf("//", "/", ".", "")) listOf(JXNode.create(document))
        else doc.selN(rule.chapterRoads)
        for (roadNode in roadNodes) {
            val episodes = roadNode.sel(rule.chapterResult).mapIndexedNotNull { i, ep ->
                val id = ep.attr(links?.episodeIdAttribute ?: "href")?.trim().orEmpty()
                if (id.isEmpty()) return@mapIndexedNotNull null
                val href = if (links == null) id else render(
                    rule, links.urlTemplate, mapOf("detailId" to detailId.orEmpty(), "episodeId" to id), encode = true,
                )
                val url = normalizeUrl(rule.baseUrl, href)
                if (url.isEmpty()) return@mapIndexedNotNull null
                val name = ep.text().replace(Regex("\\s+"), "").ifEmpty { "第${i + 1}集" }
                RuleEpisode(name, url)
            }
            if (episodes.isEmpty()) continue
            if (links?.unnumberedAsRoads == true && episodes.none { Episodes.parseNumber(it.name) != null }) {
                roads += episodes.map { RuleRoad(it.name, listOf(it)) }
            } else {
                val ordered = if (links?.sortByEpisodeNumber == true) {
                    episodes.sortedBy { Episodes.parseNumber(it.name) ?: Double.POSITIVE_INFINITY }
                } else episodes
                roads += RuleRoad("线路${roads.size + 1}", ordered)
            }
        }
        return roads
    }

    private fun detectCaptcha(rule: KazumiRule, html: String, doc: JXDocument) {
        val cfg = rule.antiCrawlerConfig ?: return
        if (!cfg.enabled) return
        val value = cfg.captchaDetectValue.trim()
        val hit = when {
            value.isNotEmpty() && cfg.detectKind == AntiCrawlerConfig.DETECT_TEXT -> html.contains(value)
            value.isNotEmpty() && cfg.detectKind == AntiCrawlerConfig.DETECT_REGEX ->
                runCatching { Regex(value, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).containsMatchIn(html) }.getOrDefault(false)
            value.isNotEmpty() -> runCatching { doc.selN(value).isNotEmpty() }.getOrDefault(false)
            else -> listOf(cfg.captchaImage, cfg.captchaButton).filter { it.isNotBlank() }
                .any { runCatching { doc.selN(it).isNotEmpty() }.getOrDefault(false) }
        }
        if (hit) throw RuleException.Captcha(rule.name)
    }

    // ---------------------------------------------------------------- API

    private fun parseJson(rule: KazumiRule, raw: String): JsonElement = try {
        AppJson.parseToJsonElement(raw)
    } catch (e: SerializationException) {
        throw RuleException.Format(rule.name, "API 响应不是有效 JSON")
    }

    internal fun parseApiSearch(rule: KazumiRule, raw: String): List<SearchItem> {
        val cfg = rule.searchApiConfig ?: return emptyList()
        val doc = parseJson(rule, raw)
        return JsonPathLite.read(doc, cfg.listPath).mapNotNull { node ->
            val name = JsonPathLite.readString(node, cfg.namePath)
            val source = JsonPathLite.readString(node, cfg.sourcePath)
            if (name.isEmpty() || source.isEmpty()) return@mapNotNull null
            val src = if (cfg.sourceTemplate.isBlank()) source
            else cfg.sourceTemplate.trim().replace("@source", URLEncoder.encode(source, "UTF-8").replace("+", "%20"))
            SearchItem(name, src)
        }
    }

    internal fun parseApiChapters(rule: KazumiRule, raw: String, source: String): List<RuleRoad> {
        val cfg = rule.chapterApiConfig ?: return emptyList()
        val doc = parseJson(rule, raw)
        val rootVars = mutableMapOf("source" to source)
        for ((k, path) in cfg.variables) {
            val v = JsonPathLite.readFirst(doc, path) ?: throw RuleException.Format(rule.name, "变量 $k 未匹配: $path")
            rootVars[k] = v.asText()
        }
        return if (cfg.format == "delimited") parseDelimited(rule, cfg, doc, rootVars) else parseNested(rule, cfg, doc, rootVars)
    }

    private fun parseNested(rule: KazumiRule, cfg: ApiChapterConfig, doc: JsonElement, vars: Map<String, String>): List<RuleRoad> {
        val hasRoads = cfg.roadsPath.isNotBlank()
        val roadNodes = if (hasRoads) JsonPathLite.read(doc, cfg.roadsPath) else listOf(doc)
        val roads = mutableListOf<RuleRoad>()
        roadNodes.forEachIndexed { roadIndex, roadNode ->
            val roadName = if (hasRoads && cfg.roadNamePath.isNotBlank()) JsonPathLite.readString(roadNode, cfg.roadNamePath) else ""
            val episodes = JsonPathLite.read(roadNode, cfg.episodesPath).mapIndexedNotNull { epIndex, epNode ->
                val name = JsonPathLite.readString(epNode, cfg.episodeNamePath)
                val rawUrl = if (cfg.episodeUrlPath.isBlank()) "" else JsonPathLite.readString(epNode, cfg.episodeUrlPath)
                val url = episodeUrl(rule, cfg, vars, rawUrl, roadIndex, epIndex)
                if (url.isEmpty()) null else RuleEpisode(name.ifEmpty { "第${epIndex + 1}集" }, url)
            }
            if (episodes.isNotEmpty()) roads += RuleRoad(roadName.ifEmpty { "线路${roads.size + 1}" }, episodes)
        }
        return roads
    }

    private fun parseDelimited(rule: KazumiRule, cfg: ApiChapterConfig, doc: JsonElement, vars: Map<String, String>): List<RuleRoad> {
        val names = JsonPathLite.readString(doc, cfg.roadNamesPath).split(cfg.roadSeparator)
        val groupsText = JsonPathLite.readString(doc, cfg.roadEpisodesPath)
        if (groupsText.isEmpty()) return emptyList()
        val roads = mutableListOf<RuleRoad>()
        groupsText.split(cfg.roadSeparator).forEachIndexed { roadIndex, group ->
            val episodes = group.split(cfg.episodeSeparator).mapIndexedNotNull { epIndex, entryRaw ->
                val entry = entryRaw.trim()
                val sep = entry.indexOf(cfg.fieldSeparator)
                if (entry.isEmpty() || sep < 0) return@mapIndexedNotNull null
                val name = entry.substring(0, sep).trim()
                val rawUrl = entry.substring(sep + cfg.fieldSeparator.length).trim()
                val url = episodeUrl(rule, cfg, vars, rawUrl, roadIndex, epIndex)
                if (url.isEmpty()) null else RuleEpisode(name.ifEmpty { "第${epIndex + 1}集" }, url)
            }
            if (episodes.isNotEmpty()) {
                val name = names.getOrNull(roadIndex)?.trim().orEmpty()
                roads += RuleRoad(name.ifEmpty { "线路${roads.size + 1}" }, episodes)
            }
        }
        return roads
    }

    private fun episodeUrl(
        rule: KazumiRule, cfg: ApiChapterConfig, rootVars: Map<String, String>,
        rawUrl: String, roadIndex: Int, epIndex: Int,
    ): String {
        val page = cfg.episodePage ?: return normalizeUrl(rule.baseUrl, rawUrl)
        val vars = rootVars + mapOf(
            "episodeUrl" to rawUrl,
            "roadIndex" to roadIndex.toString(),
            "roadNumber" to (roadIndex + 1).toString(),
            "episodeIndex" to epIndex.toString(),
            "episodeNumber" to (epIndex + 1).toString(),
        )
        val base = render(rule, page.url, vars, encode = true).toHttpUrlOrNull()
            ?: throw RuleException.Format(rule.name, "播放页模板无效")
        val b = base.newBuilder()
        for ((k, v) in page.query) b.setQueryParameter(render(rule, k, vars), renderElement(rule, v, vars))
        return normalizeUrl(rule.baseUrl, b.build().toString())
    }

    companion object {
        /** 与 Kazumi normalizeEpisodeUrl 对齐：补全相对路径、同站统一协议、去掉多余尾斜杠。 */
        fun normalizeUrl(baseUrl: String, raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val base = baseUrl.trim().toHttpUrlOrNull()
            val resolved = when {
                trimmed.startsWith("//") -> ("${base?.scheme ?: "https"}:$trimmed").toHttpUrlOrNull()
                trimmed.toHttpUrlOrNull() != null -> trimmed.toHttpUrlOrNull()
                base != null -> base.resolve(trimmed)
                else -> null
            } ?: return ""
            var b = resolved.newBuilder()
            val samePort = base != null && (resolved.port == base.port ||
                (resolved.port == HttpUrl.defaultPort(resolved.scheme) && base.port == HttpUrl.defaultPort(base.scheme)))
            if (base != null && samePort && resolved.host == base.host && resolved.scheme != base.scheme) {
                b = b.scheme(base.scheme).port(base.port)
            }
            val path = resolved.encodedPath
            if (path.length > 1 && path.endsWith("/")) b.encodedPath(path.trimEnd('/').ifEmpty { "/" })
            if (resolved.encodedQuery == "") b.query(null)
            return b.build().toString()
        }

        private fun JXNode.selFirst(xpath: String): JXNode? = sel(xpath).firstOrNull()

        private fun JXNode.text(): String = if (isElement) asElement().text() else asString().orEmpty()

        private fun JXNode.attr(name: String): String? = if (isElement) asElement().attr(name) else null
    }
}
