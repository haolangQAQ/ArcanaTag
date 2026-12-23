package com.pictag.app.ui

import com.pictag.app.data.displayFraction

import android.graphics.Matrix
import android.graphics.SweepGradient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.progressSemantics
import com.pictag.app.data.MAX_NUMBERED_TAG_LIMIT
import com.pictag.app.data.asAutomaticTagLimit
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.pictag.app.TransferUiState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import com.pictag.app.ui.theme.spectralTextBrush
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal val MechaCardShape = RoundedCornerShape(PicTagTokens.radiusMedium)

/**
 * Continuous, boundary-free scroll displacement accumulator for silky 60Hz–144Hz parallax.
 * Unlike `firstVisibleItemIndex * constant + firstVisibleItemScrollOffset` (which jumps whenever
 * variable-height items cross the top edge), `NestedScrollConnection` integrates exact pixel deltas!
 */
internal class SmoothScrollParallaxState {
    var cumulativePixels by mutableFloatStateOf(0f)
        private set

    val connection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (consumed.y != 0f) {
                cumulativePixels -= consumed.y
            }
            return Offset.Zero
        }
    }
}

@Composable
internal fun rememberSmoothScrollParallax(): SmoothScrollParallaxState =
    remember { SmoothScrollParallaxState() }

/**
 * Dual-pole Google Antigravity atmospheric aurora backdrop.
 * Drawn statically once on layout — zero per-frame redraw during 144Hz scrolling.
 */
@Composable
internal fun MechaAmbientBackdrop(modifier: Modifier = Modifier) {
    val accents = LocalPicTagAccents.current
    val bg = MaterialTheme.colorScheme.background
    val topBlue = remember(accents.particleBlue, accents.particleCyan) {
        listOf(
            accents.particleBlue.copy(alpha = 0.12f),
            accents.particleCyan.copy(alpha = 0.035f),
            Color.Transparent,
        )
    }
    val topViolet = remember(accents.particleViolet, accents.particleCoral) {
        listOf(
            accents.particleViolet.copy(alpha = 0.11f),
            accents.particleCoral.copy(alpha = 0.03f),
            Color.Transparent,
        )
    }
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                val r1 = maxOf(w, h) * 0.56f
                val c1 = Offset(w * 0.10f, h * 0.05f)
                val b1 = Brush.radialGradient(topBlue, center = c1, radius = r1.coerceAtLeast(1f))
                val r2 = maxOf(w, h) * 0.50f
                val c2 = Offset(w * 0.92f, h * 0.12f)
                val b2 = Brush.radialGradient(topViolet, center = c2, radius = r2.coerceAtLeast(1f))
                onDrawBehind {
                    drawRect(color = bg)
                    if (w > 0f && h > 0f) {
                        drawCircle(brush = b1, radius = r1, center = c1)
                        drawCircle(brush = b2, radius = r2, center = c2)
                    }
                }
            },
    )
}

private enum class ParticleGlyph { CAPSULE, ORBIT_RING, DOT }

@Immutable
private data class ZeroGParticle(
    val xFraction: Float,
    val ySeed: Float,
    val speedPerSec: Float,
    val depth: Float,
    val swayAmpDp: Float,
    val swayRadPerSec: Float,
    val swayPhase: Float,
    val angleDeg: Float,
    val lengthDp: Float,
    val thicknessDp: Float,
    val colorIndex: Int,
    val baseAlpha: Float,
    val glyph: ParticleGlyph,
)

/**
 * 粒子画布的最小帧预算（秒）。1/30s = 33ms：慢速漂浮装饰不需要 144Hz 刷新，
 * 但整屏 Canvas 重绘是按帧计费的，必须节流，否则会拖慢同屏的列表滚动。
 */
private const val PARTICLE_FRAME_BUDGET_SEC = 1f / 30f

