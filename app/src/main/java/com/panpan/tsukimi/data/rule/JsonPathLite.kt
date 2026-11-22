package com.panpan.tsukimi.data.rule

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Kazumi 规则使用的受限 JSONPath：仅支持 `$`、`.key`、`[n]`、`[*]`、`['key']` / `["key"]`。
 */
object JsonPathLite {
    private sealed interface Seg {
        data class Key(val name: String) : Seg
        data class Index(val i: Int) : Seg
        data object Wildcard : Seg
    }

    private val cache = HashMap<String, List<Seg>>()

    class PathException(message: String) : IllegalArgumentException(message)

    private fun parse(expr: String): List<Seg> = synchronized(cache) {
        cache.getOrPut(expr) { doParse(expr) }
    }

    private fun doParse(expr: String): List<Seg> {
        if (!expr.startsWith("$")) throw PathException("JSONPath 必须以 \$ 开头: $expr")
        val segs = mutableListOf<Seg>()
        var i = 1
        while (i < expr.length) {
            when (expr[i]) {
                '.' -> {
                    i++
                    val start = i
                    while (i < expr.length && (expr[i].isLetterOrDigit() || expr[i] in "_$-")) i++
                    if (i == start) {
                        if (i < expr.length && expr[i] == '*') {
                            segs += Seg.Wildcard; i++; continue
                        }
                        throw PathException("不支持的 JSONPath: $expr")
                    }
                    segs += Seg.Key(expr.substring(start, i))
                }
                '[' -> {
                    val end = findBracketEnd(expr, i)
                    val content = expr.substring(i + 1, end).trim()
                    segs += when {
                        content == "*" -> Seg.Wildcard
                        content.all { it.isDigit() } && content.isNotEmpty() -> Seg.Index(content.toInt())
                        content.length >= 2 && (content.first() == '\'' || content.first() == '"') && content.last() == content.first() ->
                            Seg.Key(content.substring(1, content.length - 1).replace("\\'", "'").replace("\\\"", "\""))
                        else -> throw PathException("不支持的 JSONPath 片段: [$content]")
                    }
                    i = end + 1
                }
                else -> throw PathException("不支持的 JSONPath: $expr")
            }
        }
        return segs
    }

    private fun findBracketEnd(expr: String, start: Int): Int {
        var quote: Char? = null
        var escaped = false
        for (i in start + 1 until expr.length) {
            val c = expr[i]
            if (escaped) { escaped = false; continue }
            if (c == '\\') { escaped = true; continue }
            if (quote != null) { if (c == quote) quote = null; continue }
            if (c == '\'' || c == '"') { quote = c; continue }
            if (c == ']') return i
        }
        throw PathException("JSONPath 缺少 ]: $expr")
    }

    fun read(doc: JsonElement, expr: String): List<JsonElement> {
        var current = listOf(doc)
        for (seg in parse(expr)) {
            val next = ArrayList<JsonElement>()
            for (node in current) {
                when (seg) {
                    is Seg.Key -> (node as? JsonObject)?.get(seg.name)?.let { next.add(it) }
                    is Seg.Index -> (node as? JsonArray)?.getOrNull(seg.i)?.let { next.add(it) }
                    Seg.Wildcard -> when (node) {
                        is JsonArray -> next.addAll(node)
                        is JsonObject -> next.addAll(node.values)
                        else -> {}
                    }
                }
            }
            current = next
        }
        return current
    }

    fun readFirst(doc: JsonElement, expr: String): JsonElement? = read(doc, expr).firstOrNull()

    /** 与 Kazumi 一致：字符串取原文并去空白，其余类型取 JSON 文本。 */
    fun readString(doc: JsonElement, expr: String): String = readFirst(doc, expr).asText()

    fun JsonElement?.asText(): String = when (this) {
        null, JsonNull -> ""
        is JsonPrimitive -> (contentOrNull ?: "").trim()
        else -> toString()
    }
}
