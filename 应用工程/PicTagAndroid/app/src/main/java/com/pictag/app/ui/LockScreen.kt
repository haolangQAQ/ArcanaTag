package com.pictag.app.ui

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MAX_PIN_LENGTH = 12
private const val MIN_PIN_LENGTH = 4

object BiometricHelper {
    @Suppress("DEPRECATION")
    fun isBiometricAvailable(context: Context): Boolean {
        val manager = context.getSystemService(BiometricManager::class.java) ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK,
                ) == BiometricManager.BIOMETRIC_SUCCESS
            } else {
                manager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            }
        }.getOrDefault(false)
    }

    fun promptBiometric(
        context: Context,
        onSuccess: () -> Unit,
        onFailureOrCancel: () -> Unit = {},
    ): CancellationSignal? {
        if (!isBiometricAvailable(context)) {
            onFailureOrCancel()
            return null
        }
        val signal = CancellationSignal()
        val prompt = BiometricPrompt.Builder(context)
            .setTitle("解锁 ArcanaTag 加密图库")
            .setSubtitle("验证指纹或面容进入真实图库")
            .setNegativeButton("使用数字密码", context.mainExecutor) { _, _ ->
                onFailureOrCancel()
            }
            .build()
        prompt.authenticate(
            signal,
            context.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onFailureOrCancel()
                }
            },
        )
        return signal
    }
}

/**
 * Antigravity Interactive Zero-G Portal LockScreen:
 * - Full-screen touch-reactive constellation & capsule field with key-tap gravitational ripples.
 * - Triple-orbit counter-rotating prismatic gyroscope emblem that accelerates with kinetic spin on every key tap.
 * - Morphing glowing PIN capsules and sculpted frosted glass circular keypad.
 */