private val DefaultParticles = listOf(
    ZeroGParticle(0.06f, 0.22f, 0.068f, 1.00f, 12f, 0.85f, 0.2f, -32f, 13f, 3.8f, 0, 0.72f, ParticleGlyph.CAPSULE),
    ZeroGParticle(0.15f, 0.72f, 0.044f, 0.60f, 15f, 0.62f, 1.4f, 24f, 9f, 9f, 1, 0.52f, ParticleGlyph.ORBIT_RING),
    ZeroGParticle(0.24f, 0.38f, 0.078f, 0.95f, 10f, 0.94f, 2.5f, -42f, 14f, 4.0f, 3, 0.68f, ParticleGlyph.CAPSULE),
    ZeroGParticle(0.34f, 0.84f, 0.052f, 0.50f, 14f, 0.70f, 3.8f, 16f, 5.5f, 5.5f, 4, 0.62f, ParticleGlyph.DOT),
    ZeroGParticle(0.45f, 0.26f, 0.060f, 0.85f, 13f, 0.80f, 0.9f, -20f, 12f, 3.6f, 1, 0.64f, ParticleGlyph.CAPSULE),
    ZeroGParticle(0.56f, 0.64f, 0.074f, 1.00f, 14f, 0.88f, 4.7f, 36f, 13.5f, 3.8f, 2, 0.66f, ParticleGlyph.CAPSULE),
    ZeroGParticle(0.67f, 0.20f, 0.048f, 0.65f, 11f, 0.66f, 2.1f, -24f, 10f, 10f, 3, 0.50f, ParticleGlyph.ORBIT_RING),
    ZeroGParticle(0.78f, 0.76f, 0.072f, 0.90f, 12f, 0.91f, 5.3f, 30f, 13f, 3.8f, 0, 0.70f, ParticleGlyph.CAPSULE),
    ZeroGParticle(0.89f, 0.42f, 0.055f, 0.55f, 9f, 0.74f, 1.8f, -34f, 5.0f, 5.0f, 4, 0.58f, ParticleGlyph.DOT),
    ZeroGParticle(0.11f, 0.90f, 0.064f, 0.80f, 10f, 0.78f, 4.1f, 15f, 11f, 3.4f, 2, 0.58f, ParticleGlyph.CAPSULE),
    ZeroGParticle(0.31f, 0.14f, 0.058f, 0.70f, 12f, 0.68f, 2.9f, -14f, 8.5f, 8.5f, 0, 0.48f, ParticleGlyph.ORBIT_RING),
    ZeroGParticle(0.62f, 0.48f, 0.066f, 0.88f, 11f, 0.83f, 3.3f, -26f, 12f, 3.6f, 4, 0.62f, ParticleGlyph.CAPSULE),
    ZeroGParticle(0.84f, 0.18f, 0.070f, 0.85f, 10f, 0.76f, 1.1f, 32f, 11.5f, 3.5f, 1, 0.60f, ParticleGlyph.CAPSULE),
    ZeroGParticle(0.94f, 0.68f, 0.046f, 0.65f, 8f, 0.64f, 4.9f, -18f, 8.5f, 8.5f, 2, 0.46f, ParticleGlyph.ORBIT_RING),
)

/**
 * Seamless 60Hz/90Hz/120Hz/144Hz Frame-Synchronized Antigravity Particle Field:
 * - Driven by monotonic `withFrameNanos` delta-time (`dt`), NEVER resetting or jumping at loop boundaries!
 * - Automatically pauses (`0` CPU/GPU) when `active == false` (e.g., offscreen pager pages).
 * - Zero object or Shader allocations inside `Canvas` draw loop.
 */
@Composable
internal fun AntigravityParticleField(
    modifier: Modifier = Modifier,
    intensity: Float = 1f,
    active: Boolean = true,
    interactive: Boolean = false,
    impulsePoint: Offset? = null,
    parallaxPxProvider: (() -> Float)? = null,
) {
    val accents = LocalPicTagAccents.current
    var elapsedSec by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var lastNanos = -1L
        // 30fps 节流：这张画布是整屏重绘，144Hz 每帧刷新会持续占用主线程（这是"全软件掉帧"的主因之一）。
        // 粒子是慢速漂浮的装饰，30fps 完全看不出差别，但主线程开销降到 1/4~1/5。
        var accumulated = 0f
        while (true) {
            androidx.compose.animation.core.withInfiniteAnimationFrameNanos { nowNanos ->
                if (lastNanos >= 0L) {
                    val dt = ((nowNanos - lastNanos) * 1e-9f).coerceIn(0f, 0.05f)
                    accumulated += dt
                    if (accumulated >= PARTICLE_FRAME_BUDGET_SEC) {
                        elapsedSec += accumulated
                        accumulated = 0f
                    }
                }
                lastNanos = nowNanos
            }
        }
    }

    var pointerPos by remember { mutableStateOf<Offset?>(null) }
    val activeAttractor = pointerPos ?: impulsePoint
    val repelStrength = remember { Animatable(0f) }
    var lastRepelCenter by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(activeAttractor != null) {
        if (activeAttractor != null) {
            repelStrength.animateTo(
                1f,
                spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
            )
        } else {
            repelStrength.animateTo(
                0f,
                spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessLow),
            )
        }
    }
    if (activeAttractor != null) {
        lastRepelCenter = activeAttractor
    }

    val palette = remember(accents) {
        arrayOf(
            accents.particleBlue,
            accents.particleViolet,
            accents.particleCoral,
            accents.particleCyan,
            accents.particleAmber,
        )
    }

    val touchModifier = if (interactive) {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressedChange = event.changes.firstOrNull { it.pressed }
                    if (pressedChange != null) {
                        pointerPos = pressedChange.position
                    } else {
                        pointerPos = null
                        break
                    }
                }
            }
        }
    } else {
        Modifier
    }

    Canvas(modifier = modifier.then(touchModifier)) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val t = elapsedSec
        val scrollPx = parallaxPxProvider?.invoke() ?: 0f
        val repelForce = repelStrength.value
        val repelRadiusPx = 148.dp.toPx()
        val maxPushPx = 44.dp.toPx()

        for (idx in DefaultParticles.indices) {
            val p = DefaultParticles[idx]
            val continuousShift = t * p.speedPerSec + (scrollPx * 0.00055f * p.depth)
            val rawY = (p.ySeed - continuousShift) % 1f
            val normY = if (rawY < 0f) rawY + 1f else rawY
            // Smooth C1 cosine edge fade at top & bottom so wraparound is 100% invisible
            val edgeFade = when {
                normY < 0.18f -> 0.5f - 0.5f * cos((normY / 0.18f) * PI.toFloat())
                normY > 0.82f -> 0.5f - 0.5f * cos(((1f - normY) / 0.18f) * PI.toFloat())
                else -> 1f
            }
            val alpha = (p.baseAlpha * edgeFade * intensity).coerceIn(0f, 0.92f)
            if (alpha <= 0.01f) continue

            val swayPx = sin(t * p.swayRadPerSec + p.swayPhase) * p.swayAmpDp.dp.toPx() * p.depth
            var cx = w * p.xFraction + swayPx
            var cy = h * normY

            if (repelForce > 0.01f && repelRadiusPx > 1f) {
                val dx = cx - lastRepelCenter.x
                val dy = cy - lastRepelCenter.y
                val dist = hypot(dx, dy).coerceAtLeast(1f)
                if (dist < repelRadiusPx) {
                    val falloff = 1f - dist / repelRadiusPx
                    val push = falloff * falloff * maxPushPx * repelForce * p.depth
                    cx += (dx / dist) * push
                    cy += (dy / dist) * push
                }
            }

            val baseColor = palette[p.colorIndex % palette.size].copy(alpha = alpha)
            when (p.glyph) {
                ParticleGlyph.DOT -> {
                    drawCircle(
                        color = baseColor,
                        radius = p.lengthDp.dp.toPx() * 0.5f,
                        center = Offset(cx, cy),
                    )
                }
                ParticleGlyph.ORBIT_RING -> {
                    drawCircle(
                        color = baseColor,
                        radius = p.lengthDp.dp.toPx() * 0.5f,
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
                ParticleGlyph.CAPSULE -> {
                    val rotShift = cos(t * p.swayRadPerSec + p.swayPhase) * 14f
                    val lenPx = p.lengthDp.dp.toPx()
                    val thickPx = p.thicknessDp.dp.toPx()
                    withTransform({
                        rotate(degrees = p.angleDeg + rotShift, pivot = Offset(cx, cy))
                    }) {
                        drawRoundRect(
                            color = baseColor,
                            topLeft = Offset(cx - lenPx * 0.5f, cy - thickPx * 0.5f),
                            size = Size(lenPx, thickPx),
                            cornerRadius = CornerRadius(thickPx * 0.5f, thickPx * 0.5f),
                        )
                    }
                }
            }
        }
    }
}

