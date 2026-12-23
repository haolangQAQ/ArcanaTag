package com.pictag.app.ui

import android.content.ContentResolver
import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.os.Looper
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.Surface
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.pictag.app.data.PlaybackVideoSource
import java.io.IOException

/** Main-thread video engine. The surrounding viewer owns the playback source and the surface. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class Media3VideoEngine(
    context: Context,
    private val source: PlaybackVideoSource,
    private val surface: Surface,
    private val listener: Listener,
) : AutoCloseable {
    interface Listener {
        fun onReady(durationMs: Int, width: Int, height: Int)
        fun onBuffering(buffering: Boolean)
        fun onFirstFrame()
        fun onPlaybackIntent(play: Boolean) {}
        fun onVideoSizeChanged(width: Int, height: Int)
        fun onCompleted()
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private var closed = false
    private var prepared = false
    private var readySent = false
    private var firstFrameSent = false
    private var buffering = false
    private var failed = false

    private val player = createPlayer()

    private fun createPlayer(): ExoPlayer {
        requireMainThread()
        return ExoPlayer.Builder(
            appContext,
            DefaultRenderersFactory(appContext).setEnableDecoderFallback(true),
        )
            .setLooper(Looper.getMainLooper())
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    private val events = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (closed || failed) return
            reportBuffering(playbackState == Player.STATE_BUFFERING)
            if (closed || failed) return
            when (playbackState) {
                Player.STATE_READY -> if (!readySent) {
                    readySent = true
                    val videoSize = player.videoSize
                    listener.onReady(durationMs, videoSize.width, videoSize.height)
                }
                Player.STATE_ENDED -> listener.onCompleted()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!closed && !failed && readySent) listener.onPlaybackIntent(playWhenReady)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (!closed && !failed) listener.onVideoSizeChanged(videoSize.width, videoSize.height)
        }

        override fun onRenderedFirstFrame() {
            if (closed || failed || firstFrameSent) return
            firstFrameSent = true
            listener.onFirstFrame()
        }

        override fun onPlayerError(error: PlaybackException) {
            // The exception chain can contain a ContentProvider's filename or URI. Never surface it.
            reportFailure("无法播放视频（${error.errorCode}）")
        }
    }

    init {
        player.addListener(events)
    }

    val durationMs: Int
        get() {
            requireMainThread()
            return if (closed) 0 else player.duration.asMilliseconds()
        }

    val currentPositionMs: Int
        get() {
            requireMainThread()
            return if (closed) 0 else player.currentPosition.asMilliseconds()
        }

    val isPlaying: Boolean
        get() {
            requireMainThread()
            return !closed && player.isPlaying
        }

    fun prepare() {
        requireMainThread()
        if (closed || prepared || failed) return
        prepared = true
        try {
            if (!surface.isValid) {
                reportFailure("视频画面暂不可用")
                return
            }
            player.setVideoSurface(surface)
            val factory = DataSource.Factory {
                when (val input = source) {
                    is PlaybackVideoSource.StreamingPtG3 -> SeekablePlaybackDataSource(input)
                    is PlaybackVideoSource.TempFile -> SeekablePlaybackDataSource(input)
                    is PlaybackVideoSource.ExternalUri -> LocalPlaybackUriDataSource(appContext, input.uri)
                }
            }
            // An opaque URI is used even for provider-backed files. The source itself resolves it
            // to the already-authorized input, so the player never needs a private name or URI.
            val item = MediaItem.fromUri(PLAYBACK_URI)
            player.setMediaSource(ProgressiveMediaSource.Factory(factory).createMediaSource(item))
            player.prepare()
        } catch (_: Exception) {
            reportFailure("无法打开视频")
        }
    }

    fun start() {
        requireMainThread()
        if (!closed && !failed) player.play()
    }

    fun pause() {
        requireMainThread()
        if (!closed && !failed) player.pause()
    }

    fun seekTo(targetMs: Int, exact: Boolean) {
        requireMainThread()
        if (closed || failed) return
        player.setSeekParameters(if (exact) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
        player.seekTo(targetMs.coerceAtLeast(0).toLong())
    }

    fun setVolume(volume: Float) {
        requireMainThread()
        if (!closed && !failed && volume.isFinite()) player.volume = volume.coerceIn(0f, 1f)
    }

    fun setSpeed(speed: Float) {
        requireMainThread()
        if (!closed && !failed && speed.isFinite() && speed > 0f) {
            player.playbackParameters = PlaybackParameters(speed)
        }
    }

    fun setLooping(looping: Boolean) {
        requireMainThread()
        if (!closed && !failed) player.repeatMode = if (looping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    override fun close() {
        requireMainThread()
        if (closed) return
        closed = true
        player.removeListener(events)
        // Release detaches the borrowed surface; the viewer alone controls its lifetime.
        player.release()
    }

    private fun reportBuffering(value: Boolean) {
        if (buffering == value) return
        buffering = value
        listener.onBuffering(value)
    }

    private fun reportFailure(message: String) {
        if (closed || failed) return
        failed = true
        reportBuffering(false)
        if (!closed) listener.onError(message)
    }

    private fun requireMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Video player calls must run on the main thread" }
    }

    private fun Long.asMilliseconds(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
}

private val PLAYBACK_URI: Uri = Uri.parse("pictag-playback://local/media")

/** Positional reads for authenticated PTG3 input and an existing local temporary file. */
@UnstableApi
private class SeekablePlaybackDataSource(
    private val input: PlaybackVideoSource,
) : BaseDataSource(/* isNetwork = */ false) {
    private var opened = false
    private var openedUri: Uri? = null
    private var handle: MediaDataSource? = null
    private var position = 0L
    private var remaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        check(!opened && handle == null)
        transferInitializing(dataSpec)
        val size = try {
            when (val source = input) {
                is PlaybackVideoSource.StreamingPtG3 ->
                    source.crypto.openMediaDataSource(source.file).also { handle = it }.size
                is PlaybackVideoSource.TempFile -> source.length
                is PlaybackVideoSource.ExternalUri -> throw localIoError()
            }
        } catch (_: Exception) {
            closeInput()
            throw localIoError()
        }
        val start = dataSpec.position
        if (size < 0L || start < 0L || start > size) {
            closeInput()
            if (size >= 0L) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            throw localIoError()
        }
        position = start
        val available = size - start
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else minOf(available, dataSpec.length)
        opened = true
        openedUri = dataSpec.uri
        transferStarted(dataSpec)
        // For bounded requests Media3 expects the requested length, even if physical EOF is sooner.
        return if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else dataSpec.length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = minOf(length.toLong(), remaining).toInt()
        val read = try {
            when (val source = input) {
                is PlaybackVideoSource.StreamingPtG3 ->
                    (handle ?: throw localIoError()).readAt(position, buffer, offset, count)
                is PlaybackVideoSource.TempFile -> preadTemp(source, buffer, offset, count)
                is PlaybackVideoSource.ExternalUri -> throw localIoError()
            }
        } catch (_: Exception) {
            throw localIoError()
        }
        // We already cap every read to the negotiated physical limit: premature EOF is an
        // interrupted or unreadable input, not a valid end of stream.
        if (read <= 0 || read > count) throw localIoError()
        position += read
        remaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        position = 0L
        remaining = 0L
        closeInput()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun preadTemp(source: PlaybackVideoSource.TempFile, buffer: ByteArray, offset: Int, count: Int): Int {
        // Pread leaves the shared file pointer untouched and never takes ownership.
        while (true) {
            try {
                return Os.pread(source.descriptor, buffer, offset, count, position)
            } catch (error: ErrnoException) {
                if (error.errno != OsConstants.EINTR) throw error
            }
        }
    }

    private fun closeInput() {
        val previous = handle
        handle = null
        try {
            previous?.close()
        } catch (_: Exception) {
            // Do not let provider or filesystem details escape into player logging.
        }
    }
}

