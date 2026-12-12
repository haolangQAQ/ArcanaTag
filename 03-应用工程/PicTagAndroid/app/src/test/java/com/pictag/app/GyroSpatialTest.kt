package com.pictag.app

import com.pictag.app.ui.GyroParallaxMath
import com.pictag.app.ui.MAX_TILT_DEGREES
import com.pictag.app.ui.RECENTER_RATE
import com.pictag.app.ui.ROT_GAIN
import com.pictag.app.ui.SMOOTH_ALPHA
import com.pictag.app.ui.SpatialMeshProjection
import com.pictag.app.ui.isRecentered
import com.pictag.app.ui.normalizeTilt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * #9 3D 空间 —— 陀螺仪手感与渲染参数单测。
 *
 * 覆盖：
 *  1. 零点回中（缓慢自动回中阻尼）
 *  2. ±18° 最大偏转角限幅
 *  3. 低通平滑（输出不跳变）
 *  4. 归一化倾斜对称性
 *  5. 3D 网格渲染参数常量
 */
class GyroSpatialTest {

    @Test
    fun `max tilt is 18 degrees`() {
        assertEquals(18f, MAX_TILT_DEGREES, 1e-4f)
    }

    @Test
    fun `tilt is clamped to max degrees`() {
        // 极端偏转：100 度
        var r = GyroParallaxMath.step(
            currentPitch = 0f,
            currentRoll = 100f,
            basePitch = 0f,
            baseRoll = 0f,
            smoothX = 0f,
            smoothY = 0f,
        )
        // 平滑后不可能一步到顶，但绝不能超过限幅
        assertTrue("smoothY 不得超过 ±18", r.smoothY <= MAX_TILT_DEGREES + 1e-3f)
        assertTrue("smoothX 不得超过 ±18", r.smoothX >= -MAX_TILT_DEGREES - 1e-3f)
        assertTrue("shift 必须归一化到 [-1,1]", r.shiftX in -1f..1f && r.shiftY in -1f..1f)
    }

    @Test
    fun `extreme tilt stays within clamp boundary`() {
        // 关闭回中阻尼，纯粹检验限幅：持续 90 度偏转应收敛到 ±18 的边界
        var smoothX = 0f
        var smoothY = 0f
        repeat(400) {
            val r = GyroParallaxMath.step(
                currentPitch = 0f,
                currentRoll = 90f,
                basePitch = 0f,
                baseRoll = 0f,
                smoothX = smoothX,
                smoothY = smoothY,
                recenter = 0f,
            )
            smoothX = r.smoothX
            smoothY = r.smoothY
        }
        assertTrue("持续偏转应收敛到限幅附近，实际 smoothY=$smoothY", abs(smoothY) > 12f)
        assertTrue("绝不能超过 ±18，实际 smoothY=$smoothY", abs(smoothY) <= MAX_TILT_DEGREES + 1e-3f)
    }

    @Test
    fun `recenter damping prevents runaway at sustained tilt`() {
        // 开启回中阻尼（默认），持续同一姿态时位移应收敛到一个有限的平衡值，
        // 而不是无限增长 —— 这正是"躺着看手机不会歪到一边"的机制。
        var smoothY = 0f
        var baseRoll = 0f
        var last = 0f
        repeat(3000) {
            val r = GyroParallaxMath.step(0f, 90f, 0f, baseRoll, 0f, smoothY)
            baseRoll = r.baseRoll
            smoothY = r.smoothY
            last = smoothY
        }
        assertTrue("有回中阻尼时位移必须有限，实际 $last", abs(last) <= MAX_TILT_DEGREES + 1e-3f)
        assertTrue("有回中阻尼时应明显小于无阻尼时的量级，实际 $last", abs(last) < 18f)
    }

    @Test
    fun `zero point drifts back so tilt recenters`() {
        // 模拟"躺着看手机"：姿态固定在 +10 度，但用户已经把设备摆平过一次。
        // 持续读取同一姿态，零点会缓慢靠过去，位移量随之收敛回 0。
        var basePitch = 0f
        var baseRoll = 0f
        var smoothX = 0f
        var smoothY = 0f
        var firstShift = 0f
        var lastShift = 0f
        repeat(3000) { i ->
            val r = GyroParallaxMath.step(0f, 10f, basePitch, baseRoll, smoothX, smoothY)
            basePitch = r.basePitch
            baseRoll = r.baseRoll
            smoothX = r.smoothX
            smoothY = r.smoothY
            if (i == 0) firstShift = abs(r.shiftX)
            lastShift = abs(r.shiftX)
        }
        assertTrue("首次偏移应非零", firstShift > 0.01f)
        assertTrue(
            "持续同姿态下应自动回中，最后偏移 $lastShift 应明显小于首次 $firstShift",
            lastShift < firstShift * 0.5f,
        )
    }