private const val MAX_TOUCH_ORBITS = 6
private const val CAPSULES_PER_ORBIT = 14
private const val ORBIT_LIFETIME_SEC = 0.88f

/**
 * Global non-intrusive `antigravity.google` Touch-Triggered Orbital Particle Swarm:
 * - Observes touch-down (taps) and drag trails via `PointerEventPass.Initial` WITHOUT consuming events.
 * - Spawns a swirling vortex ring of 14 Google-spectral micro-capsules orbiting around the exact touch coordinate.
 * - Zero idle CPU/GPU cost: `withFrameNanos` sleeps completely when no touch-orbit burst is active!
 */
@Composable
fun AntigravityTouchOrbitLayer(
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val accents = LocalPicTagAccents.current
    val burstX = remember { FloatArray(MAX_TOUCH_ORBITS) }
    val burstY = remember { FloatArray(MAX_TOUCH_ORBITS) }
    val burstAge = remember { FloatArray(MAX_TOUCH_ORBITS) { -1f } }
    val burstSeed = remember { FloatArray(MAX_TOUCH_ORBITS) }
    var writeCursor by remember { mutableIntStateOf(0) }
    var activeBursts by remember { mutableIntStateOf(0) }
    var frameTick by remember { mutableIntStateOf(0) }

    fun spawnOrbit(x: Float, y: Float, seedBias: Float) {
        val slot = writeCursor % MAX_TOUCH_ORBITS
        writeCursor++
        if (burstAge[slot] < 0f) activeBursts++
        burstX[slot] = x
        burstY[slot] = y
        burstAge[slot] = 0f
        burstSeed[slot] = seedBias
    }

    LaunchedEffect(enabled) {
        if (!enabled) {
            for (i in 0 until MAX_TOUCH_ORBITS) burstAge[i] = -1f
            activeBursts = 0
        }
    }

    LaunchedEffect(enabled, activeBursts > 0) {
        if (!enabled || activeBursts <= 0) return@LaunchedEffect
        var lastNanos = -1L
        while (activeBursts > 0 && enabled) {
            withFrameNanos { now ->
                if (lastNanos >= 0L) {
                    val dt = ((now - lastNanos) * 1e-9f).coerceIn(0f, 0.05f)
                    var alive = 0
                    for (i in 0 until MAX_TOUCH_ORBITS) {
                        val age = burstAge[i]
                        if (age >= 0f) {
                            val next = age + dt
                            if (next >= ORBIT_LIFETIME_SEC) {
                                burstAge[i] = -1f
                            } else {
                                burstAge[i] = next
                                alive++
                            }
                        }
                    }
                    activeBursts = alive
                    frameTick++
                }
                lastNanos = now
            }
        }
    }

    val palette = remember(accents) {
        arrayOf(
            accents.particleBlue,
            accents.particleViolet,
            accents.particleCoral,
            accents.particleAmber,
            accents.particleCyan,
        )
    }

    // Keep content() inside the exact same slot-table Box whether enabled is true or false
    // so toggling this setting never remounts NavHost / homePagerState back to page 0.
    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                    val tapSlop = viewConfiguration.touchSlop
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val active = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.size > 1 || (active.position - down.position).getDistance() > tapSlop) break
                        if (!active.pressed) {
                            if (active.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                spawnOrbit(active.position.x, active.position.y, (active.uptimeMillis % 360L).toFloat())
                            }
                            break
                        }
                    }
                }
            },
    ) {
        content()

        if (enabled && activeBursts > 0) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                // Read frameTick so Canvas redraws at native 60Hz–144Hz only while bursts exist
                val tick = frameTick
                if (tick < 0) return@Canvas

                val minRadiusPx = 8.dp.toPx()
                val maxRadiusPx = 46.dp.toPx()
                val floatLiftPx = 18.dp.toPx()
                val baseLenPx = 9.5.dp.toPx()
                val baseThickPx = 3.1.dp.toPx()
                val twoPi = (2.0 * PI).toFloat()

                for (slot in 0 until MAX_TOUCH_ORBITS) {
                    val age = burstAge[slot]
                    if (age < 0f) continue
                    val p = (age / ORBIT_LIFETIME_SEC).coerceIn(0f, 1f)
                    // Fast spring-like expansion then gentle hover
                    val easeOut = 1f - (1f - p) * (1f - p) * (1f - p)
                    val fade = when {
                        p < 0.12f -> p / 0.12f
                        else -> (1f - (p - 0.12f) / 0.88f).let { it * it }
                    }
                    val cxCenter = burstX[slot]
                    val cyCenter = burstY[slot] - easeOut * floatLiftPx
                    val seedRad = burstSeed[slot] * (PI.toFloat() / 180f)
                    val swirlRad = easeOut * 2.4f // ~138 deg weightless orbital swirl

                    for (k in 0 until CAPSULES_PER_ORBIT) {
                        val ringLayer = if (k % 2 == 0) 1.0f else 0.64f
                        val baseTheta = seedRad + (k.toFloat() / CAPSULES_PER_ORBIT) * twoPi
                        val theta = baseTheta + swirlRad * (if (k % 2 == 0) 1f else -0.75f)
                        val radius = (minRadiusPx + easeOut * maxRadiusPx) * ringLayer
                        val px = cxCenter + cos(theta) * radius
                        val py = cyCenter + sin(theta) * radius
                        val tangentDeg = (theta * (180f / PI.toFloat())) + 90f
                        val scale = (1f - p * 0.35f) * (if (k % 2 == 0) 1f else 0.82f)
                        val len = baseLenPx * scale
                        val thick = baseThickPx * scale
                        val color = palette[(k + slot) % palette.size]
                            .copy(alpha = (0.88f * fade).coerceIn(0f, 1f))

                        withTransform({
                            rotate(degrees = tangentDeg, pivot = Offset(px, py))
                        }) {
                            drawRoundRect(
                                color = color,
                                topLeft = Offset(px - len * 0.5f, py - thick * 0.5f),
                                size = Size(len, thick),
                                cornerRadius = CornerRadius(thick * 0.5f, thick * 0.5f),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dynamic Orbiting Spectral Border Modifier (`antigravity.google` / Google AI Mode style):
 * - Caches a single native `SweepGradient` + `Matrix` in `drawWithCache` (ZERO per-frame heap allocations!).
 * - Advances smoothly at any refresh rate (60Hz–144Hz) via `withFrameNanos`, pausing automatically when `active == false`.
 */
internal fun Modifier.orbitingPrismaticBorder(
    active: Boolean = true,
    strokeWidth: Dp = 1.8.dp,
    cornerRadius: Dp = 999.dp,
    speedDegPerSec: Float = 82f,
    alpha: Float = 0.95f,
): Modifier = composed {
    val accents = LocalPicTagAccents.current
    var angleDeg by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var lastNanos = -1L
        var elapsed = 0f
        while (true) {
            androidx.compose.animation.core.withInfiniteAnimationFrameNanos { now ->
                if (lastNanos >= 0L) {
                    val dt = ((now - lastNanos) * 1e-9f).coerceIn(0f, 0.05f)
                    elapsed += dt
                    if (elapsed >= PARTICLE_FRAME_BUDGET_SEC) {
                        angleDeg = (angleDeg + elapsed * speedDegPerSec) % 360f
                        elapsed = 0f
                    }
                }
                lastNanos = now
            }
        }
    }

    val ringColors = remember(accents, alpha) {
        intArrayOf(
            accents.particleBlue.copy(alpha = alpha).toArgb(),
            accents.particleViolet.copy(alpha = alpha).toArgb(),
            accents.particleCoral.copy(alpha = alpha).toArgb(),
            accents.particleAmber.copy(alpha = alpha).toArgb(),
            accents.particleCyan.copy(alpha = alpha).toArgb(),
            accents.particleBlue.copy(alpha = alpha).toArgb(),
        )
    }

    this.drawWithCache {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val strokePx = strokeWidth.toPx()
        val halfStroke = strokePx * 0.5f
        val maxRadius = (minOf(w, h) * 0.5f).coerceAtLeast(0f)
        val radiusPx = cornerRadius.toPx().coerceAtMost(maxRadius)
        val sweep = SweepGradient(cx, cy, ringColors, null)
        val shaderMatrix = Matrix()
        val brush = ShaderBrush(sweep)

        onDrawWithContent {
            drawContent()
            if (w > strokePx && h > strokePx) {
                shaderMatrix.setRotate(angleDeg, cx, cy)
                sweep.setLocalMatrix(shaderMatrix)
                drawRoundRect(
                    brush = brush,
                    topLeft = Offset(halfStroke, halfStroke),
                    size = Size(w - strokePx, h - strokePx),
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                    style = Stroke(width = strokePx),
                )
            }
        }
    }
}

@Composable
internal fun MechaHairline() {
    HorizontalDivider(
        thickness = 0.75.dp,
        color = LocalPicTagAccents.current.divider,
    )
}

/** Crisp spectral gradient pill accent beside section headings. */
@Composable
internal fun AccentBar(modifier: Modifier = Modifier) {
    val accents = LocalPicTagAccents.current
    Box(
        modifier = modifier
            .width(4.5.dp)
            .height(18.dp)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(accents.particleBlue, accents.particleViolet, accents.particleCyan),
                ),
            ),
    )
}

@Composable
internal fun accentBorderBrush(alpha: Float = 0.75f): Brush {
    val accents = LocalPicTagAccents.current
    return Brush.linearGradient(
        listOf(
            accents.particleBlue.copy(alpha = 0.42f * alpha),
            accents.divider.copy(alpha = alpha),
            accents.particleViolet.copy(alpha = 0.38f * alpha),
        ),
    )
}

@Composable
internal fun prismaticBorderBrush(alpha: Float = 0.85f): Brush {
    val accents = LocalPicTagAccents.current
    return Brush.linearGradient(
        listOf(
            accents.particleBlue.copy(alpha = 0.75f * alpha),
            accents.particleViolet.copy(alpha = 0.70f * alpha),
            accents.particleCoral.copy(alpha = 0.58f * alpha),
            accents.particleCyan.copy(alpha = 0.68f * alpha),
        ),
    )
}

/**
 * Editorial Google Antigravity Masthead:
 * - Pairs Precision Monospace overline kicker (`ZERO-G // VAULT`), Heavy Display Sans title,
 * Italic Editorial Serif subtitle, and a tabular monospace counter badge.
 * - Uses smooth continuous scroll parallax (zero item-boundary stutter!).
 */
@Composable
internal fun AntigravityMasthead(
    overline: String,
    title: String,
    editorialSubtitle: String? = null,
    badgeText: String? = null,
    activeParticles: Boolean = true,
    parallaxPxProvider: (() -> Float)? = null,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val accents = LocalPicTagAccents.current

    Box(modifier = modifier.fillMaxWidth()) {
        AntigravityParticleField(
            modifier = Modifier.matchParentSize(),
            intensity = 0.95f,
            active = activeParticles,
            parallaxPxProvider = parallaxPxProvider,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 18.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(accents.particleCyan, accents.particleBlue),
                            ),
                        ),
                )
                Text(
                    text = overline,
                    style = PicTagType.monoKicker,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.90f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(3.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (badgeText != null) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(
                                    0.75.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.82f),
                                ),
                            ) {
                                Text(
                                    text = badgeText,
                                    style = PicTagType.monoNumber.copy(brush = spectralTextBrush()),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    if (!editorialSubtitle.isNullOrBlank()) {
                        Text(
                            text = editorialSubtitle,
                            style = PicTagType.editorialSubtitle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                }
                if (actions != null) {
                    Surface(
                        shape = CircleShape,
                        color = accents.glass,
                        border = BorderStroke(
                            0.75.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.82f),
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            content = actions,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Material 3 Expressive Segmented Sliding-Pill Control with Condensed Capsule Typography.
 */
@Composable
internal fun <T> AntigravitySegmentedTrack(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return
    val selectedIdx = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val animatedIdx by animateFloatAsState(
        targetValue = selectedIdx.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "segmentSlide",
    )

    Surface(
        modifier = modifier.height(36.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .padding(3.dp)
                .fillMaxHeight(),
        ) {
            val count = options.size
            val itemWidth = maxWidth / count
            val itemWidthPx = with(LocalDensity.current) { itemWidth.toPx() }

            Box(
                modifier = Modifier
                    .width(itemWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        translationX = animatedIdx * itemWidthPx
                    }
                    .clip(CircleShape)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f),
                            ),
                        ),
                    ),
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                options.forEachIndexed { idx, (value, label) ->
                    val isSelected = idx == selectedIdx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.RadioButton,
                            ) { onSelect(value) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = PicTagType.condensedPill,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Antigravity Liftoff Floating Action Capsule with Dynamic Orbiting Spectral Rainbow Border!
 */
@Composable
internal fun AntigravityLiftoffFab(
    icon: ImageVector,
    text: String,
    expanded: Boolean,
    onClick: () -> Unit,
    activeOrbit: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val accents = LocalPicTagAccents.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "liftoffFabScale",
    )

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = CircleShape,
        color = accents.ctaContainer,
        contentColor = accents.ctaContent,
        shadowElevation = 10.dp,
        modifier = modifier
            .height(54.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .orbitingPrismaticBorder(
                active = activeOrbit,
                strokeWidth = 2.2.dp,
                cornerRadius = 999.dp,
                speedDegPerSec = 95f,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (expanded) 20.dp else 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = text,
                modifier = Modifier.size(22.dp),
            )
            AnimatedVisibility(visible = expanded) {
                Row {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Reusable Full-Width / Inline Action Pill Button with Dynamic Orbiting Rainbow Border!
 */
@Composable
internal fun PrismaticActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    activeOrbit: Boolean = true,
) {
    val accents = LocalPicTagAccents.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.95f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "prismaticBtnScale",
    )

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = CircleShape,
        color = if (enabled) accents.ctaContainer else accents.ctaContainer.copy(alpha = 0.35f),
        contentColor = if (enabled) accents.ctaContent else accents.ctaContent.copy(alpha = 0.5f),
        modifier = modifier
            .height(48.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .orbitingPrismaticBorder(
                active = enabled && activeOrbit,
                strokeWidth = 2.dp,
                cornerRadius = 999.dp,
                speedDegPerSec = 88f,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

internal data class HomeTabSpec(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

internal const val HOME_PAGE_COUNT = 4
internal val HomeTabs = listOf(
    HomeTabSpec("图库", Icons.Filled.PhotoLibrary, Icons.Outlined.PhotoLibrary),
    HomeTabSpec("收藏", Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder),
    HomeTabSpec("相册", Icons.Filled.Collections, Icons.Outlined.Collections),
    HomeTabSpec("设置", Icons.Filled.Settings, Icons.Outlined.Settings),
)

/**
 * Antigravity Liquid-Mercury Floating Capsule Dock:
 * - Zero recompositions during swipe: reads `pageProgressProvider` inside `graphicsLayer`.
 * - Active capsule stretches horizontally like liquid mercury mid-flight.
 */
@Composable
internal fun MechaBottomNav(
    currentPage: Int,
    onSelectPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    pageProgressProvider: (() -> Float)? = null,
) {
    val accents = LocalPicTagAccents.current
    val fallbackProgress by animateFloatAsState(
        targetValue = currentPage.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "fallbackDockSlide",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 376.dp)
                .fillMaxWidth(),
            shape = CircleShape,
            color = accents.glass,
            shadowElevation = 10.dp,
            border = BorderStroke(
                0.75.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f),
            ),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(62.dp)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
            ) {
                val tabWidth = maxWidth / HOME_PAGE_COUNT
                val tabWidthPx = with(LocalDensity.current) { tabWidth.toPx() }

                Box(
                    modifier = Modifier
                        .width(tabWidth)
                        .fillMaxHeight()
                        .graphicsLayer {
                            val progress = (pageProgressProvider?.invoke() ?: fallbackProgress)
                                .coerceIn(0f, (HOME_PAGE_COUNT - 1).toFloat())
                            val frac = progress - progress.toInt().toFloat()
                            val stretch = sin(frac * PI).toFloat()
                            translationX = progress * tabWidthPx
                            scaleX = 1f + stretch * 0.26f
                            scaleY = 1f - stretch * 0.08f
                        }
                        .padding(horizontal = 3.dp, vertical = 2.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primaryContainer,
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.96f),
                                ),
                            ),
                        ),
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HomeTabs.forEachIndexed { index, tab ->
                        AntigravityNavItem(
                            selected = currentPage == index,
                            spec = tab,
                            isFavoriteTab = index == 1,
                            onClick = { onSelectPage(index) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AntigravityNavItem(
    selected: Boolean,
    spec: HomeTabSpec,
    isFavoriteTab: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accents = LocalPicTagAccents.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.88f
            selected -> 1.08f
            else -> 1f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "navItemScale",
    )
    val liftPx by animateFloatAsState(
        targetValue = if (selected) -3f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "navZeroGLift",
    )
    val iconColor by animateColorAsState(
        targetValue = when {
            selected && isFavoriteTab -> accents.favorite
            selected -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(PicTagTokens.motionFast),
        label = "navIconColor",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(PicTagTokens.motionFast),
        label = "navLabelColor",
    )

    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = if (selected) spec.selectedIcon else spec.unselectedIcon,
            contentDescription = spec.label,
            tint = iconColor,
            modifier = Modifier
                .size(21.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationY = liftPx
                },
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = spec.label,
            color = labelColor,
            style = PicTagType.condensedPill.copy(fontSize = 11.sp),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
internal fun AnimatedTagCountSlider(
    value: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accents = LocalPicTagAccents.current
    val unlimited = MAX_NUMBERED_TAG_LIMIT + 1
    val targetInt = value.asAutomaticTagLimit().takeIf { it > 0 } ?: unlimited
    val commit by rememberUpdatedState(onValueChange)
    var isDragging by remember { mutableStateOf(false) }
    var dragFloat by remember { mutableFloatStateOf(targetInt.toFloat()) }
    var selectedInt by remember { mutableIntStateOf(targetInt) }
    var showPresets by remember { mutableStateOf(false) }
    // DataStore echoes asynchronously. Keep the thumb at the user's committed value in the meantime.
    LaunchedEffect(targetInt) { selectedInt = targetInt }

    fun commitPosition(step: Int): Boolean {
        val next = step.coerceIn(1, unlimited)
        if (next == selectedInt) return false
        selectedInt = next
        commit(next.asAutomaticTagLimit())
        return true
    }

    val animatedVal by animateFloatAsState(
        targetValue = if (isDragging) dragFloat else selectedInt.toFloat(),
        animationSpec = spring(
            dampingRatio = if (isDragging) 0.88f else 0.76f,
            stiffness = if (isDragging) Spring.StiffnessHigh else Spring.StiffnessMediumLow,
        ),
        label = "tagCountSliderVal",
    )
    val thumbScale by animateFloatAsState(
        targetValue = if (isDragging) 1.28f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "tagCountThumbScale",
    )
    val haloAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0.28f else 0f,
        animationSpec = tween(150),
        label = "tagCountHalo",
    )

    val position = if (isDragging) dragFloat.roundToInt() else selectedInt
    val caption = if (position >= unlimited) "不设上限" else "$position 个"
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val primaryColor = MaterialTheme.colorScheme.primary
    val presetTickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
    val thumbCenterColor = MaterialTheme.colorScheme.surface

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "标签数量上限",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box {
                Box(
                    modifier = Modifier
                        .testTag("automatic-tag-limit-presets")
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClickLabel = "选择标签数量上限") {
                            showPresets = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = primaryColor.copy(alpha = 0.14f),
                        border = BorderStroke(0.75.dp, primaryColor.copy(alpha = 0.35f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 7.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(caption, style = PicTagType.monoNumber, color = primaryColor)
                            Icon(
                                Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = primaryColor,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
                DropdownMenu(expanded = showPresets, onDismissRequest = { showPresets = false }) {
                    listOf(8, 12, 18, 26, MAX_NUMBERED_TAG_LIMIT, unlimited).forEach { preset ->
                        DropdownMenuItem(
                            text = { Text(if (preset == unlimited) "不设上限" else "$preset 个") },
                            modifier = Modifier.testTag("automatic-tag-limit-preset-$preset"),
                            onClick = {
                                commitPosition(preset)
                                showPresets = false
                            },
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("automatic-tag-limit")
                .semantics {
                    contentDescription = "标签数量上限"
                    stateDescription = caption
                    setProgress { next -> commitPosition(next.roundToInt()) }
                }
                .progressSemantics(position.toFloat(), 1f..unlimited.toFloat(), unlimited - 2)
                .pointerInput(Unit) {
                    val padPx = 12.dp.toPx()
                    fun positionAt(x: Float): Float {
                        val usable = (size.width - padPx * 2f).coerceAtLeast(1f)
                        val fraction = ((x - padPx) / usable).coerceIn(0f, 1f)
                        return 1f + fraction * MAX_NUMBERED_TAG_LIMIT
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) break
                                if (!isDragging) {
                                    // Let the Settings/Import list scroll vertically while this slider is under the finger.
                                    val dx = kotlin.math.abs(change.position.x - down.position.x)
                                    val dy = kotlin.math.abs(change.position.y - down.position.y)
                                    if (dy > viewConfiguration.touchSlop && dy > dx) break
                                    if (dx > viewConfiguration.touchSlop) isDragging = true
                                }
                                if (!change.pressed) {
                                    change.consume()
                                    commitPosition(positionAt(change.position.x).roundToInt())
                                    break
                                }
                                if (isDragging) {
                                    dragFloat = positionAt(change.position.x)
                                    change.consume()
                                }
                            }
                        } finally {
                            isDragging = false
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pad = 12.dp.toPx()
                val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                val cy = size.height / 2f
                val trackH = 8.dp.toPx()
                val frac = ((animatedVal - 1f) / MAX_NUMBERED_TAG_LIMIT).coerceIn(0f, 1f)
                val thumbX = pad + usable * frac

                drawRoundRect(
                    color = surfaceColor,
                    topLeft = Offset(pad, cy - trackH / 2f),
                    size = Size(usable, trackH),
                    cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
                )

                listOf(18, 26, MAX_NUMBERED_TAG_LIMIT).forEach { preset ->
                    val pFrac = (preset - 1f) / MAX_NUMBERED_TAG_LIMIT
                    val tx = pad + usable * pFrac
                    drawCircle(
                        color = presetTickColor,
                        radius = 2.dp.toPx(),
                        center = Offset(tx, cy),
                    )
                }

                val activeW = (thumbX - pad).coerceAtLeast(trackH)
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        listOf(
                            accents.particleBlue,
                            accents.particleViolet,
                            accents.particleCyan,
                        ),
                    ),
                    topLeft = Offset(pad, cy - trackH / 2f),
                    size = Size(activeW.coerceAtMost(usable), trackH),
                    cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
                )

                val thumbRadius = 9.5.dp.toPx() * thumbScale
                if (haloAlpha > 0.01f) {
                    drawCircle(
                        color = accents.particleViolet.copy(alpha = haloAlpha),
                        radius = thumbRadius * 1.85f,
                        center = Offset(thumbX, cy),
                    )
                }
                drawCircle(
                    color = primaryColor,
                    radius = thumbRadius,
                    center = Offset(thumbX, cy),
                )
                drawCircle(
                    color = thumbCenterColor,
                    radius = thumbRadius * 0.44f,
                    center = Offset(thumbX, cy),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "1",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
            Text(
                "不限",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
    }
}

@Composable
internal fun AntigravityProgressBar(
    progress: Float?,
    paused: Boolean = false,
    height: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    val accents = LocalPicTagAccents.current
    val indeterminate = progress == null && !paused
    val animatedFraction by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = spring(
            dampingRatio = 0.88f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "agProgressFraction",
    )
    val transition = rememberInfiniteTransition(label = "agProgressSweep")
    val sweep by transition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "agProgressSweepPos",
    )
    val shimmerAlpha by transition.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.65f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "agProgressGlow",
    )
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val activeBrush = remember(paused, accents.particleBlue, accents.particleCyan, accents.particleViolet) {
        if (paused) {
            Brush.horizontalGradient(
                listOf(Color(0xFFF59E0B), Color(0xFFFBBF24)),
            )
        } else {
            Brush.horizontalGradient(
                listOf(accents.particleBlue, accents.particleCyan, accents.particleViolet),
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(trackColor),
    ) {
        if (indeterminate) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val barW = maxWidth * 0.36f
                val maxTravelPx = with(LocalDensity.current) { (maxWidth - barW).coerceAtLeast(0.dp).toPx() }
                val totalRangePx = with(LocalDensity.current) { maxWidth.toPx() }
                val offsetPx = sweep * totalRangePx
                Box(
                    modifier = Modifier
                        .width(barW)
                        .fillMaxHeight()
                        .graphicsLayer {
                            translationX = offsetPx.coerceIn(-totalRangePx * 0.36f, maxTravelPx + totalRangePx * 0.2f)
                        }
                        .clip(CircleShape)
                        .background(activeBrush),
                )
            }
        } else if (animatedFraction > 0.002f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedFraction)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(activeBrush),
            ) {
                if (!paused) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 1.dp)
                            .size((height - 2.dp).coerceAtLeast(4.dp))
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = shimmerAlpha)),
                    )
                }
            }
        }
    }
}

@Composable
internal fun TaggingProgressHudCard(
    state: TransferUiState,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accents = LocalPicTagAccents.current
    val progress = state.displayFraction
    val pct = progress?.let { (it * 100f).toInt() }
    val stopping = state.phase == "cancelling"
    val phaseBadge = when {
        stopping -> "正在停止"
        state.paused -> "已暂停"
        state.phase == "prepare" -> "准备模型"
        state.phase == "stage2" -> "语义搜图"
        state.phase == "stage3" -> "兽人细节"
        else -> "AI 打标"
    }
    val dotColor = if (state.paused) Color(0xFFF59E0B) else accents.particleCyan
    val borderBrush = if (state.paused) {
        Brush.linearGradient(
            listOf(Color(0xFFF59E0B).copy(alpha = 0.55f), Color(0xFFFBBF24).copy(alpha = 0.35f)),
        )
    } else {
        prismaticBorderBrush(0.75f)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MechaCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, borderBrush),
        tonalElevation = 4.dp,
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Surface(
                    shape = CircleShape,
                    color = if (state.paused) {
                        Color(0xFFF59E0B).copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                    },
                ) {
                    Text(
                        text = phaseBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.paused) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                if (state.total > 0) {
                    Text(
                        text = "${state.processed} / ${state.total}",
                        style = PicTagType.monoNumber.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (state.failedCount > 0) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Text(
                            text = "失败 ${state.failedCount} 项",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (!state.paused && !state.etaText.isNullOrBlank()) {
                    Text(
                        text = "剩余 ${state.etaText}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (pct != null) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        Text(
                            text = "$pct%",
                            style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                            fontWeight = FontWeight.Bold,
                            color = if (state.paused) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            AntigravityProgressBar(
                progress = progress,
                paused = state.paused || stopping,
                height = 9.dp,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val detailText = buildString {
                    val stageStr = state.stage.ifBlank { state.label }
                    if (stageStr.isNotBlank()) append(stageStr)
                    if (state.currentFileName.isNotBlank() &&
                        state.currentFileName != stageStr &&
                        state.phase != "prepare"
                    ) {
                        if (isNotEmpty()) append(" · ")
                        append(state.currentFileName)
                    }
                }.ifBlank { "正在离线识别标签…" }
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                Surface(
                    onClick = onTogglePause,
                    enabled = !stopping,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            if (state.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            if (state.paused) "继续" else "暂停",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }

                Surface(
                    onClick = onStop,
                    enabled = !stopping,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            Icons.Default.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            "结束",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransferProgressHudCard(
    state: TransferUiState,
    fallbackTitle: String,
    modifier: Modifier = Modifier,
) {
    val progress = state.displayFraction
    val pct = progress?.let { (it * 100f).toInt() }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MechaCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, prismaticBorderBrush(0.55f)),
        tonalElevation = 4.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = state.label.ifBlank { fallbackTitle },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (pct != null) {
                    Text(
                        text = "$pct%",
                        style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            AntigravityProgressBar(
                progress = progress,
                height = 7.dp,
            )
        }
    }
}

@Composable
internal fun AtelierTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                } else {
                    Spacer(Modifier.width(8.dp))
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
            HorizontalDivider(
                thickness = 0.75.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            )
        }
    }
}
