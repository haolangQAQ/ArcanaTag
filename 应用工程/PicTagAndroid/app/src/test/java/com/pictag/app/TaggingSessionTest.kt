package com.pictag.app

import com.pictag.app.data.TaggingItemOutcome
import com.pictag.app.data.TaggingPhase
import com.pictag.app.data.TaggingSession
import com.pictag.app.data.TaggingWorkerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP1 会话状态机与进度口径（矩阵 T01 / T02 / T03 / T04 / T05 / T08 的 JVM 部分）。
 *
 * 断言的是**口径**而不是实现细节：
 * 1. 发现阶段没有确定进度（不得出现 100% → 50% 的假确定）；
 * 2. 冻结后分母固定、比例单调不回退、终态计数守恒；
 * 3. 取消幂等且先进入 CANCELLING 再 DRAINING，不直接宣称终态；
 * 4. 原生资源状态与业务阶段分离，可表达 RESOURCE_STUCK。
 */
class TaggingSessionTest {

    @Test
    fun discoveryPhaseNeverReportsDeterminateProgress() {
        val session = TaggingSession(sessionId = 1, generation = 1, dynamicTotal = true)
        session.discover(10)
        val first = session.snapshot()
        assertEquals(10, first.totalKnown)
        assertNull("发现阶段不得给出确定进度", first.fraction)
        assertFalse("发现阶段不是确定进度", first.determinate)

        session.discover(40)
        val second = session.snapshot()
        assertEquals("已发现数只增不减", 40, second.totalKnown)
        assertNull(second.fraction)
    }

    @Test
    fun frozenTotalIsStableAndFractionIsMonotonic() {
        val session = TaggingSession(sessionId = 2, generation = 2, dynamicTotal = true)
        session.discover(6)
        session.freezeTotal(6)
        val frozen = session.snapshot()
        assertEquals(6, frozen.total)
        assertEquals(0f, frozen.fraction ?: -1f, 1e-6f)

        // 冻结后继续"发现"不得改变分母（否则就是高水位掩盖真实分母变化）。
        session.discover(60)
        assertEquals("冻结后分母不变", 6, session.snapshot().total)

        var previous = 0f
        repeat(6) {
            val withItem = session.onItemProgress(0.5f)
            assertTrue("进度不得回退", withItem >= previous)
            previous = withItem
            val afterItem = session.onItemFinished(TaggingItemOutcome.TAGGED)
            assertTrue("进度不得回退", afterItem >= previous)
            previous = afterItem
        }
        assertEquals(1f, previous, 1e-6f)
    }

    @Test
    fun finishingAnImportBatchCannotCompleteLaterBatches() {
        val session = TaggingSession.create(dynamicTotal = true)
        session.discover(2)
        session.onItemFinished(TaggingItemOutcome.TAGGED)
        session.finishRecognitionBatch()
        assertNull(session.snapshot().fraction)
        session.discover(4)
        session.freezeTotal(4)
        assertEquals(0.25f, session.snapshot().fraction ?: -1f, 0f)

        session.onItemFinished(TaggingItemOutcome.FAILED)
        session.finishRecognitionBatch()
        assertEquals(2, session.snapshot().completed)
        assertEquals(0.5f, session.snapshot().fraction ?: -1f, 0f)
        session.onItemProgress(0.8f)
        val forward = session.snapshot().fraction
        session.onItemProgress(0.1f)
        assertEquals(forward, session.snapshot().fraction)
    }

    @Test
    fun terminalCountsAreConserved() {
        val session = TaggingSession(sessionId = 3, generation = 3)
        session.freezeTotal(4)
        session.onItemFinished(TaggingItemOutcome.TAGGED)
        session.onItemFinished(TaggingItemOutcome.FAILED)
        session.onItemFinished(TaggingItemOutcome.SKIPPED)
        session.onItemFinished(TaggingItemOutcome.CACHED)

        val snap = session.snapshot()
        assertEquals(4, snap.completed)
        assertEquals(1, snap.succeeded)
        assertEquals(1, snap.failed)
        assertEquals("SKIPPED 与 CACHED 都算跳过", 2, snap.skipped)
        assertEquals("终态计数守恒", snap.completed, snap.succeeded + snap.failed + snap.skipped)
    }

    @Test
    fun cancelIsIdempotentAndPassesThroughDraining() {
        val session = TaggingSession(sessionId = 4, generation = 4)
        session.freezeTotal(3)
        session.setPhase(TaggingPhase.RUNNING)

        assertTrue("首次取消应成功", session.requestCancel())
        assertFalse("重复取消不应再次置位", session.requestCancel())
        assertEquals(TaggingPhase.CANCELLING, session.snapshot().phase)
        assertTrue("CANCELLING 不是终态", !session.snapshot().phase.isTerminal)

        session.beginDraining()
        assertEquals(TaggingPhase.DRAINING, session.snapshot().phase)
        assertTrue("DRAINING 仍不是终态（资源未确认释放）", !session.snapshot().phase.isTerminal)

        session.setPhase(TaggingPhase.CANCELLED)
        assertTrue(session.snapshot().phase.isTerminal)
        session.beginDraining()
        assertEquals("终态后 beginDraining 不得回退阶段", TaggingPhase.CANCELLED, session.snapshot().phase)
    }

    @Test
    fun pauseToggleRestoresRunning() {
        val session = TaggingSession(sessionId = 5, generation = 5)
        session.setPhase(TaggingPhase.RUNNING)
        session.setPaused(true)
        assertEquals(TaggingPhase.PAUSED, session.snapshot().phase)
        assertTrue(session.snapshot().paused)
        session.setPaused(false)
        assertEquals(TaggingPhase.RUNNING, session.snapshot().phase)
        assertFalse(session.snapshot().paused)
    }

    @Test
    fun firstItemMovesPreparingToRunning() {
        val session = TaggingSession(sessionId = 6, generation = 6)
        assertEquals(TaggingPhase.PREPARING, session.snapshot().phase)
        session.onItemStart("a.webp")
        val snap = session.snapshot()
        assertEquals(TaggingPhase.RUNNING, snap.phase)
        assertEquals("a.webp", snap.currentFileName)
    }

    @Test
    fun workerStateIsIndependentFromPhase() {
        val session = TaggingSession(sessionId = 7, generation = 7)
        session.freezeTotal(1)
        session.setPhase(TaggingPhase.DRAINING)
        session.markWorker(TaggingWorkerState.RESOURCE_STUCK)

        val snap = session.snapshot()
        assertEquals("资源状态与业务阶段分离", TaggingWorkerState.RESOURCE_STUCK, snap.workerState)
        assertEquals(TaggingPhase.DRAINING, snap.phase)
    }

    @Test
    fun generationSeparatesSessions() {
        val a = TaggingSession.create()
        val b = TaggingSession.create()
        assertTrue("会话 ID 唯一", a.sessionId != b.sessionId)
        assertTrue("generation 递增，用于阻断旧批次续跑", b.generation > a.generation)
    }
}
