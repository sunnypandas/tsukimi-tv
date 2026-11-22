package com.panpan.tsukimi.core

import kotlin.math.max

/**
 * 标题归一化与相似度：用于把 Bangumi 条目名与各片源站的搜索结果对上号。
 */
object Titles {
    private val cnDigits = mapOf(
        '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4, '五' to 5,
        '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10,
    )

    private val seasonPatterns = listOf(
        Regex("第\\s*([0-9一二两三四五六七八九十]+)\\s*[季期部]"),
        Regex("(?i)season\\s*([0-9]+)"),
        Regex("(?i)\\bs([0-9]{1,2})\\b"),
        Regex("(?i)([0-9]+)(?:st|nd|rd|th)\\s*season"),
    )
    private val romanSeason = Regex("\\s(II|III|IV|V|VI)$")

    /** 把中文数字（≤99）转成整数。 */
    fun cnNumber(s: String): Int? {
        s.toIntOrNull()?.let { return it }
        if (s.isEmpty() || s.any { it !in cnDigits }) return null
        if (s.length == 1) return cnDigits[s[0]]
        val tenIdx = s.indexOf('十')
        if (tenIdx < 0) return null
        val tens = if (tenIdx == 0) 1 else cnDigits[s[0]] ?: return null
        val ones = if (tenIdx == s.lastIndex) 0 else cnDigits[s[tenIdx + 1]] ?: return null
        return tens * 10 + ones
    }

    /** 识别标题里的季数，没有写季数时返回 null。 */
    fun seasonOf(title: String): Int? {
        for (p in seasonPatterns) {
            val m = p.find(title) ?: continue
            return cnNumber(m.groupValues[1])
        }
        romanSeason.find(title.trim())?.let {
            return when (it.groupValues[1]) {
                "II" -> 2; "III" -> 3; "IV" -> 4; "V" -> 5; "VI" -> 6; else -> null
            }
        }
        return null
    }

    /** 去掉季数后缀，用作更宽松的搜索词。 */
    fun stripSeason(title: String): String {
        var t = title
        for (p in seasonPatterns) t = p.replace(t, " ")
        t = romanSeason.replace(t, " ")
        return t.trim().trimEnd(' ', ':', '：', '-', '·')
    }

    /** 全角转半角、小写、去掉空白与标点。 */
    fun normalize(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            var c = ch
            if (c.code in 0xFF01..0xFF5E) c = (c.code - 0xFEE0).toChar()
            if (c == '　') c = ' '
            c = c.lowercaseChar()
            if (c.isLetterOrDigit()) sb.append(c)
        }
        return sb.toString()
    }

    private fun bigrams(s: String): List<String> =
        if (s.length < 2) listOf(s) else (0 until s.length - 1).map { s.substring(it, it + 2) }

    /**
     * 0..1 的相似度（有方向）：[query] 是条目名，[candidate] 是片源站的标题。
     * 候选比条目名多出字（常见于外传、剧场版）时比候选省略副标题时扣分更多。
     */
    fun similarity(query: String, candidate: String): Double {
        val x = normalize(query)
        val y = normalize(candidate)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        val containment = when {
            y.contains(x) -> 0.5 + 0.4 * (x.length.toDouble() / y.length)
            x.contains(y) && y.length >= 2 -> 0.7 + 0.25 * (y.length.toDouble() / x.length)
            else -> 0.0
        }
        val bx = bigrams(x)
        val byAll = bigrams(y)
        val by = byAll.toMutableList()
        var hits = 0
        for (g in bx) {
            val i = by.indexOf(g)
            if (i >= 0) {
                hits++
                by.removeAt(i)
            }
        }
        val dice = 2.0 * hits / (bx.size + byAll.size)
        return max(containment, dice)
    }

    private val spinOff = Regex("剧场版|劇場版|电影|電影|特别篇|特別篇|番外|总集篇|總集篇|真人|小剧场|ova|oad|movie")

    /**
     * 候选标题与条目多个名字（中文名、原名、别名）的最佳匹配分，并对季数不一致做惩罚。
     */
    private val bracketNote = Regex("[\\[【(（][^\\]】)）]{0,12}[\\]】)）]")

    /** 去掉“[800+]”“【完结】”“（TV版）”之类的标注。 */
    fun stripNotes(title: String): String = bracketNote.replace(title, " ").trim().ifEmpty { title }

    fun matchScore(names: List<String>, rawCandidate: String): Double {
        if (names.isEmpty()) return 0.0
        val candidate = stripNotes(rawCandidate)
        val wantSeason = names.firstNotNullOfOrNull { seasonOf(it) }
        val gotSeason = seasonOf(candidate)
        var best = 0.0
        for (n in names) {
            best = max(best, similarity(n, candidate))
            best = max(best, similarity(stripSeason(n), stripSeason(candidate)) * 0.92)
        }
        val spinOffPenalty = spinOff.find(normalize(candidate))?.let { m ->
            if (names.any { normalize(it).contains(m.value) }) 1.0 else 0.7
        } ?: 1.0
        val penalty = spinOffPenalty * when {
            wantSeason != null && gotSeason != null && wantSeason != gotSeason -> 0.35
            wantSeason != null && wantSeason >= 2 && gotSeason == null -> 0.75
            wantSeason == null && gotSeason != null && gotSeason >= 2 -> 0.6
            else -> 1.0
        }
        return best * penalty
    }
}

object Episodes {
    private val patterns = listOf(
        Regex("第\\s*([0-9]+(?:\\.[0-9])?)\\s*[集话話回]"),
        Regex("(?i)\\bep?\\.?\\s*([0-9]{1,4})\\b"),
        Regex("^\\s*([0-9]{1,4})\\s*$"),
        Regex("^\\s*([0-9]{1,4})(?![0-9]*\\s*[pPkK])"),
        Regex("(?<![0-9])([0-9]{1,4})(?![0-9]*\\s*[pPkK帧])"),
    )

    /** 从“第01集”“EP03”“12”“13 完结”之类的名字中解析集数。 */
    fun parseNumber(name: String): Double? {
        for (p in patterns) {
            val m = p.find(name) ?: continue
            return m.groupValues[1].toDoubleOrNull()
        }
        return null
    }
}
