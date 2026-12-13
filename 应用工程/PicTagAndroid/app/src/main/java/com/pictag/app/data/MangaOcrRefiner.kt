package com.pictag.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.pictag.app.AppLogger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * 外置 **manga-ocr 精修器**（日漫竖排专精，Apache-2.0，权重不进 APK）。
 *
 * 定位：**精修，不是主引擎**。
 * - 主引擎仍是 ML Kit Japanese（零体积、离线、已调通）；
 * - 只有当用户把 `aux_ocr_manga_int8_encoder.onnx` / `..._decoder.onnx` / `manga_ocr_vocab.txt`
 *   推到 `files/models/` 后，才在「小而有把握」的块上做二次解码；
 * - 未安装 / 加载失败 / 解码失败 / 结果不可信 → 一律返回 `null`，调用方保留 ML Kit 结果。
 *
 * 模型契约（`kha-white/manga-ocr`，VisionEncoderDecoder：ViT + BERT decoder）：
 * - 输入 224×224 RGB，按 `preprocessor_config.json` 的 `image_mean` / `image_std` 归一化；
 * - encoder 输出 `last_hidden_state`（形状约 `[1, 577, 1024]`）；
 * - decoder 自回归：起始 `[CLS]`，每步喂 `input_ids` + `encoder_hidden_states`，
 *   取最后位置 argmax，遇 `[SEP]` 停止，上限 [MAX_STEPS] 步；
 * - **不做 KV-cache 假设**：每一步都全量重跑 decoder（慢但正确），
 *   并用 [MAX_STEPS] + 每步取消检查把最坏耗时钉住。
 *
 * 许可：manga-ocr 为 Apache-2.0，ONNX 由本仓库离线导出；见 `THIRD_PARTY_LICENSES.md`。
 */
object MangaOcrRefiner {

    private const val TAG = "MangaOcr"

    const val ENCODER_FILE = "aux_ocr_manga_int8_encoder.onnx"
    const val DECODER_FILE = "aux_ocr_manga_int8_decoder.onnx"
    const val VOCAB_FILE = "manga_ocr_vocab.txt"
    const val PREPROCESS_FILE = "manga_ocr_preprocessor_config.json"

    /** 体积下限：`adb push` 中断留下的半截文件必须判「未安装」，不能硬加载。 */
    const val MIN_ENCODER_BYTES = 80L * 1024 * 1024
    const val MIN_DECODER_BYTES = 40L * 1024 * 1024

    /** 模型输入边长。 */
    const val INPUT_SIZE = 224

    /** 自回归步数上限（防「无 KV-cache + 病态输出」把 UI 拖死）。 */
    const val MAX_STEPS = 96

    // ── 准入门槛：只精修「小而有把握」的块 ────────────────────────────
    /** 单行最多字数。 */
    const val MAX_SINGLE_LINE_CHARS = 20
    /** 最多行数。 */
    const val MAX_LINES = 8
    /** 整块最多字数。 */
    const val MAX_BLOCK_CHARS = 96

    private const val CLS_TOKEN = "[CLS]"
    private const val SEP_TOKEN = "[SEP]"

    /** 未提供 preprocessor 配置时的中性默认（0.5/0.5 等价于 (x/255 - 0.5) * 2）。 */
    private val DEFAULT_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
    private val DEFAULT_STD = floatArrayOf(0.5f, 0.5f, 0.5f)

