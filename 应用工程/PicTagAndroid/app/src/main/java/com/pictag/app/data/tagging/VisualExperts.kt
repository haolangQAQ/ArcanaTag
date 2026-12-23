package com.pictag.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.pictag.app.AppLogger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumMap

internal enum class VisualExpert(val file: String, val sha: String, val side: Int, val columns: Int) {
    WD("wd-convnext-tagger-v3-quint8.onnx", "1de64bf089c186a342a27c7a48c17390e5bed0bc4aed8ae0450f356c6af05bca", 448, 10861),
    STYLE("anime-classification-mobilenetv3.onnx", "ea8f4497b0e3ee86f43b6a6fd38884e25f960979a1debb5c4e1ee6a22e80d111", 384, 5),
    REAL("anime-real-resnet18-w8.onnx", "abc950f1bcdec120635bfbc1a2acb78f96a6d223af6ae7cd4e3a96a4e1f54da6", 224, 2),
    REVIEW("anime-rating-caformer-s36.onnx", "020d981e27abb1f62c3d987626633e1268a5b0bb8c0ca185bbc9f078a9dc7f60", 384, 3),
    VIDDEXA("viddexa-nsfw-mini.onnx", "a7414414111eef3441137a310c0fc6ea82aa4183e7b15543fe3abb91bc0dd9f0", 380, 5),
    MARQO("marqo_nsfw_384_q8.onnx", "916f610fd7f706f85669f020a2e2e2f22b1b14c86b23c544dadeb14be26ad850", 384, 2),
}

internal class WdVocabulary(csv: String) {
    private val names = csv.lineSequence().drop(1).filter { it.isNotBlank() }.map { row ->
        val tail = row.substringAfter(',').substringBeforeLast(',')
        val name = tail.substringBeforeLast(',').removeSurrounding("\"").replace("\"\"", "\"")
        if (tail.substringAfterLast(',') in setOf("0", "4")) name else ""
    }.toList()

    init {
        require(names.size == VisualExpert.WD.columns)
        require(csv.lineSequence().drop(1).take(4).map { it.split(',')[1] }.toList() ==
            listOf("general", "sensitive", "questionable", "explicit"))
        require(names[1553] == "nipple_tweak")
    }

    fun addEvidence(
        target: MutableMap<String, Float>, output: FloatArray, needed: Set<String>,
        crossCheck: Set<String> = emptySet(),
    ) {
        require(output.size == names.size)
        for (index in names.indices) {
            val name = names[index]
            if (name.isEmpty()) continue
            val value = output[index]
            if (value !in 0f..1f) continue
            val prior = target[name] ?: 0f
            if (name in crossCheck) {
                // Only compare columns actually emitted by both models. Suppressed columns use WD alone.
                val score = if (minOf(prior, value) < 0.10f) 0.62f * maxOf(prior, value)
                    else 0.45f * prior + 0.55f * value
                if (score >= 0.10f) target[name] = score else if (prior > 0f) target.remove(name)
            } else if (name in needed && value >= 0.10f && value > prior) {
                target[name] = value
            }
        }
    }
}

