package com.pictag.app.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
internal data class GyroTiltState(
    val rotationX: Float = 0f,
    val rotationY: Float = 0f,
    val shiftXFraction: Float = 0f,
    val shiftYFraction: Float = 0f,
)

/**
 * 低延迟 3D 陀螺仪视差控制器（#26 / #9）。
 *
 * 手感调校要点（第 3 批要求）：
 *  - **优先 `TYPE_GAME_ROTATION_VECTOR`**：不含磁力计，无罗盘漂移，响应更顺滑；
 *    不可用时回退 `TYPE_ROTATION_VECTOR`。
 *  - **进入图片记录初始姿态作为零点**，并带**缓慢自动回中阻尼**：
 *    躺着看手机时不会歪到一边。
 *  - **低通平滑滤波**（一阶 IIR），抑制抖动。
 *  - **最大偏转角限幅 ±18°**，输出归一化 (tiltX, tiltY) 供 AGSL 着色器使用。
 */
@Composable
internal fun rememberGyroParallax(
    enabled: Boolean,
    resetKey: Any? = Unit,
    maxDeg: Float = MAX_TILT_DEGREES,
): GyroTiltState {
    if (!enabled) return remember { GyroTiltState() }

    val context = LocalContext.current
    var rotX by remember(resetKey) { mutableFloatStateOf(0f) }
    var rotY by remember(resetKey) { mutableFloatStateOf(0f) }
    var shiftX by remember(resetKey) { mutableFloatStateOf(0f) }
    var shiftY by remember(resetKey) { mutableFloatStateOf(0f) }

    DisposableEffect(context, enabled, resetKey) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (sensorManager == null || sensor == null) {
            onDispose {}
        } else {
            val rotMatrix = FloatArray(9)
            val orientation = FloatArray(3)
            var basePitch = 0f
            var baseRoll = 0f
            var initialized = false
            var smoothX = 0f
            var smoothY = 0f

            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                    SensorManager.getOrientation(rotMatrix, orientation)
                    val pitch = Math.toDegrees(orientation[1].toDouble()).toFloat()
                    val roll = Math.toDegrees(orientation[2].toDouble()).toFloat()
                    if (!initialized) {
                        basePitch = pitch
                        baseRoll = roll
                        initialized = true
                        return
                    }
                    var dPitch = pitch - basePitch
                    var dRoll = roll - baseRoll
                    // 归一化 ±180° 环绕
                    if (dRoll > 180f) dRoll -= 360f else if (dRoll < -180f) dRoll += 360f
                    if (dPitch > 180f) dPitch -= 360f else if (dPitch < -180f) dPitch += 360f

                    // 缓慢自动回中阻尼：零点随偏转缓慢漂移，
                    // 躺着看手机时（持续单向倾斜）画面不会慢慢歪到一边。
                    basePitch += dPitch * RECENTER_RATE
                    baseRoll += dRoll * RECENTER_RATE

                    val targetRotX = (-dPitch * ROT_GAIN).coerceIn(-maxDeg, maxDeg)
                    val targetRotY = (dRoll * ROT_GAIN).coerceIn(-maxDeg, maxDeg)
                    // 一阶低通
                    smoothX += (targetRotX - smoothX) * SMOOTH_ALPHA
                    smoothY += (targetRotY - smoothY) * SMOOTH_ALPHA

                    rotX = smoothX
                    rotY = smoothY
                    shiftX = (smoothY / maxDeg).coerceIn(-1f, 1f)
                    shiftY = (-smoothX / maxDeg).coerceIn(-1f, 1f)
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            onDispose {
                sensorManager.unregisterListener(listener)
            }
        }
    }

    return GyroTiltState(
        rotationX = rotX,
        rotationY = rotY,
        shiftXFraction = shiftX,
        shiftYFraction = shiftY,
    )
}

/** 最大偏转角（度）。 */
internal const val MAX_TILT_DEGREES: Float = 18f

/** 旋转增益：传感器角度 → 视觉旋转角。 */
internal const val ROT_GAIN: Float = 0.42f

/** 低通滤波系数（越小越平滑、延迟越大）。 */
internal const val SMOOTH_ALPHA: Float = 0.16f

/** 自动回中速率：零点每帧向当前姿态靠拢的比例。 */
internal const val RECENTER_RATE: Float = 0.004f

/**
 * 纯函数版视差计算，便于单测（零点回中 + 限幅 + 平滑）。
 */
internal object GyroParallaxMath {
    /**
     * @param currentPitch 当前俯仰角
     * @param currentRoll  当前横滚角
     * @param basePitch    零点俯仰
     * @param baseRoll     零点横滚
     * @param smoothX      上一次的平滑旋转 X
     * @param smoothY      上一次的平滑旋转 Y
     */
    fun step(
        currentPitch: Float,
        currentRoll: Float,
        basePitch: Float,
        baseRoll: Float,
        smoothX: Float,
        smoothY: Float,
        maxDeg: Float = MAX_TILT_DEGREES,
        gain: Float = ROT_GAIN,
        alpha: Float = SMOOTH_ALPHA,
        recenter: Float = RECENTER_RATE,
    ): GyroStepResult {
        var dPitch = currentPitch - basePitch
        var dRoll = currentRoll - baseRoll
        if (dRoll > 180f) dRoll -= 360f else if (dRoll < -180f) dRoll += 360f
        if (dPitch > 180f) dPitch -= 360f else if (dPitch < -180f) dPitch += 360f

        val newBasePitch = basePitch + dPitch * recenter
        val newBaseRoll = baseRoll + dRoll * recenter

        val targetX = (-dPitch * gain).coerceIn(-maxDeg, maxDeg)
        val targetY = (dRoll * gain).coerceIn(-maxDeg, maxDeg)
        val nx = smoothX + (targetX - smoothX) * alpha
        val ny = smoothY + (targetY - smoothY) * alpha
        return GyroStepResult(
            basePitch = newBasePitch,
            baseRoll = newBaseRoll,
            smoothX = nx,
            smoothY = ny,
            shiftX = (ny / maxDeg).coerceIn(-1f, 1f),
            shiftY = (-nx / maxDeg).coerceIn(-1f, 1f),
        )
    }
}

internal data class GyroStepResult(
    val basePitch: Float,
    val baseRoll: Float,
    val smoothX: Float,
    val smoothY: Float,
    val shiftX: Float,
    val shiftY: Float,
)

/**
 * 归一化倾斜值（测试用）。
 */
internal fun normalizeTilt(deg: Float, maxDeg: Float = MAX_TILT_DEGREES): Float =
    (deg / maxDeg).coerceIn(-1f, 1f)

/** 把浮点角度规整到指定精度（测试用，避免浮点抖动）。 */
internal fun roundTilt(value: Float): Float = (value * 100f).roundToInt() / 100f

/** 判断当前偏移是否已回中（测试用）。 */
internal fun isRecentered(shift: Float, epsilon: Float = 0.02f): Boolean = abs(shift) < epsilon
