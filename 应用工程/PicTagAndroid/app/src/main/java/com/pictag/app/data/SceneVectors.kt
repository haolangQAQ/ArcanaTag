package com.pictag.app.data

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Up to four distinct frames. Each record is an LE timestamp followed by 768 normalized FP16s. */
internal class SceneVectors {
    private val samples = sortedMapOf<Long, FloatArray>()

    fun add(timeMs: Long, vector: FloatArray) {
        if (timeMs < 0 || vector.size != DIM || vector.any { !it.isFinite() }) return
        val unit = AiFeatureCodec.l2Normalize(vector)
        if (unit.none { it != 0f } || samples.values.any { dot(it, unit) >= 0.985f }) return
        samples[timeMs] = unit
        if (samples.size <= LIMIT) return
        // Preserve the first and last distinct frames. Evict the most redundant interior frame.
        val inner = samples.keys.drop(1).dropLast(1)
        val victim = inner.maxBy { time ->
            samples.filterKeys { it != time }.values.maxOf { dot(samples.getValue(time), it) }
        }
        samples.remove(victim)
    }

    fun encode(): ByteArray? {
        if (samples.isEmpty()) return null
        val buffer = ByteBuffer.allocate(4 + samples.size * RECORD).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(1)
        for ((time, vector) in samples) {
            buffer.putLong(time)
            buffer.put(AiFeatureCodec.encodeFloat16Vector(vector, normalizeFirst = false))
        }
        return buffer.array()
    }

    fun bestMatch(query: FloatArray): Pair<Long, Float>? {
        if (query.size != DIM) return null
        return samples.map { (time, vector) -> time to dot(query, vector) }.maxByOrNull { it.second }
    }

    companion object {
        private const val DIM = 768
        private const val LIMIT = 4
        private const val RECORD = 8 + DIM * 2
        const val MAX_BYTES = 4 + LIMIT * RECORD

        private fun dot(a: FloatArray, b: FloatArray): Float {
            var sum = 0f
            for (index in a.indices) sum += a[index] * b[index]
            return sum
        }

        fun decode(bytes: ByteArray?, durationMs: Long = 0): SceneVectors? {
            if (bytes == null || bytes.size !in (4 + RECORD)..MAX_BYTES || (bytes.size - 4) % RECORD != 0) return null
            val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (input.int != 1) return null
            val scenes = SceneVectors()
            var last = -1L
            val raw = ByteArray(DIM * 2)
            while (input.hasRemaining()) {
                val time = input.long
                if (time <= last || (durationMs > 0 && time > durationMs)) return null
                last = time
                input.get(raw)
                if (!AiFeatureCodec.validVector(raw, DIM)) return null
                val vector = AiFeatureCodec.decodeFloat16Vector(raw)
                if (dot(vector, vector) !in 0.98f..1.02f) return null
                scenes.samples[time] = AiFeatureCodec.l2Normalize(vector)
            }
            return scenes
        }
    }
}
