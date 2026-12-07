package com.pictag.app.data

import java.util.Locale

/**
 * Search helper for the 10k+ tag catalog supporting Chinese substrings,
 * English Danbooru names (space/underscore insensitive), full Pinyin, and
 * Pinyin initial abbreviations (e.g. "bs" -> "白丝").
 *
 * Uses Android ICU Transliterator on API 29+ when available and falls back
 * cleanly when executed in plain JVM unit tests.
 */
object PinyinSearch {
    private val transliterator: Any? by lazy {
        runCatching {
            val clazz = Class.forName("android.icu.text.Transliterator")
            val getInstance = clazz.getMethod("getInstance", String::class.java)
            getInstance.invoke(null, "Han-Latin; Latin-ASCII")
        }.getOrNull()
    }

    private val transliterateMethod by lazy {
        runCatching {
            val clazz = Class.forName("android.icu.text.Transliterator")
            clazz.getMethod("transliterate", String::class.java)
        }.getOrNull()
    }

    data class IndexedTag(
        val rule: TagRule,
        val zhLower: String,
        val enSpacedLower: String,
        val enRawLower: String,
        val pinyinFull: String,
        val pinyinInitials: String,
    )

    fun index(defs: List<TagRule>): List<IndexedTag> = defs.map { rule ->
        val (full, initials) = toPinyinKeys(rule.zh)
        IndexedTag(
            rule = rule,
            zhLower = rule.zh.lowercase(Locale.ROOT),
            enSpacedLower = rule.en.replace('_', ' ').lowercase(Locale.ROOT),
            enRawLower = rule.en.lowercase(Locale.ROOT),
            pinyinFull = full,
            pinyinInitials = initials,
        )
    }

    fun toPinyinKeys(text: String): Pair<String, String> {
        val raw = transliterate(text)
        if (raw.isBlank()) return "" to ""
        val tokens = raw.lowercase(Locale.ROOT)
            .split(NON_ALNUM_REGEX)
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return "" to ""
        val full = tokens.joinToString("")
        val initials = buildString(tokens.size) {
            tokens.forEach { append(it[0]) }
        }
        return full to initials
    }

    fun matches(entry: IndexedTag, query: String): Boolean {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return true
        if (entry.zhLower.contains(q)) return true
        if (entry.enSpacedLower.contains(q) || entry.enRawLower.contains(q)) return true
        val compactQ = q.replace(" ", "").replace("_", "")
        if (compactQ.isNotEmpty()) {
            if (entry.pinyinFull.contains(compactQ)) return true
            if (entry.pinyinInitials.contains(compactQ)) return true
        }
        return false
    }

    /** Ranks exact/prefix Chinese/English/Pinyin matches ahead of infix matches. */
    fun scoreMatch(entry: IndexedTag, query: String): Int {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return 0
        return when {
            entry.zhLower == q || entry.enSpacedLower == q || entry.enRawLower == q -> 100
            entry.zhLower.startsWith(q) -> 90
            entry.pinyinInitials == q -> 85
            entry.pinyinInitials.startsWith(q) -> 80
            entry.pinyinFull.startsWith(q) -> 75
            entry.enSpacedLower.startsWith(q) -> 70
            entry.zhLower.contains(q) -> 60
            entry.pinyinFull.contains(q) -> 50
            entry.pinyinInitials.contains(q) -> 45
            else -> 30
        }
    }

    private fun transliterate(text: String): String {
        val instance = transliterator ?: return asciiOnlyFallback(text)
        val method = transliterateMethod ?: return asciiOnlyFallback(text)
        return runCatching {
            method.invoke(instance, text) as? String ?: asciiOnlyFallback(text)
        }.getOrElse { asciiOnlyFallback(text) }
    }

    private fun asciiOnlyFallback(text: String): String =
        text.filter { it.code < 128 }

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
}