/**
 * Only Android's local content/file adapters are used. Report transfer events with the opaque
 * playback URI, and strip provider exceptions that may include the original URI.
 */
@UnstableApi
private class LocalPlaybackUriDataSource(
    private val context: Context,
    private val sourceUri: Uri,
) : BaseDataSource(/* isNetwork = */ false) {
    private var delegate: DataSource? = null
    private var openedUri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        check(delegate == null)
        transferInitializing(dataSpec)
        val local = when (sourceUri.scheme) {
            ContentResolver.SCHEME_CONTENT -> ContentDataSource(context)
            ContentResolver.SCHEME_FILE -> FileDataSource()
            else -> throw localIoError()
        }
        delegate = local
        val length = try {
            local.open(dataSpec.withUri(sourceUri))
        } catch (error: Exception) {
            // Failed opens still own a possibly-partial underlying handle.
            close()
            throw if (error is IOException && DataSourceException.isCausedByPositionOutOfRange(error)) {
                DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            } else {
                localIoError()
            }
        }
        openedUri = dataSpec.uri
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val count = try {
            (delegate ?: throw localIoError()).read(buffer, offset, length)
        } catch (_: Exception) {
            throw localIoError()
        }
        if (count > 0) bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        val didOpen = openedUri != null
        openedUri = null
        val local = delegate
        delegate = null
        try {
            local?.close()
        } catch (_: Exception) {
            // Clear the handle regardless of provider errors and never log its URI.
        } finally {
            if (didOpen) transferEnded()
        }
    }
}

@UnstableApi
private fun localIoError(): DataSourceException =
    DataSourceException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
