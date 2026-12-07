package com.pictag.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pictag.app.data.PlaybackVideoSource
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal val VideoSpeeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
internal const val VIDEO_CHROME_HIDE_MS = 3_000L
internal const val VIDEO_SEEK_STEP_MS = 10_000

internal fun formatSpeed(speed: Float): String =
    if (speed % 1f == 0f) "%.1f×".format(speed) else "${speed}×"

private tailrec fun Context.findPlayerHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findPlayerHostActivity()
    else -> null
}

/**
 * Full-bleed pro streaming video player backed by `TextureView` + `MediaPlayer`.
 * Features:
 * - Streaming `PTG3` random-access playback via `MediaDataSource` (zero decrypt temp wait).
 * - `SEEK_CLOSEST` frame-accurate A-B loop repeat (`loopA`..`loopB`).
 * - Live scrubbing thumbnail preview bubble extracted on a dedicated IO `MediaMetadataRetriever`.
 * - 1-tap HD frame capture (`TextureView.bitmap`) inheriting parent tags & R18.
 * - Two-finger `1x..5x` pinch-zoom + pan, `0.25x..3.0x` playback speeds.
 * - Left/right vertical drag gestures for window brightness and system media volume HUD.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoPlayer(
    source: PlaybackVideoSource,
    preview: Bitmap?,
    chromeVisible: Boolean,
    onChromeVisibleChange: (Boolean) -> Unit,
    holdChrome: Boolean,
    isLandscape: Boolean,
    onToggleOrientation: () -> Unit,
    bottomInset: Dp = 0.dp,
    onCaptureFrame: ((Bitmap, Long) -> Unit)? = null,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val accent = MaterialTheme.colorScheme.primary
    val viewRef = remember { arrayOfNulls<TextureView>(1) }
    val surfaceRef = remember { arrayOfNulls<Surface>(1) }
    val playerRef = remember { arrayOfNulls<MediaPlayer>(1) }
    val dataSourceRef = remember { arrayOfNulls<MediaDataSource>(1) }
    val currentChromeVisible by rememberUpdatedState(chromeVisible)
    val currentOnChromeChange by rememberUpdatedState(onChromeVisibleChange)

    var isPlaying by remember { mutableStateOf(false) }
    var durationMs by remember { mutableStateOf(0) }
    var positionMs by remember { mutableStateOf(0) }
    var dragPosition by remember { mutableStateOf<Int?>(null) }
    var prepared by remember { mutableStateOf(false) }
    var firstFrame by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var videoAspect by remember { mutableStateOf<Float?>(null) }
    var speed by remember { mutableStateOf(1f) }
    val playerContext = LocalContext.current
    val hostActivity = remember(playerContext) { playerContext.findPlayerHostActivity() }
    val audioManager = remember(playerContext) {
        playerContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val audioPrefs = remember {
        playerContext.getSharedPreferences("pictag_player", Context.MODE_PRIVATE)
    }
    var muted by remember {
        mutableStateOf(
            when (audioPrefs.getString("audio_mode", "mute")) {
                "sound" -> false
                "last" -> audioPrefs.getBoolean("last_muted", true)
                else -> true
            },
        )
    }
    var looping by remember { mutableStateOf(true) }
    var loopA by remember(source) { mutableStateOf<Int?>(null) }
    var loopB by remember(source) { mutableStateOf<Int?>(null) }
    var speedMenuOpen by remember { mutableStateOf(false) }
    var interaction by remember { mutableStateOf(0) }
    var autoPlayOnPrepare by remember { mutableStateOf(true) }
    var resumePositionMs by remember { mutableStateOf(0) }
    var seekFeedbackSide by remember { mutableStateOf(0) }
    var seekFeedbackSeconds by remember { mutableStateOf(0) }
    var seekFeedbackTick by remember { mutableStateOf(0) }

    // Pro gestures: 1x..5x pinch-zoom & pan + L/R vertical drag brightness/volume HUD
    var videoZoom by remember(source) { mutableFloatStateOf(1f) }
    var videoPan by remember(source) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var hudLabel by remember { mutableStateOf<String?>(null) }
    var hudTick by remember { mutableStateOf(0) }

    // Separate retriever + backing DataSource for seekbar scrubbing preview bubble
    // so both MediaMetadataRetriever and StreamingPtG3 MediaDataSource (RandomAccessFile FD) are closed together.
    var scrubHandle by remember(source) {
        mutableStateOf<Pair<MediaMetadataRetriever, MediaDataSource?>?>(null)
    }
    val scrubRetriever = scrubHandle?.first
    var scrubBitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(source) {
        var opened: Pair<MediaMetadataRetriever, MediaDataSource?>? = null
        var handedOff = false
        try {
            opened = withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                var ds: MediaDataSource? = null
                val ok = runCatching {
                    when (source) {
                        is PlaybackVideoSource.StreamingPtG3 -> {
                            ds = source.crypto.openMediaDataSource(source.file)
                            r.setDataSource(ds)
                            true
                        }
                        is PlaybackVideoSource.ExternalUri -> {
                            r.setDataSource(playerContext, source.uri)
                            true
                        }
                        is PlaybackVideoSource.TempFile -> {
                            r.setDataSource(source.file.absolutePath)
                            true
                        }
                    }
                }.getOrDefault(false)
                if (ok && coroutineContext.isActive) {
                    r to ds
                } else {
                    runCatching { r.release() }
                    runCatching { ds?.close() }
                    null
                }
            }
            if (opened != null && isActive) {
                val prev = scrubHandle
                scrubHandle = opened
                handedOff = true
                if (prev != null && prev !== opened) {
                    runCatching { prev.first.release() }
                    runCatching { prev.second?.close() }
                }
            }
        } finally {
            if (!handedOff) {
                runCatching { opened?.first?.release() }
                runCatching { opened?.second?.close() }
            }
        }
    }
    DisposableEffect(scrubHandle) {
        val activeHandle = scrubHandle
        onDispose {
            runCatching { activeHandle?.first?.release() }
            runCatching { activeHandle?.second?.close() }
        }
    }

    fun player(): MediaPlayer? = playerRef[0]

    fun releasePlayer() {
        playerRef[0]?.let { p ->
            runCatching { p.stop() }
            runCatching { p.setSurface(null) }
            runCatching { p.reset() }
            runCatching { p.release() }
        }
        playerRef[0] = null
        runCatching { dataSourceRef[0]?.close() }
        dataSourceRef[0] = null
    }

    fun applyVolume() {
        val v = if (muted) 0f else 1f
        player()?.let { runCatching { it.setVolume(v, v) } }
    }

    fun applySpeed() {
        val p = player() ?: return
        if (!prepared || !p.isPlaying) return
        runCatching { p.playbackParams = p.playbackParams.setSpeed(speed) }
    }

    fun startPlayerWithSurface(surface: Surface) {
        releasePlayer()
        prepared = false
        failed = false
        buffering = false
        val mp = MediaPlayer()
        playerRef[0] = mp
        mp.setSurface(surface)
        mp.setOnPreparedListener { readyMp ->
            prepared = true
            failed = false
            buffering = false
            durationMs = readyMp.duration.coerceAtLeast(0)
            if (readyMp.videoWidth > 0 && readyMp.videoHeight > 0) {
                videoAspect = readyMp.videoWidth.toFloat() / readyMp.videoHeight
            }
            runCatching { readyMp.isLooping = looping }
            applyVolume()
            if (resumePositionMs > 0) {
                runCatching {
                    readyMp.seekTo(resumePositionMs.toLong(), MediaPlayer.SEEK_CLOSEST)
                }
                positionMs = resumePositionMs
            } else {
                positionMs = 0
            }
            if (autoPlayOnPrepare) {
                runCatching {
                    readyMp.start()
                    isPlaying = true
                    applySpeed()
                }
            } else {
                isPlaying = false
            }
        }
        mp.setOnInfoListener { readyMp, what, _ ->
            when (what) {
                MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                    firstFrame = true
                    if (readyMp.videoWidth > 0 && readyMp.videoHeight > 0) {
                        videoAspect = readyMp.videoWidth.toFloat() / readyMp.videoHeight
                    }
                }
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> buffering = true
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> buffering = false
            }
            false
        }
        mp.setOnCompletionListener {
            isPlaying = false
            completed = true
            positionMs = durationMs.coerceAtLeast(0)
        }
        mp.setOnErrorListener { _, _, _ ->
            isPlaying = false
            failed = true
            buffering = false
            true
        }
        try {
            when (source) {
                is PlaybackVideoSource.StreamingPtG3 -> {
                    val ds = source.crypto.openMediaDataSource(source.file)
                    dataSourceRef[0] = ds
                    mp.setDataSource(ds)
                }
                is PlaybackVideoSource.ExternalUri -> {
                    val opened = runCatching {
                        playerContext.contentResolver.openAssetFileDescriptor(source.uri, "r")?.use { afd ->
                            if (afd.declaredLength < 0) {
                                mp.setDataSource(afd.fileDescriptor)
                            } else {
                                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.declaredLength)
                            }
                            true
                        } ?: false
                    }.getOrDefault(false)
                    if (!opened) {
                        mp.setDataSource(playerContext, source.uri)
                    }
                }
                is PlaybackVideoSource.TempFile -> {
                    mp.setDataSource(source.file.absolutePath)
                }
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            releasePlayer()
            isPlaying = false
            failed = true
            buffering = false
        }
    }

    fun knownDuration(): Int =
        durationMs.takeIf { it > 0 }
            ?: runCatching { player()?.duration ?: 0 }.getOrDefault(0).coerceAtLeast(0)

    fun seekTo(target: Int, exact: Boolean = true) {
        val p = player() ?: return
        if (!prepared) return
        val max = knownDuration()
        val clamped = if (max > 0) target.coerceIn(0, max) else target.coerceAtLeast(0)
        val mode = if (exact) MediaPlayer.SEEK_CLOSEST else MediaPlayer.SEEK_CLOSEST_SYNC
        val ok = runCatching { p.seekTo(clamped.toLong(), mode) }.isSuccess
        if (!ok) runCatching { p.seekTo(clamped) }
        positionMs = clamped
        if (completed && (max == 0 || clamped < max)) completed = false
    }

    fun play() {
        val p = player() ?: return
        if (failed || !prepared) return
        if (completed) {
            seekTo(0)
            completed = false
        }
        runCatching { p.start() }
        isPlaying = true
        applySpeed()
    }

    fun pause() {
        player()?.let { if (prepared && it.isPlaying) runCatching { it.pause() } }
        isPlaying = false
    }

    fun togglePlayback() {
        if (isPlaying) pause() else play()
        interaction++
    }

    fun seekBy(deltaMs: Int) {
        val p = player() ?: return
        if (!prepared) return
        val current = runCatching { p.currentPosition }.getOrDefault(positionMs)
        seekTo(current + deltaMs, exact = true)
        interaction++
    }

    fun showSeekFeedback(side: Int) {
        if (seekFeedbackSide == side) {
            seekFeedbackSeconds += VIDEO_SEEK_STEP_MS / 1000
        } else {
            seekFeedbackSide = side
            seekFeedbackSeconds = VIDEO_SEEK_STEP_MS / 1000
        }
        seekFeedbackTick++
    }

    fun retry() {
        firstFrame = false
        autoPlayOnPrepare = true
        val surface = surfaceRef[0]
        if (surface != null && surface.isValid) {
            startPlayerWithSurface(surface)
        }
    }

    DisposableEffect(source) {
        onDispose {
            viewRef[0]?.keepScreenOn = false
            releasePlayer()
            runCatching { surfaceRef[0]?.release() }
            surfaceRef[0] = null
            viewRef[0] = null
            scrubBitmap = null
            source.close()
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                val p = player()
                if (p != null && prepared) {
                    resumePositionMs = runCatching { p.currentPosition }.getOrDefault(positionMs).coerceAtLeast(0)
                    if (p.isPlaying) runCatching { p.pause() }
                }
                autoPlayOnPrepare = false
                isPlaying = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val hasAbLoop = loopA != null && loopB != null && loopB!! > loopA!!
    LaunchedEffect(isPlaying, prepared, hasAbLoop, loopA, loopB) {
        while (isPlaying && prepared) {
            val p = player()
            if (p != null && dragPosition == null) {
                val cur = runCatching { p.currentPosition }.getOrDefault(positionMs)
                positionMs = cur
                val a = loopA
                val b = loopB
                if (a != null && b != null && b > a && cur >= b) {
                    seekTo(a, exact = true)
                }
                if (durationMs <= 0) {
                    durationMs = runCatching { p.duration }.getOrDefault(0).coerceAtLeast(0)
                }
            }
            delay(if (hasAbLoop) 80L else 220L)
        }
    }
    LaunchedEffect(dragPosition, scrubRetriever) {
        val target = dragPosition
        if (target == null) {
            scrubBitmap = null
            return@LaunchedEffect
        }
        delay(95)
        if (prepared) {
            player()?.let { runCatching { it.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST_SYNC) } }
        }
        val r = scrubRetriever
        if (r != null) {
            val frame = withContext(Dispatchers.IO) {
                runCatching {
                    r.getScaledFrameAtTime(
                        target.toLong() * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        224,
                        160,
                    )
                }.getOrNull()
            }
            if (dragPosition != null && frame != null) {
                scrubBitmap = frame
            }
        }
    }
    val dragging = dragPosition != null
    LaunchedEffect(chromeVisible, isPlaying, holdChrome, dragging, speedMenuOpen, interaction) {
        if (chromeVisible && isPlaying && !holdChrome && !dragging && !speedMenuOpen) {
            delay(VIDEO_CHROME_HIDE_MS)
            currentOnChromeChange(false)
        }
    }
    LaunchedEffect(isPlaying, failed) {
        if (!isPlaying || failed) currentOnChromeChange(true)
    }
    LaunchedEffect(seekFeedbackTick) {
        if (seekFeedbackTick == 0) return@LaunchedEffect
        delay(700)
        seekFeedbackSide = 0
        seekFeedbackSeconds = 0
    }
    LaunchedEffect(hudTick) {
        if (hudTick == 0) return@LaunchedEffect
        delay(850)
        hudLabel = null
    }

    val previewBitmap = remember(preview) { preview?.asImageBitmap() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { viewportSize = it },
        contentAlignment = Alignment.Center,
    ) {
        val aspect = videoAspect
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = videoZoom
                    scaleY = videoZoom
                    translationX = videoPan.x
                    translationY = videoPan.y
                },
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = false
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(
                                st: SurfaceTexture,
                                width: Int,
                                height: Int,
                            ) {
                                runCatching { surfaceRef[0]?.release() }
                                val s = Surface(st)
                                surfaceRef[0] = s
                                startPlayerWithSurface(s)
                            }

                            override fun onSurfaceTextureSizeChanged(
                                st: SurfaceTexture,
                                width: Int,
                                height: Int,
                            ) = Unit

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                releasePlayer()
                                runCatching { surfaceRef[0]?.release() }
                                surfaceRef[0] = null
                                return true
                            }

                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                        viewRef[0] = this
                    }
                },
                update = { view -> view.keepScreenOn = isPlaying },
                modifier = if (aspect != null && aspect > 0f) {
                    Modifier.aspectRatio(aspect)
                } else {
                    Modifier.fillMaxSize()
                },
            )
        }

        if (previewBitmap != null && !firstFrame && positionMs < 500 && !failed) {
            Image(
                bitmap = previewBitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Pro Gesture Layer: 1x..5x pinch-zoom + pan + L/R vertical brightness/volume + taps
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            currentOnChromeChange(!currentChromeVisible)
                            interaction++
                        },
                        onDoubleTap = { offset ->
                            val third = size.width / 3f
                            when {
                                offset.x < third -> {
                                    seekBy(-VIDEO_SEEK_STEP_MS)
                                    showSeekFeedback(-1)
                                }
                                offset.x > size.width - third -> {
                                    seekBy(VIDEO_SEEK_STEP_MS)
                                    showSeekFeedback(1)
                                }
                                else -> togglePlayback()
                            }
                        },
                    )
                }
                .pointerInput(viewportSize) {
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        var mode = 0 // 0=undecided, 1=verticalSwipe, 2=zoomOrPan, 3=letPagerHandle
                        var accDx = 0f
                        var accDy = 0f
                        val isLeftSide = startX < size.width * 0.5f

                        var curBrightness = hostActivity?.window?.attributes?.screenBrightness
                            ?.takeIf { it >= 0f } ?: 0.5f
                        val maxVol = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
                        var floatVol = (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 5).toFloat() / maxVol

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            if (pressed == 0) break

                            if (pressed >= 2 || videoZoom > 1.02f) {
                                mode = 2
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val nextZoom = (videoZoom * zoom).coerceIn(1f, 5f)
                                val mx = (size.width * (nextZoom - 1f) / 2f).coerceAtLeast(0f)
                                val my = (size.height * (nextZoom - 1f) / 2f).coerceAtLeast(0f)
                                if (pressed == 1 && zoom == 1f && mx <= 2f && abs(pan.x) > abs(pan.y) * 1.35f) {
                                    break
                                }
                                videoZoom = nextZoom
                                videoPan = if (nextZoom <= 1.01f) {
                                    Offset.Zero
                                } else {
                                    Offset(
                                        (videoPan.x + pan.x).coerceIn(-mx, mx),
                                        (videoPan.y + pan.y).coerceIn(-my, my),
                                    )
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                continue
                            }

                            val change = event.changes.firstOrNull { it.pressed } ?: break
                            val delta = change.position - change.previousPosition
                            if (mode == 0) {
                                accDx += delta.x
                                accDy += delta.y
                                if (abs(accDy) > touchSlop && abs(accDy) > abs(accDx) * 1.35f) {
                                    mode = 1
                                } else if (abs(accDx) > touchSlop) {
                                    mode = 3
                                    break
                                }
                            }
                            if (mode == 1) {
                                val frac = (-delta.y / size.height.coerceAtLeast(300)) * 1.35f
                                if (isLeftSide) {
                                    curBrightness = (curBrightness + frac).coerceIn(0.05f, 1.0f)
                                    hostActivity?.let { act ->
                                        act.window.attributes = act.window.attributes.apply {
                                            screenBrightness = curBrightness
                                        }
                                    }
                                    hudLabel = "☀ 亮度 ${(curBrightness * 100).roundToInt()}%"
                                    hudTick++
                                } else {
                                    floatVol = (floatVol + frac).coerceIn(0f, 1f)
                                    val targetVol = (floatVol * maxVol).roundToInt().coerceIn(0, maxVol)
                                    audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                    if (muted && targetVol > 0) {
                                        muted = false
                                        applyVolume()
                                    }
                                    hudLabel = "🔊 音量 ${(floatVol * 100).roundToInt()}%"
                                    hudTick++
                                }
                                change.consume()
                            }
                        }
                        if (videoZoom < 1.02f) {
                            videoZoom = 1f
                            videoPan = Offset.Zero
                        }
                    }
                },
        )

        if (hudLabel != null) {
            ViewerPill {
                Text(
                    hudLabel.orEmpty(),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (seekFeedbackSide != 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp),
                contentAlignment = if (seekFeedbackSide < 0) {
                    Alignment.CenterStart
                } else {
                    Alignment.CenterEnd
                },
            ) {
                ViewerPill {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (seekFeedbackSide < 0) {
                            Icon(
                                Icons.Default.FastRewind,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Text(
                            if (seekFeedbackSide < 0) " −$seekFeedbackSeconds 秒" else "+$seekFeedbackSeconds 秒 ",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (seekFeedbackSide > 0) {
                            Icon(
                                Icons.Default.FastForward,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        when {
            failed -> ViewerErrorMessage(
                text = "无法播放这个视频，手机暂不支持该编码格式",
                onRetry = ::retry,
            )
            !prepared || buffering -> CircularProgressIndicator(
                color = accent,
                strokeWidth = 3.dp,
                modifier = Modifier.size(40.dp),
            )
            !isPlaying && chromeVisible -> Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .border(1.5.dp, accent.copy(alpha = 0.8f), CircleShape)
                    .clickable(onClickLabel = "播放") { togglePlayback() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (completed) Icons.Default.Replay else Icons.Default.PlayArrow,
                    contentDescription = if (completed) "重新播放" else "播放",
                    tint = Color.White,
                    modifier = Modifier.size(40.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(tween(PicTagTokens.motionStandard)) +
                slideInVertically(tween(PicTagTokens.motionStandard)) { it / 3 },
            exit = fadeOut(tween(PicTagTokens.motionStandard)) +
                slideOutVertically(tween(PicTagTokens.motionStandard)) { it / 3 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomInset),
        ) {
            val max = knownDuration()
            val displayPosition = (dragPosition ?: positionMs).coerceAtLeast(0)
            val rangeMax = max.coerceAtLeast(1).toFloat()
            val timeStyle = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            val sliderColors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                disabledThumbColor = Color.White.copy(alpha = 0.4f),
                disabledActiveTrackColor = Color.White.copy(alpha = 0.3f),
                disabledInactiveTrackColor = Color.White.copy(alpha = 0.15f),
            )
            val sliderEnabled = max > 0 && !failed
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .pointerInput(Unit) { detectTapGestures { interaction++ } },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Live scrubbing thumbnail preview bubble
                val scrubImg = remember(scrubBitmap) { scrubBitmap?.asImageBitmap() }
                if (dragPosition != null && (scrubImg != null || durationMs > 0)) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xE00C101B),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (scrubImg != null) {
                                Image(
                                    bitmap = scrubImg,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .width(136.dp)
                                        .height(82.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                                Spacer(Modifier.height(4.dp))
                            }
                            Text(
                                formatDuration(displayPosition.toLong()),
                                style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                                color = Color.White,
                            )
                        }
                    }
                }

                // Pro action strip: A-B Loop, HD Frame Capture, Zoom Reset
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = {
                            val cur = runCatching { player()?.currentPosition ?: positionMs }.getOrDefault(positionMs)
                            if (loopA == null) {
                                loopA = cur
                            } else {
                                loopA = cur
                                if (loopB != null && loopB!! <= cur) loopB = null
                            }
                            interaction++
                        },
                        shape = CircleShape,
                        color = if (loopA != null) accent.copy(alpha = 0.35f) else Color.Black.copy(alpha = 0.56f),
                        border = BorderStroke(0.75.dp, if (loopA != null) accent else Color.White.copy(alpha = 0.18f)),
                    ) {
                        Text(
                            if (loopA == null) "设 A 点" else "A ${formatDuration(loopA!!.toLong())}",
                            color = Color.White,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Surface(
                        onClick = {
                            val cur = runCatching { player()?.currentPosition ?: positionMs }.getOrDefault(positionMs)
                            val a = loopA
                            if (a == null) {
                                loopA = (cur - 3_000).coerceAtLeast(0)
                                loopB = cur
                            } else if (cur > a) {
                                loopB = cur
                                seekTo(a, exact = true)
                            }
                            interaction++
                        },
                        shape = CircleShape,
                        color = if (loopB != null) accent.copy(alpha = 0.35f) else Color.Black.copy(alpha = 0.56f),
                        border = BorderStroke(0.75.dp, if (loopB != null) accent else Color.White.copy(alpha = 0.18f)),
                    ) {
                        Text(
                            if (loopB == null) "设 B 点循环" else "B ${formatDuration(loopB!!.toLong())}",
                            color = Color.White,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    if (loopA != null || loopB != null) {
                        Surface(
                            onClick = {
                                loopA = null
                                loopB = null
                                interaction++
                            },
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.56f),
                            border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.18f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(Icons.Default.Repeat, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                                Text("取消循环", color = Color.White, fontSize = 11.sp)
                            }
                        }
                    }
                    if (onCaptureFrame != null && prepared) {
                        Surface(
                            onClick = {
                                val bmp = viewRef[0]?.bitmap
                                if (bmp != null) {
                                    val pos = runCatching { player()?.currentPosition ?: positionMs }.getOrDefault(positionMs)
                                    onCaptureFrame(bmp, pos.toLong())
                                }
                                interaction++
                            },
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.56f),
                            border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.22f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Default.CameraAlt, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                Text("截帧入库", color = Color.White, fontSize = 11.sp)
                            }
                        }
                    }
                    if (videoZoom > 1.02f) {
                        Surface(
                            onClick = {
                                videoZoom = 1f
                                videoPan = Offset.Zero
                                interaction++
                            },
                            shape = CircleShape,
                            color = accent.copy(alpha = 0.35f),
                            border = BorderStroke(0.75.dp, accent),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Default.ZoomOutMap, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                Text("重置缩放 ${"%.1f".format(videoZoom)}×", color = Color.White, fontSize = 11.sp)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { togglePlayback() },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            when {
                                completed -> Icons.Default.Replay
                                isPlaying -> Icons.Default.Pause
                                else -> Icons.Default.PlayArrow
                            },
                            contentDescription = if (isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Slider(
                        value = displayPosition.toFloat().coerceIn(0f, rangeMax),
                        onValueChange = { dragPosition = it.toInt() },
                        onValueChangeFinished = {
                            dragPosition?.let { target -> seekTo(target, exact = true) }
                            dragPosition = null
                            interaction++
                        },
                        valueRange = 0f..rangeMax,
                        enabled = sliderEnabled,
                        colors = sliderColors,
                        thumb = {
                            val thumbSize by animateDpAsState(
                                targetValue = if (dragging) 16.dp else 10.dp,
                                animationSpec = tween(PicTagTokens.motionFast),
                                label = "scrubThumb",
                            )
                            Box(
                                modifier = Modifier.size(18.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(thumbSize)
                                        .clip(CircleShape)
                                        .background(
                                            if (sliderEnabled) accent else Color.White.copy(alpha = 0.4f),
                                        ),
                                )
                            }
                        },
                        track = { state ->
                            SliderDefaults.Track(
                                sliderState = state,
                                modifier = Modifier.height(3.dp),
                                enabled = sliderEnabled,
                                colors = sliderColors,
                                drawStopIndicator = null,
                                thumbTrackGapSize = 0.dp,
                                trackInsideCornerSize = 2.dp,
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 2.dp),
                    )
                    IconButton(
                        onClick = {
                            muted = !muted
                            audioPrefs.edit().putBoolean("last_muted", muted).apply()
                            applyVolume()
                            interaction++
                        },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (muted) "取消静音" else "静音",
                            tint = if (muted) accent else Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Box {
                        IconButton(
                            onClick = {
                                speedMenuOpen = true
                                interaction++
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "更多播放选项",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = speedMenuOpen,
                            onDismissRequest = { speedMenuOpen = false },
                        ) {
                            VideoSpeeds.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(formatSpeed(option)) },
                                    onClick = {
                                        speed = option
                                        applySpeed()
                                        speedMenuOpen = false
                                        interaction++
                                    },
                                    trailingIcon = {
                                        if (option == speed) {
                                            Icon(Icons.Default.Check, contentDescription = null)
                                        }
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(if (looping) "循环播放 · 开" else "循环播放 · 关") },
                                onClick = {
                                    looping = !looping
                                    player()?.let { runCatching { it.isLooping = looping } }
                                    speedMenuOpen = false
                                    interaction++
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(if (isLandscape) "切换竖屏" else "切换横屏") },
                                onClick = {
                                    onToggleOrientation()
                                    speedMenuOpen = false
                                    interaction++
                                },
                            )
                        }
                    }
                }
                Text(
                    "${formatDuration(displayPosition.toLong())} / ${formatDuration(max.toLong())} · ${formatSpeed(speed)}",
                    color = Color.White.copy(alpha = 0.72f),
                    style = timeStyle,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
internal fun VideoControlButton(
    icon: ImageVector,
    description: String,
    accent: Color,
    onClick: () -> Unit,
    active: Boolean = false,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (active) accent else Color.White,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
internal fun ViewerPill(
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.62f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
internal fun ViewerErrorMessage(text: String, onRetry: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(horizontal = 32.dp),
    ) {
        Icon(
            Icons.Default.ErrorOutline,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.size(44.dp),
        )
        Text(
            text,
            color = Color.White.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp),
        )
        TextButton(onClick = onRetry, modifier = Modifier.padding(top = 4.dp)) {
            Text("重试", color = MaterialTheme.colorScheme.primary)
        }
    }
}