    /** 与 [MangaGgufTranslator] 同目录：`/sdcard/Android/data/<pkg>/files/models/`。 */
    fun modelDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "models")

    fun encoderFile(context: Context): File = File(modelDir(context), ENCODER_FILE)

    fun decoderFile(context: Context): File = File(modelDir(context), DECODER_FILE)

    fun vocabFile(context: Context): File = File(modelDir(context), VOCAB_FILE)

    /** 三个文件都在且体积达标才算装好。 */
    fun isInstalled(context: Context): Boolean =
        isBigEnough(encoderFile(context), MIN_ENCODER_BYTES) &&
            isBigEnough(decoderFile(context), MIN_DECODER_BYTES) &&
            vocabFile(context).let { it.isFile && it.length() > 1024 }

    /** 设置页/诊断页文案，措辞与 GGUF 侧保持一致。 */
    fun statusLabel(context: Context): String = when {
        isInstalled(context) -> MangaGgufTranslator.State.READY.label
        else -> MangaGgufTranslator.State.MISSING.label
    }

    private fun isBigEnough(file: File, minBytes: Long): Boolean =
        file.isFile && file.length() >= minBytes

    // ── 准入门槛（纯函数，可单测） ─────────────────────────────────────

    /**
     * 是否值得送进精修器。
     *
     * 精修器只在「短、少行、总量小」的气泡上可靠；整栏旁白交回 ML Kit，
     * 避免 96 步自回归把一张图拖成几秒。
     */
    fun shouldAttempt(baseText: String): Boolean {
        val text = baseText.trim()
        if (text.isEmpty()) return false
        if (text.length > MAX_BLOCK_CHARS) return false
        val lines = text.split('\n').filter { it.isNotBlank() }
        if (lines.size > MAX_LINES) return false
        if (lines.any { it.trim().length > MAX_SINGLE_LINE_CHARS }) return false
        // 至少要有一个假名/汉字/字母，纯符号没必要精修
        return MangaOcrNoiseFilter.hasContent(text)
    }

    /** 裁剪框：外扩 [pad] 像素并夹在图像内。 */
    fun cropRectFor(box: Rect, width: Int, height: Int, pad: Int = 4): Rect {
        val left = (box.left - pad).coerceIn(0, (width - 1).coerceAtLeast(0))
        val top = (box.top - pad).coerceIn(0, (height - 1).coerceAtLeast(0))
        val right = (box.right + pad).coerceIn(left + 1, width.coerceAtLeast(1))
        val bottom = (box.bottom + pad).coerceIn(top + 1, height.coerceAtLeast(1))
        return Rect(left, top, right, bottom)
    }

    /** `preprocessor_config.json` 里真正影响数值的字段。 */
    data class PreprocessConfig(
        val mean: FloatArray,
        val std: FloatArray,
        val size: Int,
    ) {
        override fun equals(other: Any?): Boolean =
            other is PreprocessConfig && mean.contentEquals(other.mean) &&
                std.contentEquals(other.std) && size == other.size

        override fun hashCode(): Int = 31 * mean.contentHashCode() + std.contentHashCode() + size
    }

    /**
     * 解析 preprocessor 配置。
     *
     * **不照抄 ImageNet 默认值**：读不到配置就退到 0.5/0.5 中性归一化，
     * 而不是用一组来源不明的均值把像素整体偏色。
     */
    fun parsePreprocessConfig(raw: String?): PreprocessConfig {
        if (raw.isNullOrBlank()) return PreprocessConfig(DEFAULT_MEAN, DEFAULT_STD, INPUT_SIZE)
        return runCatching {
            val obj = JSONObject(raw)
            val mean = obj.optJSONArray("image_mean")?.let { arr ->
                FloatArray(arr.length()) { arr.optDouble(it, 0.5).toFloat() }
            }?.takeIf { it.size == 3 } ?: DEFAULT_MEAN
            val std = obj.optJSONArray("image_std")?.let { arr ->
                FloatArray(arr.length()) { arr.optDouble(it, 0.5).toFloat() }
            }?.takeIf { it.size == 3 && it.all { v -> v > 0.01f } } ?: DEFAULT_STD
            val size = obj.optJSONObject("size")?.optInt("height", INPUT_SIZE)
                ?: obj.optInt("size", INPUT_SIZE)
            PreprocessConfig(mean, std, if (size in 64..1024) size else INPUT_SIZE)
        }.getOrDefault(PreprocessConfig(DEFAULT_MEAN, DEFAULT_STD, INPUT_SIZE))
    }

    /**
     * 把位图转成 NCHW 归一化张量。
     *
     * @param pixels 按行主序的 ARGB 像素（长度 = size × size）
     */
    fun normalizeToTensor(
        pixels: IntArray,
        size: Int,
        mean: FloatArray,
        std: FloatArray,
    ): FloatArray {
        val plane = size * size
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF) / 255f
            val g = ((px shr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            out[i] = (r - mean[0]) / std[0]
            out[plane + i] = (g - mean[1]) / std[1]
            out[2 * plane + i] = (b - mean[2]) / std[2]
        }
        return out
    }

    /**
     * BERT 词表 id → 文本（纯函数）。
     *
     * - 跳过 `[CLS]` `[SEP]` `[PAD]` `[UNK]` `[MASK]`；
     * - `##xx` 表示接在上一个 token 后面，不加空格；
     * - 中日文字符之间不保留空格（BERT 词表会给每个汉字单独空格）。
     */
    fun decodeTokenIds(ids: List<Int>, vocab: List<String>): String {
        val sb = StringBuilder()
        for (id in ids) {
            val token = vocab.getOrNull(id) ?: continue
            if (token.isEmpty() || token in SPECIAL_TOKENS) continue
            if (token.startsWith("##")) {
                sb.append(token.removePrefix("##"))
                continue
            }
            if (sb.isNotEmpty() && !needsNoSpaceBefore(sb.last(), token.first())) sb.append(' ')
            sb.append(token)
        }
        return stripCjkSpaces(sb.toString()).trim()
    }

    private val SPECIAL_TOKENS = setOf(
        CLS_TOKEN, SEP_TOKEN, "[PAD]", "[UNK]", "[MASK]",
    )

    /** 中日文字符与标点之间不需要空格。 */
    private fun needsNoSpaceBefore(prev: Char, next: Char): Boolean =
        isCjkLike(prev) || isCjkLike(next) || prev == ' '

    private fun isCjkLike(ch: Char): Boolean =
        MangaOcrNoiseFilter.isKana(ch) || ch in '\u4E00'..'\u9FFF' || ch in '\u3000'..'\u303F' ||
            ch in '\uFF00'..'\uFFEF'

    /** 去掉夹在两个中日文字符之间的空格。 */
    private fun stripCjkSpaces(text: String): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            val ch = text[i]
            if (ch == ' ') {
                val prev = sb.lastOrNull()
                val next = text.getOrNull(i + 1)
                if (prev != null && next != null && isCjkLike(prev) && isCjkLike(next)) continue
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    // ── 会话管理 ───────────────────────────────────────────────────────

    private class Sessions(
        val encoder: OrtSession,
        val decoder: OrtSession,
        val vocab: List<String>,
        val config: PreprocessConfig,
        val clsId: Int,
        val sepId: Int,
    ) {
        fun close() {
            runCatching { encoder.close() }
            runCatching { decoder.close() }
        }
    }

    private val lock = Mutex()

    @Volatile
    private var sessions: Sessions? = null

    @Volatile
    private var loading: Boolean = false

    private fun closeSessions() {
        sessions?.close()
        sessions = null
    }

    private suspend fun obtainSessions(context: Context): Sessions? {
        sessions?.let { return it }
        return lock.withLock {
            sessions?.let { return@withLock it }
            loading = true
            try {
                loadSessions(context)
            } catch (t: Throwable) {
                AppLogger.w(TAG, "manga-ocr 加载失败，保持 ML Kit 结果: ${t.message}")
                closeSessions()
                null
            } finally {
                loading = false
            }
        }
    }

    private fun loadSessions(context: Context): Sessions? {
        if (!isInstalled(context)) return null
        val vocab = readVocab(vocabFile(context)) ?: return null
        val clsId = vocab.indexOf(CLS_TOKEN)
        val sepId = vocab.indexOf(SEP_TOKEN)
        if (clsId < 0 || sepId < 0) return null
        val config = runCatching {
            parsePreprocessConfig(
                File(modelDir(context), PREPROCESS_FILE).takeIf { it.isFile }?.readText(),
            )
        }.getOrDefault(PreprocessConfig(DEFAULT_MEAN, DEFAULT_STD, INPUT_SIZE))

        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
        }
        return try {
            val encoder = env.createSession(encoderFile(context).absolutePath, opts)
            val decoder = env.createSession(decoderFile(context).absolutePath, opts)
            Sessions(encoder, decoder, vocab, config, clsId, sepId)
        } finally {
            opts.close()
        }
    }

    private fun readVocab(file: File): List<String>? = runCatching {
        val lines = file.readLines()
        if (lines.size < 1000) null else lines
    }.getOrNull()

    /** 释放会话（内存紧张 / 设置页「释放模型」）。 */
    fun release() {
        closeSessions()
    }

    // ── 精修主入口 ─────────────────────────────────────────────────────

    /**
     * 精修一个气泡块。
     *
     * @return 精修后的文本；`null` = 不可用 / 失败 / 结果不可信，调用方**必须**保留 [baseText]。
     */
    suspend fun refine(
        context: Context,
        bitmap: Bitmap,
        box: Rect,
        baseText: String,
    ): String? {
        if (!shouldAttempt(baseText)) return null
        if (bitmap.isRecycled) return null
        return withContext(Dispatchers.Default) {
            runCatching { runRefine(context, bitmap, box, baseText) }
                .onFailure { AppLogger.w(TAG, "精修失败，保留原识别: ${it.message}") }
                .getOrNull()
        }
    }

    private suspend fun runRefine(
        context: Context,
        bitmap: Bitmap,
        box: Rect,
        baseText: String,
    ): String? {
        val s = obtainSessions(context) ?: return null
        val rect = cropRectFor(box, bitmap.width, bitmap.height)
        if (rect.width() < 8 || rect.height() < 8) return null

        val crop = Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width(), rect.height())
        val scaled = Bitmap.createScaledBitmap(crop, s.config.size, s.config.size, true)
        val pixels = IntArray(s.config.size * s.config.size)
        scaled.getPixels(pixels, 0, s.config.size, 0, 0, s.config.size, s.config.size)
        // 只在「确实是新建的位图」上回收：Android 对整图/同尺寸请求可能直接返回入参实例，
        // 那样回收会连带销毁调用方的位图（看图页正在显示的那张）。
        if (scaled !== crop && scaled !== bitmap) scaled.recycle()
        if (crop !== bitmap) crop.recycle()

        val input = normalizeToTensor(pixels, s.config.size, s.config.mean, s.config.std)
        val env = OrtEnvironment.getEnvironment()

        val encoderInputName = s.encoder.inputNames.firstOrNull { it.contains("pixel", true) }
            ?: s.encoder.inputNames.firstOrNull()
            ?: return null

        val hidden = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(input),
            longArrayOf(1, 3, s.config.size.toLong(), s.config.size.toLong()),
        ).use { tensor ->
            s.encoder.run(mapOf(encoderInputName to tensor)).use { out ->
                val idx = s.encoder.outputNames.indexOfFirst { it.contains("last_hidden", true) }
                    .takeIf { it >= 0 } ?: 0
                val tensorOut = out.get(idx) as? OnnxTensor ?: return@use null
                val info = tensorOut.info as? ai.onnxruntime.TensorInfo ?: return@use null
                val shape = info.shape
                if (shape.size < 3) return@use null
                val seq = shape[shape.size - 2].toInt()
                val dim = shape[shape.size - 1].toInt()
                if (seq <= 0 || dim <= 0) return@use null
                val buffer = tensorOut.floatBuffer
                buffer.rewind()
                if (buffer.remaining() < seq * dim) return@use null
                val flat = FloatArray(seq * dim)
                buffer.get(flat)
                Pair(seq, Pair(dim, flat))
            }
        } ?: return null

        val seqLen = hidden.first
        val hiddenDim = hidden.second.first
        val flat = hidden.second.second

        val hiddenTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(flat),
            longArrayOf(1, seqLen.toLong(), hiddenDim.toLong()),
        )
        try {
            return decode(s, hiddenTensor, seqLen, baseText)
        } finally {
            runCatching { hiddenTensor.close() }
        }
    }

    /** 自回归解码（无 KV-cache：每步全量重跑，慢但契约简单）。 */
    private suspend fun decode(
        s: Sessions,
        hiddenTensor: OnnxTensor,
        encoderSeqLen: Int,
        baseText: String,
    ): String? {
        val env = OrtEnvironment.getEnvironment()
        val ids = ArrayList<Long>(MAX_STEPS).apply { add(s.clsId.toLong()) }
        val generated = ArrayList<Int>(MAX_STEPS)

        for (step in 0 until MAX_STEPS) {
            // 用户翻页/关闭时立刻放弃（每一步都查，最坏只浪费一步算力）
            currentCoroutineContext().ensureActive()

            val inputs = HashMap<String, OnnxTensor>(4)
            var idTensor: OnnxTensor? = null
            var maskTensor: OnnxTensor? = null
            try {
                val idArray = ids.toLongArray()
                for (name in s.decoder.inputNames) {
                    when {
                        name.contains("input_ids", true) -> {
                            val t = OnnxTensor.createTensor(
                                env,
                                LongBuffer.wrap(idArray),
                                longArrayOf(1, idArray.size.toLong()),
                            )
                            idTensor = t
                            inputs[name] = t
                        }
                        name.contains("encoder_hidden", true) ||
                            name.contains("encoder_output", true) -> {
                            inputs[name] = hiddenTensor
                        }
                        name.contains("attention_mask", true) -> {
                            val mask = LongArray(encoderSeqLen) { 1L }
                            val t = OnnxTensor.createTensor(
                                env,
                                LongBuffer.wrap(mask),
                                longArrayOf(1, mask.size.toLong()),
                            )
                            maskTensor = t
                            inputs[name] = t
                        }
                        else -> {
                            // 未知必需输入：契约不匹配，直接放弃精修
                            AppLogger.w(TAG, "decoder 未知输入 $name，跳过精修")
                            return null
                        }
                    }
                }
                if (idTensor == null) return null

                val nextId = s.decoder.run(inputs).use { out ->
                    val logits = out.get(0) as? OnnxTensor ?: return@use null
                    argmaxLastStep(logits)
                } ?: return null

                if (nextId == s.sepId) break
                ids.add(nextId.toLong())
                generated.add(nextId)
            } finally {
                runCatching { idTensor?.close() }
                runCatching { maskTensor?.close() }
            }
        }

        if (generated.isEmpty()) return null
        val text = MangaOcrNoiseFilter.clean(decodeTokenIds(generated, s.vocab))
        if (!isPlausible(text, baseText)) return null
        return text
    }

    /** 取 `[1, seq, vocab]` 最后一行的 argmax。 */
    private fun argmaxLastStep(logits: OnnxTensor): Int? {
        val info = logits.info as? ai.onnxruntime.TensorInfo ?: return null
        val shape = info.shape
        if (shape.size < 3) return null
        val seq = shape[shape.size - 2].toInt()
        val vocab = shape[shape.size - 1].toInt()
        if (seq <= 0 || vocab <= 0) return null
        val buffer = logits.floatBuffer
        buffer.rewind()
        val offset = (seq - 1) * vocab
        if (buffer.limit() < offset + vocab) return null
        var best = 0
        var bestScore = Float.NEGATIVE_INFINITY
        for (i in 0 until vocab) {
            val v = buffer.get(offset + i)
            if (v > bestScore) {
                bestScore = v
                best = i
            }
        }
        return best
    }

    /**
     * 结果可信度闸门：**宁可不用，也不要用错的**。
     *
     * - 精修结果与 ML Kit 结果长度差超过 2.5 倍 → 判为幻觉；
     * - 内容字符占比 < 50% → 判为乱码；
     * - 完全没有任何假名/汉字 → 说明 decoder 跑飞了。
     */
    fun isPlausible(refined: String, baseText: String): Boolean {
        val text = refined.trim()
        if (text.isEmpty()) return false
        val base = baseText.trim().length.coerceAtLeast(1)
        val ratio = text.length.toFloat() / base
        if (ratio < 0.34f || ratio > 2.5f) return false
        val content = text.count { ch ->
            MangaOcrNoiseFilter.isKana(ch) || ch in '\u4E00'..'\u9FFF' || ch.isLetterOrDigit()
        }
        if (content.toFloat() / text.length < 0.5f) return false
        return text.any { MangaOcrNoiseFilter.isKana(it) || it in '\u4E00'..'\u9FFF' }
    }
}