    @Test
    fun `recenter rate is small enough to avoid drift`() {
        assertTrue("回中速率应很小（0.001~0.02）", RECENTER_RATE in 0.001f..0.02f)
    }

    @Test
    fun `low pass smooths abrupt changes`() {
        // 一次剧烈跳变（0 → 30 度），单帧输出应远小于目标值（低通效果）
        val r = GyroParallaxMath.step(
            currentPitch = 30f,
            currentRoll = 0f,
            basePitch = 0f,
            baseRoll = 0f,
            smoothX = 0f,
            smoothY = 0f,
        )
        val target = -30f * ROT_GAIN
        assertTrue(
            "单帧输出应被低通压制：实际 ${r.smoothX} vs 目标 $target",
            abs(r.smoothX) < abs(target) * 0.5f,
        )
        assertTrue("低通系数应在 0.05~0.5", SMOOTH_ALPHA in 0.05f..0.5f)
    }

    @Test
    fun `low pass converges to target over many frames`() {
        var smoothX = 0f
        var basePitch = 0f
        repeat(200) {
            val r = GyroParallaxMath.step(20f, 0f, basePitch, 0f, smoothX, 0f, recenter = 0f)
            basePitch = r.basePitch
            smoothX = r.smoothX
        }
        val target = -20f * ROT_GAIN
        assertTrue("多帧后应收敛到目标附近：$smoothX vs $target", abs(smoothX - target) < 0.5f)
    }

    @Test
    fun `normalized tilt is symmetric`() {
        assertEquals(normalizeTilt(9f), -normalizeTilt(-9f), 1e-5f)
        assertEquals(0.5f, normalizeTilt(9f), 1e-5f)
        assertEquals(-0.5f, normalizeTilt(-9f), 1e-5f)
    }

    @Test
    fun `normalized tilt clamps beyond max`() {
        assertEquals(1f, normalizeTilt(50f), 1e-5f)
        assertEquals(-1f, normalizeTilt(-50f), 1e-5f)
    }

    @Test
    fun `isRecentered detects near zero shift`() {
        assertTrue(isRecentered(0.001f))
        assertTrue(isRecentered(0.019f))
        assertTrue(!isRecentered(0.5f))
    }

    @Test
    fun `yaw wrap around is normalized`() {
        // 横滚从 -179 跳到 +179，实际只差 2 度，不应被当成 358 度
        val r = GyroParallaxMath.step(
            currentPitch = 0f,
            currentRoll = 179f,
            basePitch = 0f,
            baseRoll = -179f,
            smoothX = 0f,
            smoothY = 0f,
        )
        assertTrue("环绕应被归一化，实际 shiftX=${r.shiftX}", abs(r.shiftX) < 0.1f)
    }

    @Test
    fun `spatial renderer uses a dense displacement mesh`() {
        // 单步 UV 偏移会沿前景轮廓撕裂；现在必须是高密度三角网格 + 透视相机。
        assertTrue(
            "网格密度必须在 96~128 段之间，实际 ${SpatialMeshProjection.GRID}",
            SpatialMeshProjection.GRID in 96..128,
        )
        assertTrue(
            "轨道摆角必须落在 4°~6°（苹果空间场景量级），实际 ${SpatialMeshProjection.MAX_ORBIT_DEG}",
            SpatialMeshProjection.MAX_ORBIT_DEG in 4f..6f,
        )
        assertTrue(
            "边缘安全缩放必须在 1.05~1.08，实际 ${SpatialMeshProjection.EDGE_ZOOM}",
            SpatialMeshProjection.EDGE_ZOOM in 1.05f..1.08f,
        )
        assertEquals(
            (SpatialMeshProjection.GRID + 1) * (SpatialMeshProjection.GRID + 1),
            SpatialMeshProjection.vertexCount(),
        )
        assertEquals(
            SpatialMeshProjection.GRID * SpatialMeshProjection.GRID * 6,
            SpatialMeshProjection.indexCount(),
        )
    }
}
