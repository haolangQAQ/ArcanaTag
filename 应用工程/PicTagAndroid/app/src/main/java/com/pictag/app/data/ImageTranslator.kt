package com.pictag.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.pictag.app.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume

/** 一个待绘制的译文框。 */
data class TranslatedBlock(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val source: String,
    val translation: String,
    /** "JA" / "EN" */
    val lang: String,
    /** 覆盖底色（ARGB）：框外缘 2~4px 像素的**中位数**，用于原位盖住原文。 */
    val backgroundColor: Int,
    /** 是否应使用白字（底色偏暗）。保留给旧缓存/旧调用方，等价于 [textColor] 为白。 */
    val useLightText: Boolean,
    /**
     * 译文文字色（ARGB）。
     *
     * 默认优先取框内原文墨色（接近原排版观感）；只有墨色与覆盖底色的对比度不足时，
     * 才退到纯黑/纯白里对比度更高的那个。
     */
    val textColor: Int = 0,
    /** 原文是否经过外置 manga-ocr 精修（诊断与测试断言用；坐标不变）。 */
    val refined: Boolean = false,
)

/** 单张图的翻译结果。 */
data class ImageTranslation(
    val mediaId: Long,
    val imageWidth: Int,
    val imageHeight: Int,
    val blocks: List<TranslatedBlock>,
    val elapsedMs: Long,
    val detectedLines: Int = blocks.size,
    val onlineError: String? = null,
)

/**
 * 第 6 批 · 离线图片翻译引擎（OCR + 气泡合并 + 语种分流 + 翻译 + 缓存）。
 *
 * 全链路离线：
 * - OCR 用 ML Kit **Bundled**（模型随 APK，不依赖 GMS）。
 * - 翻译用端侧 Marian ONNX（[MarianTranslator]）。
 * - 结果缓存到 `cacheDir/translations/{mediaId}.json`，**不动数据库**。
 */
object ImageTranslator {

    private const val TAG = "Translate"
    const val CACHE_DIR_NAME = "translations"
    const val CACHE_MAX_BYTES = 50L * 1024 * 1024

    /**
     * 缓存结构版本。
     *
     * v2：日→中从「只用 ONNX Marian」改为「外置 GGUF 优先 + ONNX 兜底」。
     * v3：译文块新增 `textColor`（墨色取色），且覆盖底色改为外缘中位数——
     *     旧缓存里的配色会明显违和，一并失效重算（只动 cacheDir，不动数据库）。
     * v4：长文本改为**按句切分翻译**（修复整段 400 字被复读/截断），
     *     旧缓存里的整段译文本身是坏结果，必须失效重算。
     * v5：气泡合并改为两级聚类 + 噪声清洗 + 可选 manga-ocr 精修，
     *     同一张图的**分块与原文**都可能变，旧缓存必须整体失效。
     */
    const val CACHE_VERSION = 11

    data class TranslationProgress(
        val fraction: Float = 0f,
        val stage: String = "",
        val done: Int = 0,
        val total: Int = 0,
    )

    /** 送进 GGUF 的上下文最多几条（与 p3b 契约 `takeLast(2)` 对齐）。 */
    private const val CONTEXT_LINES = 2

    // ── 长文本切分 ─────────────────────────────────────────────────────

    /**
     * 单块送进翻译模型的最大字数。
     *
     * 实机结论：Marian / Qwen3 在「一整段 18 行 ~400 字」这种输入上会明显退化
     * （复读、截断）。60~80 字是这两套小模型仍能稳定出译文的区间。
     */
    const val CHUNK_MAX_CHARS = 70

    /** 超过该字数才进入切分流程；短句整句送进去语义更完整。 */
    const val CHUNK_TRIGGER_CHARS = 60

    /** 日文句界：右引号、句号、感叹号、问号、换行（含全角/半角）。 */
    private val SENTENCE_ENDERS = charArrayOf('」', '。', '！', '？', '!', '?', '\n')

    /**
     * 把一段长日文按句界切成若干短块（每块 <= [CHUNK_MAX_CHARS] 字）。
     *
     * 规则：
     * - 以句界为**切点且保留标点**（`」` 归前一句，避免引号孤立成块）；
     * - 单句本身超长时按逗号 `、` `，` `,` 再切，仍超长则硬切；
     * - 块内的换行**原样保留**，供上层按原文换行结构拼接。
     *
     * 纯函数，便于单测。
     */
    fun splitForTranslation(text: String, maxChars: Int = CHUNK_MAX_CHARS): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(16)
        // 60 字以内且未超过单块上限 → 整句直送（语义最完整）；否则进入句界切分。
        if (trimmed.length <= limit && trimmed.length <= CHUNK_TRIGGER_CHARS) return listOf(trimmed)

