package com.pictag.app.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.FileDescriptor
import java.nio.ByteBuffer

/** Bounded fallback for short, silent AVC clips. Never transcodes or modifies the stored original. */
internal object ShortVideoRemuxPolicy {
    const val MAX_BYTES = 8L * 1024 * 1024
    private const val MAX_DURATION_MS = 30_000L
    const val MAX_SAMPLES = 3_600

    fun acceptsSource(sizeBytes: Long, durationMs: Long?): Boolean =
        sizeBytes in 1..MAX_BYTES && (durationMs == null || durationMs in 0..MAX_DURATION_MS)

    fun acceptsTrack(trackCount: Int, mime: String?, durationUs: Long?): Boolean =
        trackCount == 1 && mime == MediaFormat.MIMETYPE_VIDEO_AVC &&
            (durationUs == null || durationUs in 0..MAX_DURATION_MS * 1_000)
}

/**
 * Extract AVC samples in decode order and let Android write a fresh timing/index table.
 * Do not sort samples by presentation time: B-frames legitimately reorder these timestamps.
 */
internal fun remuxSilentAvcPlayback(
    input: FileDescriptor,
    length: Long,
    output: FileDescriptor,
    checkActive: () -> Unit,
) {
    require(length in 1..ShortVideoRemuxPolicy.MAX_BYTES)
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(input, 0, length)
        require(extractor.trackCount == 1) { "Not a silent video-only clip" }
        val track = extractor.getTrackFormat(0)
        val duration = if (track.containsKey(MediaFormat.KEY_DURATION)) track.getLong(MediaFormat.KEY_DURATION) else null
        require(ShortVideoRemuxPolicy.acceptsTrack(extractor.trackCount, track.getString(MediaFormat.KEY_MIME), duration))
        extractor.selectTrack(0)
        require(extractor.sampleSize > 0L)
        val muxer = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val rotation = if (track.containsKey(MediaFormat.KEY_ROTATION)) track.getInteger(MediaFormat.KEY_ROTATION) else 0
            if (rotation in setOf(90, 180, 270)) muxer.setOrientationHint(rotation)
            val outTrack = muxer.addTrack(track)
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(length.toInt())
            val info = MediaCodec.BufferInfo()
            val initialOffset = minOf(0L, extractor.sampleTime)
            var written = 0
            while (extractor.sampleSize > 0L) {
                checkActive()
                require(++written <= ShortVideoRemuxPolicy.MAX_SAMPLES)
                require(extractor.sampleSize <= buffer.capacity() && extractor.sampleTrackIndex == 0)
                val flags = extractor.sampleFlags
                require(flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0)
                require(flags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME == 0)
                val pts = extractor.sampleTime - initialOffset
                require(pts >= 0L)
                buffer.clear()
                val read = extractor.readSampleData(buffer, 0)
                require(read > 0)
                buffer.position(0)
                buffer.limit(read)
                val keyFrame = if (flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, read, pts, keyFrame)
                muxer.writeSampleData(outTrack, buffer, info)
                if (!extractor.advance()) break
            }
            require(written > 0)
            muxer.stop()
        } finally {
            muxer.release()
        }
    } finally {
        extractor.release()
    }
}