@Composable
fun LockScreen(
    failedAttempts: Int = 0,
    lockedUntilMs: Long = 0L,
    biometricEnabled: Boolean = false,
    onBiometricRequest: (() -> Unit)? = null,
    onUnlock: (String) -> Boolean,
) {
    val accents = LocalPicTagAccents.current
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var errorTick by remember { mutableStateOf(0) }
    var remainingSec by remember { mutableStateOf(0) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var keyPulseCenter by remember { mutableStateOf<Offset?>(null) }
    val lockedOut = remainingSec > 0
    val haptics = LocalHapticFeedback.current
    val shake = remember { Animatable(0f) }
    val spinBoost = remember { Animatable(0f) }

    val infinite = rememberInfiniteTransition(label = "lockOrbit")
    val orbitAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 13000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orbitDeg",
    )

    fun triggerKineticPulse() {
        scope.launch {
            spinBoost.animateTo(
                spinBoost.value + 42f,
                spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
            )
        }
        if (boxSize.width > 0 && boxSize.height > 0) {
            scope.launch {
                keyPulseCenter = Offset(boxSize.width * 0.5f, boxSize.height * 0.28f)
                delay(180)
                keyPulseCenter = null
            }
        }
    }

    LaunchedEffect(biometricEnabled, lockedUntilMs) {
        if (biometricEnabled && onBiometricRequest != null && System.currentTimeMillis() >= lockedUntilMs) {
            onBiometricRequest()
        }
    }

    LaunchedEffect(lockedUntilMs) {
        while (true) {
            val leftMs = lockedUntilMs - System.currentTimeMillis()
            if (leftMs <= 0L) {
                remainingSec = 0
                break
            }
            remainingSec = ((leftMs + 999L) / 1000L).toInt()
            delay(250)
        }
    }

    LaunchedEffect(errorTick) {
        if (errorTick == 0) return@LaunchedEffect
        listOf(20f, -15f, 11f, -6f, 0f).forEach { shake.animateTo(it, tween(45)) }
    }

    fun submit() {
        if (lockedOut) return
        if (pin.isEmpty()) {
            error = true
            errorTick++
            return
        }
        if (!onUnlock(pin)) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            error = true
            errorTick++
            pin = ""
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .background(MaterialTheme.colorScheme.background),
    ) {
        MechaAmbientBackdrop()
        AntigravityParticleField(
            modifier = Modifier.fillMaxSize(),
            intensity = 1.0f,
            interactive = true,
            impulsePoint = keyPulseCenter,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = PicTagTokens.xl, vertical = PicTagTokens.l),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                // Triple-Orbit Prismatic Gyroscope Emblem
                Box(
                    modifier = Modifier.size(110.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height
                        val outerStroke = 2.2.dp.toPx()
                        val midInset = 9.dp.toPx()
                        val innerInset = 17.dp.toPx()

                        rotate(orbitAngle + spinBoost.value) {
                            drawArc(
                                brush = Brush.sweepGradient(
                                    listOf(
                                        Color.Transparent,
                                        accents.particleBlue.copy(alpha = 0.85f),
                                        accents.particleCyan.copy(alpha = 0.78f),
                                        Color.Transparent,
                                    ),
                                ),
                                startAngle = 15f,
                                sweepAngle = 210f,
                                useCenter = false,
                                style = Stroke(width = outerStroke, cap = StrokeCap.Round),
                            )
                        }
                        rotate(-(orbitAngle * 1.35f + spinBoost.value * 0.8f)) {
                            drawArc(
                                brush = Brush.sweepGradient(
                                    listOf(
                                        Color.Transparent,
                                        accents.particleViolet.copy(alpha = 0.80f),
                                        accents.particleCoral.copy(alpha = 0.65f),
                                        Color.Transparent,
                                    ),
                                ),
                                startAngle = 140f,
                                sweepAngle = 185f,
                                useCenter = false,
                                topLeft = Offset(midInset, midInset),
                                size = Size(w - midInset * 2f, h - midInset * 2f),
                                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                        rotate(orbitAngle * 0.75f + spinBoost.value * 0.5f) {
                            drawArc(
                                color = accents.particleCyan.copy(alpha = 0.42f),
                                startAngle = 260f,
                                sweepAngle = 95f,
                                useCenter = false,
                                topLeft = Offset(innerInset, innerInset),
                                size = Size(w - innerInset * 2f, h - innerInset * 2f),
                                style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier.size(64.dp),
                        shape = CircleShape,
                        color = accents.glass,
                        border = BorderStroke(1.2.dp, prismaticBorderBrush(0.9f)),
                        shadowElevation = 10.dp,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = if (error || lockedOut) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(PicTagTokens.l))
                Text(
                    "00 // ZERO-G ENCRYPTED VAULT",
                    style = PicTagType.monoKicker,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.90f),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "ArcanaTag",
                    style = MaterialTheme.typography.displayMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    when {
                        lockedOut -> "输错次数过多（$failedAttempts 次），请 $remainingSec 秒后重试"
                        error && failedAttempts >= 3 -> "密码不正确（已连续错误 $failedAttempts 次）"
                        error -> "密码不正确，请重试"
                        else -> "Private Offline Atelier · 输入密码进入加密空间"
                    },
                    style = if (error || lockedOut) MaterialTheme.typography.bodyMedium else PicTagType.editorialSubtitle,
                    color = if (error || lockedOut) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(PicTagTokens.xl))

                // Morphing Zero-G PIN Capsules
                Row(
                    modifier = Modifier
                        .offset { IntOffset(shake.value.dp.roundToPx(), 0) }
                        .heightIn(min = 24.dp)
                        .semantics { contentDescription = "已输入 ${pin.length} 位" },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val slots = maxOf(MIN_PIN_LENGTH, pin.length)
                    repeat(slots) { index ->
                        val filled = index < pin.length
                        val pillWidth by animateDpAsState(
                            targetValue = if (filled) 24.dp else 12.dp,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                            label = "pinCapsuleWidth",
                        )
                        val dotColor by animateColorAsState(
                            targetValue = when {
                                error -> MaterialTheme.colorScheme.error.copy(alpha = if (filled) 1f else 0f)
                                filled -> MaterialTheme.colorScheme.primary
                                else -> Color.Transparent
                            },
                            animationSpec = tween(PicTagTokens.motionFast),
                            label = "pinDotColor",
                        )
                        Box(
                            modifier = Modifier
                                .width(pillWidth)
                                .height(12.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                                .border(
                                    1.5.dp,
                                    when {
                                        error -> MaterialTheme.colorScheme.error
                                        filled -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                                    },
                                    CircleShape,
                                ),
                        )
                    }
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .widthIn(max = 336.dp)
                    .fillMaxWidth(),
            ) {
                val keySize = ((maxWidth - 48.dp) / 3).coerceAtMost(78.dp)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9")).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            row.forEach { digit ->
                                PinKey(size = keySize, label = digit, enabled = !lockedOut) {
                                    if (!lockedOut && pin.length < MAX_PIN_LENGTH) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        triggerKineticPulse()
                                        pin += digit
                                        error = false
                                    }
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        PinKey(
                            size = keySize,
                            icon = Icons.AutoMirrored.Filled.Backspace,
                            description = "删除一位",
                            filled = false,
                            enabled = !lockedOut && pin.isNotEmpty(),
                        ) {
                            pin = pin.dropLast(1)
                            error = false
                        }
                        PinKey(size = keySize, label = "0", enabled = !lockedOut) {
                            if (!lockedOut && pin.length < MAX_PIN_LENGTH) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                triggerKineticPulse()
                                pin += "0"
                                error = false
                            }
                        }
                        PinKey(
                            size = keySize,
                            icon = Icons.Default.Check,
                            description = "解锁",
                            accent = true,
                            enabled = !lockedOut && pin.isNotEmpty(),
                        ) { submit() }
                    }
                }
            }
            if (biometricEnabled && onBiometricRequest != null && !lockedOut) {
                Spacer(Modifier.height(14.dp))
                Surface(
                    onClick = onBiometricRequest,
                    shape = CircleShape,
                    color = accents.glass,
                    border = BorderStroke(1.dp, prismaticBorderBrush(0.75f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Default.Fingerprint,
                            contentDescription = "指纹或面容解锁",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            "指纹 / 面容快捷解锁",
                            style = PicTagType.condensedPill,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(PicTagTokens.l))
        }
    }
}

@Composable
private fun PinKey(
    size: androidx.compose.ui.unit.Dp,
    label: String? = null,
    icon: ImageVector? = null,
    description: String? = null,
    filled: Boolean = true,
    accent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val accents = LocalPicTagAccents.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.88f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "keyPress",
    )
    val container = when {
        accent && enabled -> accents.ctaContainer
        accent -> accents.ctaContainer.copy(alpha = 0.25f)
        filled && pressed -> MaterialTheme.colorScheme.surfaceContainerHigh
        filled -> accents.glass
        else -> Color.Transparent
    }
    val content = when {
        accent && enabled -> accents.ctaContent
        accent -> accents.ctaContent.copy(alpha = 0.45f)
        enabled -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    }
    Box(
        modifier = Modifier
            .size(size)
            .aspectRatio(1f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(container)
            .then(
                when {
                    accent && enabled -> Modifier.orbitingPrismaticBorder(
                        active = true,
                        strokeWidth = 2.dp,
                        cornerRadius = 999.dp,
                        speedDegPerSec = 96f,
                    )
                    filled && !accent -> Modifier.border(1.dp, accentBorderBrush(0.75f), CircleShape)
                    else -> Modifier
                },
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { if (description != null) contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (label != null) {
            Text(
                label,
                fontSize = 25.sp,
                fontWeight = FontWeight.SemiBold,
                color = content,
            )
        } else if (icon != null) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
        }
    }
}
