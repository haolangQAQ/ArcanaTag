package com.pictag.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.pictag.app.AppLogger
import org.json.JSONArray
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * 漫画三语气泡 OCR（Apache-2.0，`genshiai-daichi/baberu-ocr` v1.2 INT4+INT8 ONNX）。
 *
 * 严格对齐官方 `onnx_infer.py`：
 * - 图像预处理：224×224 RGB，ImageNet mean/std 归一化；
 * - 三段式 ONNX：`vision_int4.onnx` -> `decoder_prefill_int8.onnx` -> `decoder_step_int8.onnx`（6 层 KV-cache）；
 * - 解码防失控：`repetition_penalty = 1.2f`、`max_content_run = 12`、`max_symbol_run = 16`。
 */
object BaberuOcrEngine {

    private const val TAG = "BaberuOcr"
    private const val DIR = "baberu_ocr"
    const val VISION_ASSET = "models/$DIR/vision_int4.onnx"
    const val PREFILL_ASSET = "models/$DIR/decoder_prefill_int8.onnx"
    const val STEP_ASSET = "models/$DIR/decoder_step_int8.onnx"
    const val VOCAB_ASSET = "models/$DIR/vocab.json"

    private const val INPUT_SIZE = 224
    private const val BOS_ID = 1
    private const val EOS_ID = 2
    private const val NUM_LAYERS = 6
    private const val REPETITION_PENALTY = 1.2f
    private const val MAX_CONTENT_RUN = 12
    private const val MAX_SYMBOL_RUN = 16

    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    private val lock = Any()
    @Volatile
    private var visionSession: OrtSession? = null
    @Volatile
    private var prefillSession: OrtSession? = null
    @Volatile
    private var stepSession: OrtSession? = null
    @Volatile
    private var vocab: Array<String>? = null
    @Volatile
    private var contentIds: BooleanArray? = null

    fun isAvailable(context: Context): Boolean =
        runCatching {
            context.assets.open(VISION_ASSET).close()
            context.assets.open(VOCAB_ASSET).close()
            true
        }.getOrDefault(false)

    private fun ensureVocab(context: Context): Pair<Array<String>, BooleanArray> {
        val v = vocab
        val c = contentIds
        if (v != null && c != null) return v to c
        synchronized(lock) {
            val v2 = vocab
            val c2 = contentIds
            if (v2 != null && c2 != null) return v2 to c2
            val raw = context.assets.open(VOCAB_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(raw)
            val id2ch = Array(arr.length() + 4) { "" }
            val isContent = BooleanArray(arr.length() + 4)
            for (i in 0 until arr.length()) {
                val ch = arr.optString(i, "")
                id2ch[i + 4] = ch
                if (ch.length == 1 && ch !in listOf("ー", "ｰ", "〜", "~")) {
                    val cat = Character.getType(ch[0])
                    if (cat == Character.UPPERCASE_LETTER.toInt() ||
                        cat == Character.LOWERCASE_LETTER.toInt() ||
                        cat == Character.TITLECASE_LETTER.toInt() ||
                        cat == Character.MODIFIER_LETTER.toInt() ||
                        cat == Character.OTHER_LETTER.toInt() ||
                        cat == Character.DECIMAL_DIGIT_NUMBER.toInt() ||
                        cat == Character.LETTER_NUMBER.toInt() ||
                        cat == Character.OTHER_NUMBER.toInt()
                    ) {
                        isContent[i + 4] = true
                    }
                }
            }
            vocab = id2ch
            contentIds = isContent
            return id2ch to isContent
        }
    }

    private fun ensureAssetFile(context: Context, assetPath: String): String {
        val outFile = java.io.File(context.filesDir, "ort_cache/$assetPath")
        if (outFile.isFile && outFile.length() > 0L) return outFile.absolutePath
        outFile.parentFile?.mkdirs()
        val tmp = java.io.File(outFile.parentFile, "${outFile.name}.tmp")
        context.assets.open(assetPath).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (outFile.exists()) outFile.delete()
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            tmp.delete()
        }
        return outFile.absolutePath
    }