internal class VisualExperts(
    private val open: (VisualExpert) -> ManagedOrtSession,
    private val readVocabulary: () -> String,
) {
    private val sessions = EnumMap<VisualExpert, ManagedOrtSession>(VisualExpert::class.java)
    private val unavailable = mutableSetOf<VisualExpert>()
    private val vocabulary by lazy { WdVocabulary(readVocabulary()) }
    private val scratch = ThreadLocal<Input>()

    @Synchronized
    fun inFlight() = sessions.values.sumOf { it.inFlightCount() }

    @Synchronized
    fun release() {
        sessions.values.forEach { it.requestClose() }
        sessions.clear()
        unavailable.clear()
        scratch.get()?.recycle()
        scratch.remove()
    }

    @Synchronized
    private fun session(expert: VisualExpert): ManagedOrtSession? {
        if (expert in unavailable) return null
        return sessions.getOrPut(expert) { open(expert) }
    }

    private class Input {
        val pixels = IntArray(448 * 448)
        val values = FloatArray(pixels.size * 3)
        val buffer = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        // Reuse one scratch bitmap per side instead of allocating/recycling per model call.
        // Thread-local ownership: each worker thread has its own Input.
        private val squares = HashMap<Int, Bitmap>()

        fun prepare(image: Bitmap, expert: VisualExpert): LongArray {
            val side = expert.side
            val plane = side * side
            val square = squares.getOrPut(side) { Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888) }
            val canvas = Canvas(square)
            canvas.drawColor(Color.WHITE)
            val source = Rect(0, 0, image.width, image.height)
            val dest = RectF(0f, 0f, side.toFloat(), side.toFloat())
            if (expert == VisualExpert.WD) {
                val scale = side.toFloat() / maxOf(source.width(), source.height())
                dest.inset((side - source.width() * scale) / 2f, (side - source.height() * scale) / 2f)
            } else if (expert == VisualExpert.MARQO) {
                val edge = minOf(source.width(), source.height())
                val left = (source.width() - edge) / 2
                val top = (source.height() - edge) / 2
                source.set(left, top, left + edge, top + edge)
            }
            paint.isFilterBitmap = expert != VisualExpert.VIDDEXA
            canvas.drawBitmap(image, source, dest, paint)
            square.getPixels(pixels, 0, side, 0, 0, side, side)
            for (index in 0 until plane) {
                val color = pixels[index]
                val red = (color ushr 16 and 255).toFloat()
                val green = (color ushr 8 and 255).toFloat()
                val blue = (color and 255).toFloat()
                when (expert) {
                    VisualExpert.WD -> {
                        values[index * 3] = blue
                        values[index * 3 + 1] = green
                        values[index * 3 + 2] = red
                    }
                    VisualExpert.VIDDEXA -> {
                        values[index] = red
                        values[plane + index] = green
                        values[2 * plane + index] = blue
                    }
                    VisualExpert.REAL -> {
                        values[index] = (red / 255f - 0.485f) / 0.229f
                        values[plane + index] = (green / 255f - 0.456f) / 0.224f
                        values[2 * plane + index] = (blue / 255f - 0.406f) / 0.225f
                    }
                    else -> {
                        values[index] = red / 127.5f - 1f
                        values[plane + index] = green / 127.5f - 1f
                        values[2 * plane + index] = blue / 127.5f - 1f
                    }
                }
            }
            buffer.clear()
            buffer.put(values, 0, plane * 3)
            buffer.flip()
            return if (expert == VisualExpert.WD) longArrayOf(1, 448, 448, 3)
                else longArrayOf(1, 3, side.toLong(), side.toLong())
        }

        fun recycle() {
            squares.values.forEach { it.recycle() }
            squares.clear()
        }
    }

    internal data class ExplicitResult(
        val probability: Float?,
        val source: String,
        /** Raw model output (Viddexa 5-class or Marqo 2-class) for evidence/trace; never derived. */
        val raw: FloatArray? = null,
    )

    @Synchronized
    fun unavailableNames(): List<String> = unavailable.map { it.name }.sorted()

    private fun predict(image: Bitmap, expert: VisualExpert): FloatArray? {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("打标已取消")
        try {
            val slot = session(expert) ?: return null
            val input = scratch.get() ?: Input().also { scratch.set(it) }
            val shape = input.prepare(image, expert)
            return slot.useSession { session, name ->
                OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), input.buffer, shape).use { tensor ->
                    session.run(mapOf(name to tensor)).use { result ->
                        val output = (result.get(0) as OnnxTensor).floatBuffer
                        require(output.remaining() == expert.columns)
                        FloatArray(expert.columns).also { values ->
                            output.get(values)
                            require(values.all(Float::isFinite))
                            if (expert == VisualExpert.WD || expert == VisualExpert.STYLE) {
                                require(values.all { it in 0f..1f })
                            }
                        }
                    }
                }
            } ?: throw InterruptedException("识别会话已结束")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (cancelled: InterruptedException) {
            throw cancelled
        } catch (failure: Exception) {
            TaggingDiagnostics.record("expert_failed", TaggingSessionController.current(), expert.name + "/" + failure.javaClass.simpleName)
            // hotfix.15: missing/degraded model reasons go into the normal diagnostic log as well.
            AppLogger.w("VisualExperts", "event=expert_failed expert=${expert.name} reason=${failure.javaClass.simpleName}")
            if (expert == VisualExpert.WD) throw IllegalStateException("动作识别模型运行失败，已保留原标签", failure)
            synchronized(this) { unavailable.add(expert) }
            return null
        }
    }

    fun wd(image: Bitmap, scores: MutableMap<String, Float>?, needed: Set<String>, crossCheck: Set<String> = emptySet()): FloatArray {
        val full = requireNotNull(predict(image, VisualExpert.WD))
        if (scores != null) vocabulary.addEvidence(scores, full, needed, crossCheck)
        return full.copyOf(4)
    }

    fun realRaw(image: Bitmap) = predict(image, VisualExpert.REAL)
    fun real(image: Bitmap) = realRaw(image)?.let { BinaryRating.legacyProbability(floatArrayOf(it[1], it[0])) }
    fun styles(image: Bitmap) = predict(image, VisualExpert.STYLE)
    fun reviewRaw(image: Bitmap) = predict(image, VisualExpert.REVIEW)
    fun review(image: Bitmap) = reviewRaw(image)?.let(BinaryRating::illustration)
    fun explicit(image: Bitmap, trace: StringBuilder? = null): ExplicitResult {
        val out = predict(image, VisualExpert.VIDDEXA)
        val score = RoutedRating.explicitProbability(out)
        if (score != null) {
            trace?.append(", Viddexa=")?.append(out.contentToString())
            return ExplicitResult(score, "viddexa", out)
        }
        // Older runtimes can reject a provider operation. Use a stricter fallback for legacy NSFW scores.
        val fallbackOut = predict(image, VisualExpert.MARQO)
        val fallback = fallbackOut?.let(BinaryRating::legacyProbability)
        trace?.append(", Marqo 降级=")?.append(fallback)
        if (fallback != null && marqoFallbackLogged.compareAndSet(false, true)) {
            AppLogger.w("VisualExperts", "event=rating_fallback from=viddexa to=marqo")
            TaggingDiagnostics.workerEvent("rating_fallback", "viddexa_to_marqo")
        }
        return ExplicitResult(
            fallback?.let { if (it < 0.80f) it * 0.35f else it },
            if (fallback != null) "marqo" else "none",
            fallbackOut,
        )
    }

    private val marqoFallbackLogged = java.util.concurrent.atomic.AtomicBoolean(false)
}