        // 1) 先按句界切成「句子」，标点跟在前一句尾部
        val sentences = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in trimmed) {
            sb.append(ch)
            if (ch in SENTENCE_ENDERS) {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) sentences += s
                sb.setLength(0)
            }
        }
        sb.toString().trim().takeIf { it.isNotEmpty() }?.let { sentences += it }

        // 2) 超长单句按次级标点再切，仍超长就硬切
        val pieces = ArrayList<String>(sentences.size)
        for (s in sentences) {
            if (s.length <= limit) {
                pieces += s
                continue
            }
            var rest = s
            while (rest.length > limit) {
                var cut = -1
                for (i in limit downTo (limit / 3)) {
                    val c = rest[i - 1]
                    if (c == '、' || c == '，' || c == ',' || c == ' ') {
                        cut = i
                        break
                    }
                }
                if (cut <= 0) cut = limit
                pieces += rest.substring(0, cut).trim()
                rest = rest.substring(cut)
            }
            if (rest.isNotBlank()) pieces += rest.trim()
        }

        // 3) 贪心合并相邻小块，尽量贴近 limit（块越少、上下文越完整）
        val out = ArrayList<String>()
        var acc = StringBuilder()
        for (p in pieces) {
            if (acc.isEmpty()) {
                acc.append(p)
                continue
            }
            if (acc.length + p.length <= limit) {
                acc.append(p)
            } else {
                out += acc.toString()
                acc = StringBuilder(p)
            }
        }
        if (acc.isNotEmpty()) out += acc.toString()
        return out.filter { it.isNotBlank() }
    }

    /**
     * 长文本的**按块翻译**：逐块送模型，再按原文换行结构拼回。
     *
     * 单块失败时保留原文该块（不整段丢），保证「能翻多少翻多少」。
     */
    internal suspend fun translateJaLong(
        context: Context,
        japaneseText: String,
        tags: List<String> = emptyList(),
        previousLines: List<String> = emptyList(),
        preferHighQuality: Boolean = false,
    ): String? {
        val chunks = splitForTranslation(japaneseText)
        if (chunks.isEmpty()) return null
        if (chunks.size == 1) {
            return translateJaLine(
                context = context,
                japaneseLine = chunks.first(),
                tags = tags,
                previousLines = previousLines,
                preferHighQuality = preferHighQuality,
            )
        }
        val contextLines = ArrayDeque<String>(CONTEXT_LINES + 1).apply { addAll(previousLines.takeLast(CONTEXT_LINES)) }
        val parts = ArrayList<String>(chunks.size)
        for (chunk in chunks) {
            val piece = translateJaLine(
                context = context,
                japaneseLine = chunk,
                tags = tags,
                previousLines = contextLines.toList(),
                preferHighQuality = preferHighQuality,
            )
            if (!piece.isNullOrBlank() && !MangaGgufTranslator.isUntranslatedJapanese(chunk, piece)) {
                parts += piece
            }
            contextLines.addLast(chunk)
            while (contextLines.size > CONTEXT_LINES) contextLines.removeFirst()
        }
        if (parts.isEmpty()) return null
        // 原文里有换行 → 按块换行排版（与原文换行结构一致）；单行原文 → 直接相连
        return if (japaneseText.contains('\n')) parts.joinToString("\n") else parts.joinToString("")
    }

    internal fun splitEnglishForTranslation(text: String, maxChars: Int = 120): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= maxChars) return listOf(trimmed)
        val sentences = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in trimmed) {
            sb.append(ch)
            if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) sentences += s
                sb.setLength(0)
            }
        }
        sb.toString().trim().takeIf { it.isNotEmpty() }?.let { sentences += it }
        val out = ArrayList<String>()
        var acc = StringBuilder()
        for (s in sentences) {
            if (acc.isEmpty()) {
                acc.append(s)
            } else if (acc.length + 1 + s.length <= maxChars) {
                acc.append(' ').append(s)
            } else {
                out += acc.toString()
                acc = StringBuilder(s)
            }
        }
        if (acc.isNotEmpty()) out += acc.toString()
        return out.filter { it.isNotBlank() }
    }

    internal suspend fun translateEnLong(
        context: Context,
        englishText: String,
        previousLines: List<String> = emptyList(),
    ): String? {
        val chunks = splitEnglishForTranslation(englishText)
        if (chunks.isEmpty()) return null
        if (chunks.size == 1) {
            val out = MangaGgufTranslator.translateEn(
                context = context,
                englishLine = chunks.first(),
                previousLines = previousLines,
            )
            return out?.takeIf { !MangaGgufTranslator.isUntranslatedEnglish(chunks.first(), it) }
        }
        val contextLines = ArrayDeque<String>(CONTEXT_LINES + 1).apply { addAll(previousLines.takeLast(CONTEXT_LINES)) }
        val parts = ArrayList<String>(chunks.size)
        for (chunk in chunks) {
            val piece = MangaGgufTranslator.translateEn(
                context = context,
                englishLine = chunk,
                previousLines = contextLines.toList(),
            )
            if (!piece.isNullOrBlank() && !MangaGgufTranslator.isUntranslatedEnglish(chunk, piece)) {
                parts += piece
            }
            contextLines.addLast(chunk)
            while (contextLines.size > CONTEXT_LINES) contextLines.removeFirst()
        }
        if (parts.isEmpty()) return null
        return if (englishText.contains('\n')) parts.joinToString("\n") else parts.joinToString(" ")
    }

    // ── 语种分流 ───────────────────────────────────────────────────────

    enum class Lang { JA, EN, SKIP }

    /** 判定单个文本块走哪条链路。纯函数，便于单测。 */
    fun detectLang(text: String): Lang {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Lang.SKIP
        var kana = 0
        var cjk = 0
        var latin = 0
        var other = 0
        for (ch in trimmed) {
            when {
                ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch in '\uFF66'..'\uFF9F' || ch == '\u3005' -> kana++
                ch in '\u4E00'..'\u9FFF' -> cjk++
                (ch.isLetter() && ch.code < 128) || ch in '\uFF21'..'\uFF3A' || ch in '\uFF41'..'\uFF5A' -> latin++
                ch.isDigit() || ch.isWhitespace() || ch in "!?.,;:'\"()[]{}<>-–—…~/\\|@#\$%&*+=_" -> other++
                else -> other++
            }
        }
        // 含平假名/片假名 → 日语（日文里混汉字也很正常）
        if (kana > 0) return Lang.JA
        val letters = latin + cjk
        if (letters == 0) return Lang.SKIP
        // 拉丁字母占比 >= 50% → 英语
        if (latin.toFloat() / letters >= 0.5f) return Lang.EN
        // 纯中文/纯符号 → 不翻译
        return Lang.SKIP
    }

    // ── 气泡合并 ───────────────────────────────────────────────────────

    /** OCR 行。 */
    data class OcrLine(
        val text: String,
        val box: Rect,
        /**
         * 这块里含几行 OCR 行（合并后会累加）。
         *
         * 必须有它：「框高 ≤ 6 行」的闸门如果拿**合并后**的框高去比，
         * 阈值会跟着框一起长大（自己比自己恒真），18 行整栏就会被焊成一个大框。
         */
        val lineCount: Int = 1,
    )

    /** 单行高度（合并块按行数摊平），用于「行距 / 框高」闸门。 */
    private fun OcrLine.singleLineHeight(): Int =
        (box.height() / lineCount.coerceAtLeast(1)).coerceAtLeast(1)

    /**
     * 把同一气泡内的多行合并成整句。**两级聚类**：
     *
     * 1. **先聚气泡**：按几何邻近把 OCR 行并查集分成「气泡」候选组——
     *    跨气泡的行（相邻气泡、旁白栏、标题字）在这一步就被切开，
     *    不会像旧实现那样靠单层贪心 `indexOfFirst { canMerge }` 一路焊死成整栏；
     * 2. **再聚段落**：组内仍用原来的四道闸门（字数 / 行距 0.9× / 水平重叠 50% / 框高 ≤6 行）
     *    逐条合并，闸门作为兜底保留——即使聚类把两个气泡误并，闸门也会在超限处停手。
     *
     * 组内阅读顺序：
     * - 竖排（列）→ 从**右到左**拼接；
     * - 横排 → 从**上到下**拼接。
     *
     * 纯函数，便于单测（日漫竖排切碎了会翻译不通，这一步是质量关键）。
     */
    fun mergeBubbles(lines: List<OcrLine>): List<OcrLine> {
        if (lines.size <= 1) return lines
        val groups = clusterBubbles(lines)
        val merged = ArrayList<OcrLine>(groups.size)
        for (group in groups) {
            val remaining = group.sortedWith(
                compareBy({ it.box.top }, { it.box.left }),
            ).toMutableList()
            while (remaining.isNotEmpty()) {
                var current = remaining.removeAt(0)
                var grew = true
                while (grew) {
                    grew = false
                    val idx = remaining.indexOfFirst { other -> canMerge(current, other) }
                    if (idx >= 0) {
                        val other = remaining.removeAt(idx)
                        current = combine(current, other, isVerticalPair(current, other))
                        grew = true
                    }
                }
                merged += current
            }
        }
        // 输出顺序回到「从上到下、从左到右」，便于上层按阅读顺序喂上下文
        return merged.sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    /** 单个气泡允许合并的最大字数；超过就当成「另一段」，交给按句切分处理。 */
    const val MAX_MERGED_CHARS = 260

    /** 单个气泡允许合并的最大行数（整栏旁白必须被切开）。 */
    const val MAX_MERGED_LINES = 6

    /**
     * 一级聚类：把 OCR 行按几何邻近分成气泡候选组（并查集）。
     *
     * 阈值比 [canMerge] 宽松（同气泡的行必须进同一组，否则二级合并没有机会），
     * 但要求「同带 + 明显重叠」，避免把相邻气泡/相邻栏并进来。
     */
    fun clusterBubbles(lines: List<OcrLine>): List<List<OcrLine>> {
        if (lines.isEmpty()) return emptyList()
        val parent = IntArray(lines.size) { it }
        fun find(x: Int): Int {
            var i = x
            while (parent[i] != i) {
                parent[i] = parent[parent[i]]
                i = parent[i]
            }
            return i
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }
        for (i in lines.indices) {
            for (j in i + 1 until lines.size) {
                if (sameBubble(lines[i], lines[j])) union(i, j)
            }
        }
        val buckets = LinkedHashMap<Int, MutableList<OcrLine>>()
        for (i in lines.indices) {
            buckets.getOrPut(find(i)) { ArrayList() } += lines[i]
        }
        return buckets.values.toList()
    }

    /** 两个 OCR 行是否可能属于同一个气泡（一级聚类判据）。 */
    private fun sameBubble(a: OcrLine, b: OcrLine): Boolean {
        val aVertical = isVerticalBox(a.box)
        val bVertical = isVerticalBox(b.box)
        if (aVertical && bVertical) {
            val hGap = horizontalGap(a.box, b.box)
            val vOverlap = verticalOverlap(a.box, b.box)
            val minH = minOf(a.box.height(), b.box.height()).coerceAtLeast(1)
            val maxW = maxOf(a.box.width(), b.box.width()).coerceAtLeast(1)
            return hGap <= maxW * 1.8f && vOverlap >= minH * 0.30f
        }
        if (!aVertical && !bVertical) {
            val vGap = verticalGap(a.box, b.box)
            val hOverlap = horizontalOverlap(a.box, b.box)
            val minW = minOf(a.box.width(), b.box.width()).coerceAtLeast(1)
            val maxH = maxOf(a.box.height(), b.box.height()).coerceAtLeast(1)
            if (vGap <= maxH * 1.8f && hOverlap >= minW * 0.30f) return true
            // 短竖排（高/宽比不足 2.2）横向并排：按列同气泡，否则会被拆成两段
            return isVerticalPair(a, b)
        }
        // 横竖混排（气泡里夹一行短竖排 / 标题字）：必须真的贴在一起
        val dx = horizontalGap(a.box, b.box).toFloat() /
            maxOf(a.box.width(), b.box.width()).coerceAtLeast(1)
        val dy = verticalGap(a.box, b.box).toFloat() /
            maxOf(a.box.height(), b.box.height()).coerceAtLeast(1)
        return dx <= 0.6f && dy <= 1.2f
    }

    /**
     * 竖排判定（严格版，用于聚类与阅读顺序）：
     * **列宽 < 行高 且 高度 > 2.2 × 宽度**。
     *
     * 旧判据 `height > width * 1.4` 会把「一行两三个字」的短句也当成竖排，
     * 于是横向短句被从右往左拼、语序直接反了。
     */
    fun isVerticalBox(box: Rect): Boolean =
        box.width() < box.height() && box.height() > box.width() * 2.2f

    /**
     * 这一对行是否该按竖排处理。
     *
     * 严格竖排（[isVerticalBox]）直接成立；**短竖排**（比值不足 2.2 但明显高于 1.4）
     * 只有在「水平紧邻同带」时才按列处理——正是单列短竖排最容易误判的场景。
     */
    private fun isVerticalPair(a: OcrLine, b: OcrLine): Boolean {
        if (isVerticalBox(a.box) && isVerticalBox(b.box)) return true
        val aNarrow = a.box.height() > a.box.width() * 1.4f
        val bNarrow = b.box.height() > b.box.width() * 1.4f
        if (!aNarrow || !bNarrow) return false
        val hGap = horizontalGap(a.box, b.box)
        val vOverlap = verticalOverlap(a.box, b.box)
        val minW = minOf(a.box.width(), b.box.width()).coerceAtLeast(1)
        val minH = minOf(a.box.height(), b.box.height()).coerceAtLeast(1)
        return hGap <= minW * 0.6f && vOverlap >= minH * 0.5f
    }

    private fun horizontalGap(a: Rect, b: Rect): Int =
        if (b.left >= a.right) b.left - a.right else a.left - b.right

    private fun verticalGap(a: Rect, b: Rect): Int =
        if (b.top >= a.bottom) b.top - a.bottom else a.top - b.bottom

    private fun horizontalOverlap(a: Rect, b: Rect): Int =
        minOf(a.right, b.right) - maxOf(a.left, b.left)

    private fun verticalOverlap(a: Rect, b: Rect): Int =
        minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)

    private fun canMerge(a: OcrLine, b: OcrLine): Boolean {
        if (a.text.length + b.text.length > MAX_MERGED_CHARS) return false
        if (a.lineCount + b.lineCount > MAX_MERGED_LINES) return false
        return if (isVerticalPair(a, b)) {
            // 竖排：同一行带、水平相邻；列间距不超过列宽的 1.2 倍，且纵向明显重叠
            val hGap = horizontalGap(a.box, b.box)
            val vOverlap = verticalOverlap(a.box, b.box)
            val minH = minOf(a.box.height(), b.box.height()).coerceAtLeast(1)
            hGap <= minOf(a.box.width(), b.box.width()) * 1.2f && vOverlap >= minH * 0.5f
        } else {
            // 横排：垂直相邻、水平明显重叠（同一椭圆气泡上下行宽度差较大，放宽到 0.35）
            val vGap = verticalGap(a.box, b.box)
            val overlap = horizontalOverlap(a.box, b.box)
            val minW = minOf(a.box.width(), b.box.width()).coerceAtLeast(1)
            // 行高按「单行」算，不能用合并后的框高（否则阈值跟着框长大，永不停手）
            val lineH = maxOf(a.singleLineHeight(), b.singleLineHeight())
            val unionH = maxOf(a.box.bottom, b.box.bottom) - minOf(a.box.top, b.box.top)
            vGap <= lineH * 1.15f && overlap >= minW * 0.35f && unionH <= lineH * MAX_MERGED_LINES
        }
    }

    private fun combine(a: OcrLine, b: OcrLine, vertical: Boolean): OcrLine {
        val box = Rect(
            minOf(a.box.left, b.box.left),
            minOf(a.box.top, b.box.top),
            maxOf(a.box.right, b.box.right),
            maxOf(a.box.bottom, b.box.bottom),
        )
        // 竖排从右到左：left 更大的先读
        val text = if (vertical) {
            val (first, second) = if (a.box.left >= b.box.left) a to b else b to a
            first.text + second.text
        } else {
            val (first, second) = if (a.box.top <= b.box.top) a to b else b to a
            // 横排拉丁字母之间补空格；中日文直接相连
            val needSpace = first.text.lastOrNull()?.let { it.isLetter() && it.code < 128 } == true &&
                second.text.firstOrNull()?.let { it.isLetter() && it.code < 128 } == true
            if (needSpace) first.text + " " + second.text else first.text + second.text
        }
        return OcrLine(text, box, a.lineCount + b.lineCount)
    }

    // ── OCR ────────────────────────────────────────────────────────────

    /**
     * 跑日语识别器为主、英语识别器兜底。
     *
     * **不再无条件双跑**：日文页先只跑 JA，假名占比够就直接用（省一半 OCR 时间）；
     * 假名占比过低说明 JA 把日文读成了拉丁乱码，这时才跑 EN 兜底，
     * 并用「字符数明显更多」作为次级判据（[chooseOcrResult]）。
     */
    suspend fun recognize(bitmap: Bitmap): List<OcrLine> {
        require(bitmap.config == Bitmap.Config.ARGB_8888 || bitmap.config == null) {
            "OCR 需要软件 ARGB_8888 位图"
        }
        val image = InputImage.fromBitmap(bitmap, 0)
        val ja = recognizeWith(
            TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()),
            image,
        )
        if (ja.isNotEmpty() && kanaRatioOf(ja) >= KANA_RATIO_MIN) return ja
        val en = recognizeWith(
            TextRecognition.getClient(TextRecognizerOptions.Builder().build()),
            image,
        )
        return chooseOcrResult(ja, en)
    }

    /** 假名占比下限：低于它认为 JA 识别器没读到日文（乱码/纯拉丁误读）。 */
    const val KANA_RATIO_MIN = 0.08f

    /** 一行结果里「假名 / 内容字符」的比例（纯函数，可单测）。 */
    fun kanaRatioOf(lines: List<OcrLine>): Float {
        var kana = 0
        var content = 0
        for (line in lines) {
            for (ch in line.text) {
                if (MangaOcrNoiseFilter.isKana(ch)) {
                    kana++
                    content++
                } else if (ch.isLetterOrDigit()) {
                    content++
                }
            }
        }
        if (content == 0) return 0f
        return kana.toFloat() / content
    }

    /**
     * 两路 OCR 结果择优（纯函数）。
     *
     * 1. 任一路为空 → 用另一路；
     * 2. JA 假名占比达标 → 直接用 JA（日文页面这是唯一正确的一路）；
     * 3. 否则比字符数：EN 明显更多（>1.15 倍）才换 EN，避免为几字符抖动来回跳。
     */
    fun chooseOcrResult(ja: List<OcrLine>, en: List<OcrLine>): List<OcrLine> {
        if (ja.isEmpty()) return en
        if (en.isEmpty()) return ja
        if (kanaRatioOf(ja) >= KANA_RATIO_MIN) return ja
        val jaChars = ja.sumOf { it.text.length }
        val enChars = en.sumOf { it.text.length }
        return if (enChars > jaChars * 1.15f) en else ja
    }

    private suspend fun recognizeWith(recognizer: TextRecognizer, image: InputImage): List<OcrLine> =
        suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    val lines = ArrayList<OcrLine>()
                    for (block in result.textBlocks) {
                        for (line in block.lines) {
                            val text = line.text.trim()
                            if (text.isEmpty()) continue
                            line.boundingBox?.let { lines.add(OcrLine(text, it)) }
                        }
                    }
                    runCatching { recognizer.close() }
                    cont.resume(lines)
                }
                .addOnFailureListener { e ->
                    AppLogger.e(TAG, "OCR 失败", e)
                    runCatching { recognizer.close() }
                    cont.resume(emptyList())
                }
        }

    // ── 主流程 ─────────────────────────────────────────────────────────

    /**
     * 单句日→中：**优先外置 GGUF（Qwen3）→ 失败/未安装静默回落 ONNX Marian**。
     *
     * 两个后端都用可注入参数，便于单测覆盖「GGUF 命中」「GGUF 抛异常回落」「两侧全挂返回 null」
     * 而不需要真机与 378 MB 模型。任何一层抛异常都在这里被吃掉，绝不向上冒泡。
     */
    internal suspend fun translateJaLine(
        context: Context,
        japaneseLine: String,
        tags: List<String> = emptyList(),
        previousLines: List<String> = emptyList(),
        preferHighQuality: Boolean = false,
        gguf: suspend () -> String? = {
            MangaGgufTranslator.translate(
                context = context,
                japaneseLine = japaneseLine,
                tags = tags,
                previousLines = previousLines,
                preferHighQuality = preferHighQuality,
            )
        },
        onnx: () -> String? = {
            val hasAsset = runCatching {
                context.assets.open("models/translate/ja_zh_encoder_q8.onnx").close(); true
            }.getOrDefault(false)
            if (hasAsset) MarianTranslator.translateJaToZh(japaneseLine)?.text else null
        },
    ): String? {
        val fromGguf = runCatching { gguf() }
            .onFailure { AppLogger.w(TAG, "GGUF 翻译异常，回落 ONNX: ${it.message}") }
            .getOrNull()
        if (!fromGguf.isNullOrBlank()) return fromGguf
        return runCatching { onnx() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun cacheEngineTag(apiConfig: OnlineVlmConfig?): String =
        if (apiConfig?.isConfigured == true) {
            "online:${OnlineVlmTranslator.resolveEndpoint(apiConfig.baseUrl)}|${apiConfig.model.trim()}"
        } else {
            "offline"
        }

    private fun boxIoMin(a: Rect, b: Rect): Float {
        val ix0 = maxOf(a.left, b.left)
        val iy0 = maxOf(a.top, b.top)
        val ix1 = minOf(a.right, b.right)
        val iy1 = minOf(a.bottom, b.bottom)
        if (ix1 <= ix0 || iy1 <= iy0) return 0f
        val inter = (ix1 - ix0).toFloat() * (iy1 - iy0).toFloat()
        val areaA = a.width().toFloat() * a.height().toFloat()
        val areaB = b.width().toFloat() * b.height().toFloat()
        return inter / minOf(areaA, areaB).coerceAtLeast(1f)
    }

    /**
     * 对一张图执行「OCR → 合并 → 分流 → 翻译」。**只应在用户主动点「翻译」时调用。**
     */
    suspend fun translate(
        context: Context,
        mediaId: Long,
        bitmap: Bitmap,
        apiConfig: OnlineVlmConfig? = null,
        forceRefresh: Boolean = false,
        onProgress: (TranslationProgress) -> Unit = {},
    ): ImageTranslation? = withContext(Dispatchers.Default) {
        val started = SystemClock.elapsedRealtime()
        MarianTranslator.attachContext(context)
        val engineTag = cacheEngineTag(apiConfig)
        if (forceRefresh) {
            clearCacheFor(context, mediaId)
        } else {
            val cached = loadCache(context, mediaId, engineTag)
            if (cached != null) return@withContext cached
        }

        var onlineError: String? = null
        if (apiConfig?.isConfigured == true) {
            onProgress(TranslationProgress(0.12f, "正在调用在线视觉 API 识别并翻译…"))
            val onlineRes = OnlineVlmTranslator.translateWithResult(bitmap, apiConfig)
            val onlineBlocks = onlineRes.blocks
            if (!onlineBlocks.isNullOrEmpty()) {
                saveCache(context, mediaId, onlineBlocks, bitmap.width, bitmap.height, started, engineTag)
                onProgress(TranslationProgress(1f, "翻译完成", onlineBlocks.size, onlineBlocks.size))
                val elapsed = SystemClock.elapsedRealtime() - started
                return@withContext ImageTranslation(mediaId, bitmap.width, bitmap.height, onlineBlocks, elapsed, onlineBlocks.size)
            }
            onlineError = onlineRes.errorMessage
            val hint = onlineError?.let { "在线接口失败（$it），已回退离线模型…" } ?: "在线接口不可用，已回退内置离线模型…"
            onProgress(TranslationProgress(0.18f, hint))
        }

        onProgress(TranslationProgress(0.06f, "正在准备翻译模型…"))
        val merged = runCatching {
            onProgress(TranslationProgress(0.18f, "正在检测气泡并识别文字…"))
            val comicLines = if (ComicBubbleDetector.isAvailable(context) && BaberuOcrEngine.isAvailable(context)) {
                val dets = ComicBubbleDetector.detect(context, bitmap)
                val grouped = LinkedHashMap<Rect, MutableList<Pair<Rect, String>>>()
                val standalone = ArrayList<OcrLine>()
                for (d in dets) {
                    val txt = BaberuOcrEngine.recognizeCrop(context, bitmap, d.box).trim()
                    if (txt.isEmpty()) continue
                    val enc = d.enclosingBubble
                    if (enc != null) {
                        grouped.getOrPut(enc) { ArrayList() }.add(d.box to txt)
                    } else {
                        standalone += OcrLine(txt, d.box)
                    }
                }
                val fromBubbles = grouped.entries.map { (enc, items) ->
                    val vertical = items.size > 1 && items.all { (b, _) -> isVerticalBox(b) }
                    val ordered = if (vertical) {
                        items.sortedByDescending { it.first.centerX() }
                    } else {
                        items.sortedWith(compareBy({ it.first.top }, { it.first.left }))
                    }
                    val joined = if (vertical) {
                        ordered.joinToString("") { it.second }
                    } else {
                        ordered.joinToString(" ") { it.second }
                    }
                    OcrLine(joined, enc, items.size)
                }
                (fromBubbles + standalone).sortedWith(compareBy({ it.box.top }, { it.box.left }))
            } else {
                emptyList()
            }

            val mlKitRaw = recognize(bitmap)
            val mlKitMerged = if (mlKitRaw.isNotEmpty()) mergeBubbles(mlKitRaw) else emptyList()
            val finalLines = if (comicLines.isEmpty()) {
                mlKitMerged
            } else {
                // 对面积较大的密集文本气泡，若全分辨率 ML Kit 识别出的字符明显多于 224×224 Baberu，则用 ML Kit 文本替换
                val refinedComic = comicLines.map { cl ->
                    val largeBox = (cl.box.width().toLong() * cl.box.height().toLong()) > 224L * 224L * 2L ||
                        maxOf(cl.box.width(), cl.box.height()) > 420
                    if (!largeBox) {
                        cl
                    } else {
                        val overlappingMl = mlKitMerged.filter { ml -> boxIoMin(ml.box, cl.box) >= 0.35f }
                        val mlJoined = overlappingMl.joinToString("\n") { it.text.trim() }.trim()
                        val mlChars = mlJoined.count { it.isLetterOrDigit() || MangaOcrNoiseFilter.isKana(it) || it in '\u4E00'..'\u9FFF' }
                        val baberuChars = cl.text.count { it.isLetterOrDigit() || MangaOcrNoiseFilter.isKana(it) || it in '\u4E00'..'\u9FFF' }
                        if (mlChars >= 12 && mlChars > baberuChars * 1.4f) cl.copy(text = mlJoined) else cl
                    }
                }
                val supplements = mlKitMerged.filter { ml ->
                    val cleaned = MangaOcrNoiseFilter.clean(ml.text)
                    val contentCount = cleaned.count { it.isLetterOrDigit() || MangaOcrNoiseFilter.isKana(it) || it in '\u4E00'..'\u9FFF' }
                    contentCount >= 2 &&
                        detectLang(cleaned) != Lang.SKIP &&
                        refinedComic.none { cl -> boxIoMin(ml.box, cl.box) >= 0.15f }
                }
                (refinedComic + supplements).sortedWith(compareBy({ it.box.top }, { it.box.left }))
            }
            AppLogger.i(TAG, "OCR 完成 mediaId=$mediaId comicLines=${comicLines.size} mlKit=${mlKitMerged.size} finalLines=${finalLines.size}")
            finalLines
        }.getOrElse {
            AppLogger.e(TAG, "OCR 流程异常 mediaId=$mediaId", it)
            return@withContext null
        }
        if (merged.isEmpty()) {
            onProgress(TranslationProgress(1f, "未检测到文字"))
            return@withContext ImageTranslation(mediaId, bitmap.width, bitmap.height, emptyList(), 0L, 0, onlineError)
        }
        val blocks = ArrayList<TranslatedBlock>(merged.size)
        // 外置 manga-ocr 是否就绪（每张图只查一次，避免逐块 stat 文件）
        val refinerReady = MangaOcrRefiner.isInstalled(context)
        // 同一张图内的前文（日文原文），最多 2 条，喂给 GGUF 解代词省略/指代
        val recentJa = ArrayDeque<String>(CONTEXT_LINES + 1)
        val recentEn = ArrayDeque<String>(CONTEXT_LINES + 1)
        for ((idx, rawLine) in merged.withIndex()) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val frac = 0.28f + (idx.toFloat() / merged.size.coerceAtLeast(1)) * 0.68f
            onProgress(TranslationProgress(frac, "正在翻译文本…", idx + 1, merged.size))
            // ① 噪声清洗：删掉假名串里孤立的 `g`/`u`/`@`/`%`、压掉病态重复、丢弃纯符号行
            val cleanedText = MangaOcrNoiseFilter.clean(rawLine.text)
            if (cleanedText.isEmpty()) continue
            var line = if (cleanedText == rawLine.text) rawLine else rawLine.copy(text = cleanedText)
            val lang = detectLang(line.text)
            if (lang == Lang.SKIP) continue
            // ② 可选精修：只处理「小而有把握」的日文块；失败/未安装一律保留 ML Kit 结果
            var refined = false
            if (lang == Lang.JA && refinerReady && MangaOcrRefiner.shouldAttempt(line.text)) {
                val better = MangaOcrRefiner.refine(context, bitmap, line.box, line.text)
                if (!better.isNullOrBlank() && better != line.text) {
                    line = line.copy(text = better)
                    refined = true
                }
            }
            val translated = when (lang) {
                // 长文本必须先按句切分再逐块翻译：整段一次喂给 0.6b/1.7b 会复读或截断。
                Lang.JA -> translateJaLong(
                    context = context,
                    japaneseText = line.text,
                    previousLines = recentJa.toList(),
                )
                Lang.EN -> translateEnLong(
                    context = context,
                    englishText = line.text,
                    previousLines = recentEn.toList(),
                )
                Lang.SKIP -> null
            } ?: continue
            if (lang == Lang.JA) {
                recentJa.addLast(line.text)
                while (recentJa.size > CONTEXT_LINES) recentJa.removeFirst()
            } else if (lang == Lang.EN) {
                recentEn.addLast(line.text)
                while (recentEn.size > CONTEXT_LINES) recentEn.removeFirst()
            }
            val cover = sampleCoverColor(bitmap, line.box)
            val ink = sampleInkColor(bitmap, line.box)
            val textColor = pickTextColor(cover, ink)
            blocks += TranslatedBlock(
                left = line.box.left,
                top = line.box.top,
                right = line.box.right,
                bottom = line.box.bottom,
                source = line.text,
                translation = translated,
                lang = if (lang == Lang.JA) "JA" else "EN",
                backgroundColor = cover,
                useLightText = luminanceOf(textColor) > 0.5f,
                textColor = textColor,
                refined = refined,
            )
        }
        if (blocks.isNotEmpty()) {
            saveCache(context, mediaId, blocks, bitmap.width, bitmap.height, started, "offline")
        } else {
            AppLogger.w(TAG, "OCR 检出 ${merged.size} 行但译文为 0 块，跳过写缓存 mediaId=$mediaId")
        }
        onProgress(TranslationProgress(1f, "翻译完成", merged.size, merged.size))
        val elapsed = SystemClock.elapsedRealtime() - started
        AppLogger.i(TAG, "translated mediaId=$mediaId blocks=${blocks.size} elapsed=${elapsed}ms")
        ImageTranslation(mediaId, bitmap.width, bitmap.height, blocks, elapsed, merged.size, onlineError)
    }

    /**
     * 采样覆盖底色：**框外缘 2~4px 一圈像素的逐通道中位数**。
     *
     * 为什么用中位数而不是均值：气泡边缘常压着线稿/网点，均值会被黑色描边拉暗，
     * 中位数对这类离群点不敏感，取出来更接近气泡本来的底色。
     */
    fun sampleCoverColor(bitmap: Bitmap, box: Rect): Int {
        val samples = ArrayList<Int>(512)
        val outer = 4
        val inner = 2
        val x0 = (box.left - outer).coerceAtLeast(0)
        val y0 = (box.top - outer).coerceAtLeast(0)
        val x1 = (box.right + outer).coerceAtMost(bitmap.width - 1)
        val y1 = (box.bottom + outer).coerceAtMost(bitmap.height - 1)
        if (x1 <= x0 || y1 <= y0) return 0xFFFFFFFF.toInt()
        val stepX = ((x1 - x0) / 24).coerceAtLeast(1)
        val stepY = ((y1 - y0) / 24).coerceAtLeast(1)
        var y = y0
        while (y <= y1) {
            val inBandY = y < box.top - inner || y > box.bottom + inner
            var x = x0
            while (x <= x1) {
                val inBandX = x < box.left - inner || x > box.right + inner
                // 只要「环带」：横向或纵向落在框外 2~4px 之间
                if (inBandY || inBandX) samples += bitmap.getPixel(x, y)
                x += stepX
            }
            y += stepY
        }
        if (samples.isEmpty()) return 0xFFFFFFFF.toInt()
        return medianColor(samples.toIntArray())
    }

    /**
     * 采样框内**原文墨色**：取框内亮度最低的 15% 像素的中位数。
     *
     * 漫画正文基本是黑字（或深色描边字），取最暗的一撮比取全框均值更稳，
     * 不会被大面积白色气泡底稀释成浅灰。
     */
    fun sampleInkColor(bitmap: Bitmap, box: Rect): Int {
        val x0 = box.left.coerceAtLeast(0)
        val y0 = box.top.coerceAtLeast(0)
        val x1 = box.right.coerceAtMost(bitmap.width - 1)
        val y1 = box.bottom.coerceAtMost(bitmap.height - 1)
        if (x1 <= x0 || y1 <= y0) return 0xFF000000.toInt()
        val stepX = ((x1 - x0) / 20).coerceAtLeast(1)
        val stepY = ((y1 - y0) / 20).coerceAtLeast(1)
        val pixels = ArrayList<Int>(512)
        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                pixels += bitmap.getPixel(x, y)
                x += stepX
            }
            y += stepY
        }
        if (pixels.isEmpty()) return 0xFF000000.toInt()
        val sorted = pixels.sortedBy { luminanceOf(it) }
        val take = (sorted.size * 0.15f).toInt().coerceIn(1, sorted.size)
        return medianColor(sorted.take(take).toIntArray())
    }

    /** 逐通道中位数。 */
    fun medianColor(samples: IntArray): Int {
        if (samples.isEmpty()) return 0xFF000000.toInt()
        val r = IntArray(samples.size) { (samples[it] shr 16) and 0xFF }.also { it.sort() }
        val g = IntArray(samples.size) { (samples[it] shr 8) and 0xFF }.also { it.sort() }
        val b = IntArray(samples.size) { samples[it] and 0xFF }.also { it.sort() }
        val mid = samples.size / 2
        return (0xFF shl 24) or (r[mid] shl 16) or (g[mid] shl 8) or b[mid]
    }

    /** WCAG 相对亮度（0..1），用于对比度判定。 */
    fun relativeLuminance(color: Int): Float {
        fun channel(v: Int): Float {
            val c = v / 255f
            return if (c <= 0.03928f) c / 12.92f else Math.pow(((c + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
        }
        val r = channel((color shr 16) and 0xFF)
        val g = channel((color shr 8) and 0xFF)
        val b = channel(color and 0xFF)
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    /** WCAG 对比度（1..21）。 */
    fun contrastRatio(a: Int, b: Int): Float {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /**
     * 选文字色：**优先贴近原文墨色**，对比度不够才退到黑/白。
     *
     * 阈值 4.5 是 WCAG AA 正文标准；低于它说明墨色和底色糊在一起，
     * 此时在黑/白里挑对比度更高的那个，保证「一定能读」。
     */
    fun pickTextColor(cover: Int, ink: Int): Int {
        val inkRatio = contrastRatio(ink, cover)
        if (inkRatio >= 4.5f) return ink or (0xFF shl 24)
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        return if (contrastRatio(black, cover) >= contrastRatio(white, cover)) black else white
    }

    /** 旧入口保留：等价于覆盖底色采样（外扩一圈的均值近似）。 */
    fun sampleBackground(bitmap: Bitmap, box: Rect): Int {
        val x0 = (box.left - 3).coerceAtLeast(0)
        val y0 = (box.top - 3).coerceAtLeast(0)
        val x1 = (box.right + 3).coerceAtMost(bitmap.width - 1)
        val y1 = (box.bottom + 3).coerceAtMost(bitmap.height - 1)
        if (x1 <= x0 || y1 <= y0) return 0xFFFFFFFF.toInt()
        var r = 0L
        var g = 0L
        var b = 0L
        var n = 0
        val stepX = ((x1 - x0) / 8).coerceAtLeast(1)
        val stepY = ((y1 - y0) / 8).coerceAtLeast(1)
        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val px = bitmap.getPixel(x, y)
                r += (px shr 16) and 0xFF
                g += (px shr 8) and 0xFF
                b += px and 0xFF
                n++
                x += stepX
            }
            y += stepY
        }
        if (n == 0) return 0xFFFFFFFF.toInt()
        return (0xFF shl 24) or
            (((r / n).toInt()) shl 16) or
            (((g / n).toInt()) shl 8) or
            ((b / n).toInt())
    }

    fun luminanceOf(color: Int): Float {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    // ── 缓存 ───────────────────────────────────────────────────────────

    fun cacheDir(context: Context): File =
        File(context.cacheDir, CACHE_DIR_NAME).apply { if (!exists()) mkdirs() }

    fun cacheFile(context: Context, mediaId: Long): File =
        File(cacheDir(context), "$mediaId.json")

    fun loadCache(context: Context, mediaId: Long, engineTag: String = "offline"): ImageTranslation? {
        val f = cacheFile(context, mediaId)
        if (!f.exists()) return null
        return runCatching {
            val obj = JSONObject(f.readText())
            if (obj.optInt("version", 0) != CACHE_VERSION) return null
            if (obj.optString("engine", "offline") != engineTag) return null
            val arr = obj.optJSONArray("blocks") ?: JSONArray()
            val blocks = ArrayList<TranslatedBlock>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                blocks += TranslatedBlock(
                    left = o.getInt("l"),
                    top = o.getInt("t"),
                    right = o.getInt("r"),
                    bottom = o.getInt("b"),
                    source = o.getString("src"),
                    translation = o.getString("dst"),
                    lang = o.optString("lang", "JA"),
                    backgroundColor = o.optInt("bg", 0xFFFFFFFF.toInt()),
                    useLightText = o.optBoolean("light", false),
                    // 旧缓存没有 tc：按 useLightText 回退成黑/白，仍是可读的
                    textColor = o.optInt(
                        "tc",
                        if (o.optBoolean("light", false)) 0xFFFFFFFF.toInt() else 0xFF111111.toInt(),
                    ),
                    refined = o.optBoolean("rf", false),
                )
            }
            f.setLastModified(System.currentTimeMillis())
            ImageTranslation(
                mediaId = mediaId,
                imageWidth = obj.optInt("w", 0),
                imageHeight = obj.optInt("h", 0),
                blocks = blocks,
                elapsedMs = 0L,
            )
        }.onFailure {
            AppLogger.e(TAG, "缓存读取失败 mediaId=$mediaId", it)
        }.getOrNull()
    }

    fun saveCache(
        context: Context,
        mediaId: Long,
        blocks: List<TranslatedBlock>,
        width: Int,
        height: Int,
        startedAt: Long,
        engineTag: String = "offline",
    ) {
        runCatching {
            val arr = JSONArray()
            blocks.forEach { blk ->
                arr.put(
                    JSONObject().apply {
                        put("l", blk.left)
                        put("t", blk.top)
                        put("r", blk.right)
                        put("b", blk.bottom)
                        put("src", blk.source)
                        put("dst", blk.translation)
                        put("lang", blk.lang)
                        put("bg", blk.backgroundColor)
                        put("light", blk.useLightText)
                        put("tc", blk.textColor)
                        put("rf", blk.refined)
                    }
                )
            }
            val obj = JSONObject().apply {
                put("version", CACHE_VERSION)
                put("engine", engineTag)
                put("w", width)
                put("h", height)
                put("blocks", arr)
            }
            cacheFile(context, mediaId).writeText(obj.toString())
            enforceCacheBudget(context)
        }.onFailure {
            AppLogger.e(TAG, "缓存写入失败 mediaId=$mediaId", it)
        }
    }

    fun clearCacheFor(context: Context, mediaId: Long): Boolean {
        val f = cacheFile(context, mediaId)
        return if (f.exists()) f.delete() else false
    }

    fun clearCache(context: Context): Long {
        val dir = cacheDir(context)
        var freed = 0L
        dir.listFiles()?.forEach { f ->
            val len = f.length()
            if (f.delete()) freed += len
        }
        AppLogger.i(TAG, "cache cleared freed=$freed")
        return freed
    }

    fun cacheSize(context: Context): Long =
        cacheDir(context).listFiles()?.sumOf { it.length() } ?: 0L

    /** LRU：按最后修改时间淘汰，保留不超过 [CACHE_MAX_BYTES]。 */
    fun enforceCacheBudget(context: Context) {
        val files = cacheDir(context).listFiles()?.toList() ?: return
        if (files.isEmpty()) return
        selectFilesToEvict(
            files.map { Triple(it, it.lastModified(), it.length()) },
            CACHE_MAX_BYTES,
        ).forEach { it.delete() }
    }

    /** 纯函数版 LRU 选择，单测直接覆盖。 */
    fun selectFilesToEvict(
        entries: List<Triple<File, Long, Long>>,
        maxBytes: Long,
    ): List<File> {
        if (entries.isEmpty()) return emptyList()
        val sorted = entries.sortedBy { it.second }
        var total = sorted.sumOf { it.third }
        val evict = ArrayList<File>()
        for ((file, _, size) in sorted) {
            if (total <= maxBytes) break
            evict += file
            total -= size
        }
        return evict
    }
}