    private fun ensureSessions(context: Context): Triple<OrtSession, OrtSession, OrtSession> {
        val vs = visionSession
        val ps = prefillSession
        val ss = stepSession
        if (vs != null && ps != null && ss != null) return Triple(vs, ps, ss)
        synchronized(lock) {
            val vs2 = visionSession
            val ps2 = prefillSession
            val ss2 = stepSession
            if (vs2 != null && ps2 != null && ss2 != null) return Triple(vs2, ps2, ss2)
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            }
            val vNew = env.createSession(ensureAssetFile(context, VISION_ASSET), opts)
            val pNew = env.createSession(ensureAssetFile(context, PREFILL_ASSET), opts)
            val sNew = env.createSession(ensureAssetFile(context, STEP_ASSET), opts)
            visionSession = vNew
            prefillSession = pNew
            stepSession = sNew
            return Triple(vNew, pNew, sNew)
        }
    }

    fun release() {
        synchronized(lock) {
            runCatching { visionSession?.close() }
            runCatching { prefillSession?.close() }
            runCatching { stepSession?.close() }
            visionSession = null
            prefillSession = null
            stepSession = null
        }
    }

    fun recognizeCrop(
        context: Context,
        bitmap: Bitmap,
        box: Rect,
        maxNewTokens: Int = 256,
    ): String {
        val padX = (box.width() * 0.06f).toInt().coerceIn(3, 12)
        val padY = (box.height() * 0.06f).toInt().coerceIn(3, 12)
        val x0 = (box.left - padX).coerceIn(0, max(0, bitmap.width - 1))
        val y0 = (box.top - padY).coerceIn(0, max(0, bitmap.height - 1))
        val x1 = (box.right + padX).coerceIn(x0 + 1, max(1, bitmap.width))
        val y1 = (box.bottom + padY).coerceIn(y0 + 1, max(1, bitmap.height))
        if (x1 - x0 < 4 || y1 - y0 < 4) return ""
        val crop = Bitmap.createBitmap(bitmap, x0, y0, x1 - x0, y1 - y0)
        return try {
            recognizeBitmap(context, crop, maxNewTokens)
        } finally {
            if (crop !== bitmap) crop.recycle()
        }
    }

    fun recognizeBitmap(
        context: Context,
        crop: Bitmap,
        maxNewTokens: Int = 256,
    ): String {
        val (id2ch, isContent) = ensureVocab(context)
        val (visSess, preSess, stepSess) = ensureSessions(context)
        val env = OrtEnvironment.getEnvironment()

        val chw = preprocess(crop)
        val pixTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(chw),
            longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()),
        )
        var visEmbedsTensor: OnnxTensor? = null
        var bosTensor: OnnxTensor? = null
        var presentTensors: Array<OnnxTensor>? = null
        try {
            val visFlat: FloatArray
            val visTokens: Int
            val visDim: Int
            visSess.run(mapOf("pixel_values" to pixTensor)).use { visOut ->
                @Suppress("UNCHECKED_CAST")
                val vArr = visOut[0].value as Array<Array<FloatArray>>
                visTokens = vArr[0].size
                visDim = vArr[0][0].size
                visFlat = FloatArray(visTokens * visDim)
                for (t in 0 until visTokens) {
                    System.arraycopy(vArr[0][t], 0, visFlat, t * visDim, visDim)
                }
            }
            visEmbedsTensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(visFlat),
                longArrayOf(1L, visTokens.toLong(), visDim.toLong()),
            )
            bosTensor = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(longArrayOf(BOS_ID.toLong())),
                longArrayOf(1L, 1L),
            )

            var logits: FloatArray
            preSess.run(mapOf("vision_embeds" to visEmbedsTensor, "input_ids" to bosTensor)).use { preOut ->
                @Suppress("UNCHECKED_CAST")
                val lArr = preOut[0].value as Array<Array<FloatArray>>
                logits = lArr[0][lArr[0].size - 1].copyOf()
                presentTensors = extractPresentKVs(env, preOut)
            }

            val seq = ArrayList<Int>(maxNewTokens + 1).apply { add(BOS_ID) }
            val toks = ArrayList<Int>(maxNewTokens)
            var pos = (visTokens + 1).toLong()

            for (step in 0 until maxNewTokens) {
                val seen = seq.toHashSet()
                for (tid in seen) {
                    if (tid in logits.indices) {
                        val s = logits[tid]
                        logits[tid] = if (s < 0f) s * REPETITION_PENALTY else s / REPETITION_PENALTY
                    }
                }
                val last = if (toks.isNotEmpty()) toks[toks.size - 1] else 0
                val cap = when {
                    last in isContent.indices && isContent[last] -> MAX_CONTENT_RUN
                    last > 3 -> MAX_SYMBOL_RUN
                    else -> 0
                }
                if (cap > 0) {
                    var run = 0
                    for (k in toks.size - 1 downTo 0) {
                        if (toks[k] == last) run++ else break
                    }
                    if (run >= cap && last in logits.indices) {
                        logits[last] = Float.NEGATIVE_INFINITY
                    }
                }
                var nxt = 0
                var bestVal = Float.NEGATIVE_INFINITY
                for (i in logits.indices) {
                    if (logits[i] > bestVal) {
                        bestVal = logits[i]
                        nxt = i
                    }
                }
                if (nxt == EOS_ID) break
                toks.add(nxt)
                seq.add(nxt)
                if (toks.size >= maxNewTokens) break

                val idT = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(nxt.toLong())), longArrayOf(1L, 1L))
                val posT = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(pos)), longArrayOf(1L, 1L))
                val feed = HashMap<String, OnnxTensor>(14).apply {
                    put("input_ids", idT)
                    put("position_ids", posT)
                    val curKv = presentTensors!!
                    for (i in 0 until NUM_LAYERS) {
                        put("past_k$i", curKv[i])
                        put("past_v$i", curKv[NUM_LAYERS + i])
                    }
                }
                try {
                    stepSess.run(feed).use { stepOut ->
                        @Suppress("UNCHECKED_CAST")
                        val lArr = stepOut[0].value as Array<Array<FloatArray>>
                        logits = lArr[0][0].copyOf()
                        val nextKv = extractPresentKVs(env, stepOut)
                        presentTensors?.forEach { runCatching { it.close() } }
                        presentTensors = nextKv
                    }
                } finally {
                    runCatching { idT.close() }
                    runCatching { posT.close() }
                }
                pos++
            }
            val sb = StringBuilder()
            for (tid in toks) {
                if (tid in 4 until id2ch.size) sb.append(id2ch[tid])
            }
            return sb.toString().trim()
        } catch (e: Throwable) {
            AppLogger.w(TAG, "Baberu OCR 推理失败: ${e.message}")
            return ""
        } finally {
            runCatching { pixTensor.close() }
            runCatching { visEmbedsTensor?.close() }
            runCatching { bosTensor?.close() }
            presentTensors?.forEach { runCatching { it.close() } }
        }
    }

    private fun extractPresentKVs(env: OrtEnvironment, res: OrtSession.Result): Array<OnnxTensor> {
        return Array(NUM_LAYERS * 2) { idx ->
            @Suppress("UNCHECKED_CAST")
            val arr = res[idx + 1].value as Array<Array<Array<FloatArray>>>
            val b = arr.size
            val h = arr[0].size
            val s = arr[0][0].size
            val d = arr[0][0][0].size
            val flat = FloatArray(b * h * s * d)
            var p = 0
            for (bi in 0 until b) {
                for (hi in 0 until h) {
                    for (si in 0 until s) {
                        System.arraycopy(arr[bi][hi][si], 0, flat, p, d)
                        p += d
                    }
                }
            }
            OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(flat),
                longArrayOf(b.toLong(), h.toLong(), s.toLong(), d.toLong()),
            )
        }
    }

    internal fun preprocess(crop: Bitmap): FloatArray {
        val soft = if (crop.config == Bitmap.Config.HARDWARE) {
            crop.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            crop
        }
        val scaled = if (soft.width == INPUT_SIZE && soft.height == INPUT_SIZE) {
            soft
        } else {
            Bitmap.createScaledBitmap(soft, INPUT_SIZE, INPUT_SIZE, true)
        }
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        if (scaled !== soft) scaled.recycle()
        if (soft !== crop) soft.recycle()
        val plane = INPUT_SIZE * INPUT_SIZE
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val px = pixels[i]
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            out[i] = (r - MEAN[0]) / STD[0]
            out[plane + i] = (g - MEAN[1]) / STD[1]
            out[plane * 2 + i] = (b - MEAN[2]) / STD[2]
        }
        return out
    }
}
