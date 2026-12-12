package com.pictag.app.data

/**
 * 日漫 OCR 噪声清洗（**纯函数，绝不猜词**）。
 *
 * 只做「删除明显不属于台词的字符」，不做任何字形/词汇替换：
 * 猜词修正一旦出错，用户看到的是「模型在编内容」，比留着噪声更难发现。
 *
 * 规则（全部可单测）：
 * 1. 假名串里**孤立的单个 ASCII 字母/符号**（前后各有 ≥2 个假名）→ 删除。
 *    这类字符是 ML Kit 把网点/描边/气泡边缘读成 `g` `u` `@` `%` 的产物。
 * 2. 连续 3 个以上相同字符 → 压成 1 个；**合法重复**（省略号、感叹/疑问、长音符、波浪线）除外。
 * 3. 整行去掉标点后为空（纯符号行）→ 整行丢弃（返回空串）。
 * 4. 只删噪，不补字、不改字、不换语序。
 */
object MangaOcrNoiseFilter {

    /** 允许保留重复的字符（省略号、感叹、疑问、长音、波浪、逗号句号、笑声标记）。 */
    private val ALLOWED_REPEATS: Set<Char> = setOf(
        '…', '‥', '.', '·',
        '!', '！', '?', '？',
        'ー', '〜', '～', '~',
        '、', '。', '，', ',',
        'w', 'W',
    )

    /** 假名判定（平假名 + 片假名 + 长音符）。 */
    fun isKana(ch: Char): Boolean =
        ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch == 'ー'

    /** 可能是噪声的 ASCII 可见字符（字母与常见符号，不含数字与空白）。 */
    private fun isNoiseCandidate(ch: Char): Boolean =
        ch.code in 0x21..0x7E && !ch.isDigit()

    /** 是否有「内容字符」（假名/汉字/字母/数字）。纯符号行返回 false。 */
    fun hasContent(text: String): Boolean = text.any { ch ->
        isKana(ch) || ch in '\u4E00'..'\u9FFF' || ch.isLetterOrDigit()
    }

    /**
     * 清洗一行 OCR 文本。
     *
     * @return 清洗后的文本；返回空串表示「整行应丢弃」。
     */
    fun clean(text: String): String {
        if (text.isBlank()) return ""
        val trimmed = text.trim()
        if (!hasContent(trimmed)) return ""
        val withoutIsolated = dropIsolatedAscii(trimmed)
        val compressed = compressRepeats(withoutIsolated)
        val out = compressed.trim()
        return if (hasContent(out)) out else ""
    }

    /** 批量清洗（丢弃空行，保持顺序）。 */
    fun cleanLines(lines: List<String>): List<String> =
        lines.map { clean(it) }.filter { it.isNotEmpty() }

    /**
     * 规则 1：删除「夹在假名中间、且自身孤立」的 ASCII 字母/符号。
     *
     * 「孤立」= 它左右都不是同类 ASCII 字符（即不构成英文单词的一部分）。
     * 前后各要求至少 [KANA_WINDOW] 个假名，避免把正常的英文短语误删。
     */
    private fun dropIsolatedAscii(text: String): String {
        if (text.length < 3) return text
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            val ch = text[i]
            if (!isNoiseCandidate(ch)) {
                sb.append(ch)
                continue
            }
            val prev = text.getOrNull(i - 1)
            val next = text.getOrNull(i + 1)
            // 与相邻 ASCII 连在一起 → 可能是真正的英文/符号串，不动
            if (prev != null && isNoiseCandidate(prev)) {
                sb.append(ch)
                continue
            }
            if (next != null && isNoiseCandidate(next)) {
                sb.append(ch)
                continue
            }
            if (kanaCountBefore(text, i) >= KANA_WINDOW && kanaCountAfter(text, i) >= KANA_WINDOW) {
                // 孤立噪声：直接丢弃
                continue
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun kanaCountBefore(text: String, index: Int): Int {
        var count = 0
        var i = index - 1
        var steps = 0
        while (i >= 0 && steps < KANA_WINDOW * 2) {
            val ch = text[i]
            if (isKana(ch)) count++ else if (ch.isWhitespace()) Unit else break
            i--
            steps++
        }
        return count
    }

    private fun kanaCountAfter(text: String, index: Int): Int {
        var count = 0
        var i = index + 1
        var steps = 0
        while (i < text.length && steps < KANA_WINDOW * 2) {
            val ch = text[i]
            if (isKana(ch)) count++ else if (ch.isWhitespace()) Unit else break
            i++
            steps++
        }
        return count
    }

    /** 规则 2：连续 ≥3 个相同字符压成 1 个（合法重复除外）。 */
    private fun compressRepeats(text: String): String {
        if (text.length < 3) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            var j = i
            while (j + 1 < text.length && text[j + 1] == ch) j++
            val runLength = j - i + 1
            if (runLength >= 3 && ch !in ALLOWED_REPEATS) {
                sb.append(ch)
            } else {
                sb.append(text, i, j + 1)
            }
            i = j + 1
        }
        return sb.toString()
    }

    /** 孤立 ASCII 判定所需的假名窗口。 */
    private const val KANA_WINDOW = 2
}
