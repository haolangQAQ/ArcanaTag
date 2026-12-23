package com.pictag.app.data

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** A checkpoint keeps the full representative output and the compact scene vectors in encrypted Room. */
internal class VideoCheckpoint(
    val nextFrame: Int,
    val sampledMs: List<Long>,
    val framesSeen: Int,
    val positiveTimesUs: List<Long>,
    val ratingAvailable: Boolean,
    val usedHigh: Boolean,
    val signature: IntArray?,
    val hits: Map<String, Int>,
    val evidence: Map<String, TimedConcept>,
    val bestFrameUs: Long,
    val bestEnergy: Float,
    val bestHeads: StudentHeads?,
    val countSamples: List<TimedConcept> = emptyList(),
    val frameTimes: List<Long> = emptyList(),
    val sceneVectors: ByteArray? = null,
    val ratingPeak: Float = 0f,
    val previousSignatures: List<IntArray> = emptyList(),
) {
    fun encode(engine: String, duration: Long, count: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeUTF(engine)
            out.writeLong(duration)
            out.writeInt(count)
            out.writeInt(sceneVectors?.size ?: 0)
            sceneVectors?.let { out.write(it) }
            out.writeInt(frameTimes.size)
            frameTimes.forEach(out::writeLong)
            out.writeInt(countSamples.size)
            for (hit in countSamples) {
                out.writeUTF(hit.id)
                out.writeLong(hit.timeMs)
                out.writeFloat(hit.score)
            }
            out.writeInt(nextFrame)
            out.writeInt(sampledMs.size)
            sampledMs.forEach(out::writeLong)
            out.writeInt(framesSeen)
            out.writeInt(positiveTimesUs.size)
            positiveTimesUs.forEach(out::writeLong)
            out.writeFloat(ratingPeak)
            out.writeBoolean(ratingAvailable)
            out.writeBoolean(usedHigh)
            out.writeInt(signature?.size ?: 0)
            signature?.forEach(out::writeInt)
            // Earlier 8x8 luma signatures let resumed probes reject non-adjacent repeats.
            require(previousSignatures.size <= minOf(framesSeen, MAX_PREVIOUS))
            out.writeInt(previousSignatures.size)
            for (prior in previousSignatures) {
                require(prior.size == 64)
                prior.forEach(out::writeByte)
            }
            out.writeInt(evidence.size)
            for ((id, hit) in evidence) {
                out.writeUTF(id)
                out.writeInt(hits.getValue(id))
                out.writeLong(hit.timeMs)
                out.writeFloat(hit.score)
            }
            out.writeLong(bestFrameUs)
            out.writeFloat(bestEnergy)
            out.writeBoolean(bestHeads != null)
            if (bestHeads != null) {
                out.writeFloat(bestHeads.aesthetic)
                for (values in listOf(bestHeads.probs, bestHeads.jtp, bestHeads.semantic, bestHeads.visual)) {
                    out.writeInt(values.size)
                    values.forEach(out::writeFloat)
                }
            }
        }
        return bytes.toByteArray()
    }

    companion object {
        private const val VERSION = 5
        private const val MAX_PREVIOUS = 32
        const val LONG_VIDEO_MS = 300_000L
        const val SEGMENT_FRAMES = 3

        fun decode(bytes: ByteArray?, engine: String, duration: Long, count: Int): VideoCheckpoint? {
            if (bytes == null || bytes.isEmpty()) return null
            return try {
                DataInputStream(bytes.inputStream()).use { input ->
                    fun length(max: Int): Int = input.readInt().also { require(it in 0..max) }
                    fun vector() = FloatArray(length(65536)) { input.readFloat() }
                    val version = input.readInt()
                    require(version == VERSION && input.readUTF() == engine)
                    require(input.readLong() == duration && input.readInt() == count)
                    val scenes = run {
                        ByteArray(length(SceneVectors.MAX_BYTES)).also { input.readFully(it) }.takeIf { it.isNotEmpty() }
                    }
                    val times = List(length(count + count / 2)) { input.readLong() }
                    require(times.isEmpty() || (times.size >= count && times.first() == 0L &&
                        times.last() < duration * 1000 && times.zipWithNext().all { (a, b) -> a < b }))
                    val samples = List(length(count + count / 2)) {
                        TimedConcept(input.readUTF(), input.readLong(), input.readFloat())
                    }
                    val nextFrame = length((times.size.takeIf { it > 0 } ?: count) - 1)
                    val sampledMs = List(length(nextFrame)) { input.readLong() }
                    val framesSeen = length(nextFrame)
                    val positives = List(length(framesSeen)) { input.readLong() }
                    val peak = input.readFloat().also { require(it in 0f..1f) }
                    val rated = input.readBoolean()
                    val high = input.readBoolean()
                    val signature = IntArray(length(65536)) { input.readInt() }.takeIf { it.isNotEmpty() }
                    val previous = List(length(minOf(framesSeen, MAX_PREVIOUS))) {
                        IntArray(64) { input.readUnsignedByte() }
                    }
                    val hits = HashMap<String, Int>()
                    val evidence = LinkedHashMap<String, TimedConcept>()
                    repeat(length(65536)) {
                        val id = input.readUTF()
                        hits[id] = length(framesSeen)
                        evidence[id] = TimedConcept(id, input.readLong(), input.readFloat())
                    }
                    val bestUs = input.readLong()
                    val bestEnergy = input.readFloat()
                    val heads = if (input.readBoolean()) {
                        val aesthetic = input.readFloat()
                        StudentHeads(vector(), emptyMap(), vector(), FloatArray(0), aesthetic, vector(), vector())
                    } else null
                    require(input.available() == 0)
                    VideoCheckpoint(
                        nextFrame, sampledMs, framesSeen, positives, rated, high, signature,
                        hits, evidence, bestUs, bestEnergy, heads, samples, times, scenes, peak, previous,
                    )
                }
            } catch (_: java.io.IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}

/** Ends the current decoder invocation so other queued media can run before the next segment. */
internal class VideoSegmentReady(val payload: ByteArray) : RuntimeException()
