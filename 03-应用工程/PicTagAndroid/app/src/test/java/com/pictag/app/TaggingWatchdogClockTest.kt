package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingProgress
import com.pictag.app.data.TaggingResult
import com.pictag.app.data.TaggingSummary
import com.pictag.app.data.TaggingTimeoutException
import com.pictag.app.data.TaggingWatchdogClock
import com.pictag.app.data.WatchdogTimeoutReason
import com.pictag.app.data.awaitFutureWithWatchdog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class TaggingWatchdogClockTest {

    @Test
    fun `freeze wall-gap of 16 minutes does not trigger false timeout and grants post-thaw grace`() {
        var now = 1_000L
        val clock = TaggingWatchdogClock(startedWallMs = now)

        // 前 5 次 400ms 轮询正常推进（累计 2s）
        repeat(5) {
            now += 400L
            val decision = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = 1_000L)
            assertFalse(decision.shouldTimeout)
            assertEquals(0, decision.freezeCount)
        }
        assertEquals(2_000L, clock.activeTotalMs)
        assertEquals(2_000L, clock.activeIdleMs)

        // 模拟 HyperOS Greezer 冻结 16 分钟（+960_000ms）
        now += 960_000L
        val thawDecision = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = 1_000L)
        assertFalse("解冻第一帧绝不能误杀超时", thawDecision.shouldTimeout)
        assertTrue(thawDecision.detectedFreezeThisTick)
        assertTrue(thawDecision.inThawGrace)
        assertEquals(1, clock.freezeCount)
        assertEquals(960_000L - TaggingWatchdogClock.POLL_INTERVAL_MS, clock.totalFrozenGapMs)
        assertEquals(960_000L, clock.maxSingleFreezeGapMs)
        assertEquals(2_400L, clock.activeTotalMs)
        assertEquals(2_400L, clock.activeIdleMs)

        // 解冻后 1.2s 内持续轮询，仍处于宽限期且不误杀
        repeat(3) {
            now += 400L
            val afterThaw = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = 1_000L)
            assertFalse(afterThaw.shouldTimeout)
            assertTrue(afterThaw.inThawGrace)
        }
        assertEquals(3_600L, clock.activeTotalMs)
    }

    @Test
    fun `true inactivity stall triggers timeout with zero frozen gap`() {
        var now = 10_000L
        val clock = TaggingWatchdogClock(startedWallMs = now)
        var triggered = false
        var lastDecision = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = now)

        // 连续稳定按 400ms 推进 300 次 = 120_000ms，无进度回调
        for (i in 1..300) {
            now += 400L
            lastDecision = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = 10_000L)
            if (lastDecision.shouldTimeout) {
                triggered = true
                assertEquals(300, i)
                break
            }
        }
        assertTrue("真卡死超过 120s 必须精准触发超时", triggered)
        assertEquals(WatchdogTimeoutReason.INACTIVITY, lastDecision.reason)
        assertEquals(0L, lastDecision.totalFrozenGapMs)
        assertEquals(0, lastDecision.freezeCount)
        assertFalse(lastDecision.suspectFreeze)
        assertEquals(120_000L, lastDecision.activeIdleMs)
    }

    @Test
    fun `true max item duration triggers timeout even with periodic progress ticks`() {
        var now = 5_000L
        val clock = TaggingWatchdogClock(startedWallMs = now)
        var lastProgress = now
        var triggered = false
        var lastDecision = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = lastProgress)

        // 每 400ms 推进一次且不断上报虚假小进度，直到活跃总耗时达 15 分钟（2250 ticks）
        for (i in 1..2250) {
            now += 400L
            if (i % 10 == 0) lastProgress = now
            lastDecision = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = lastProgress)
            if (lastDecision.shouldTimeout) {
                triggered = true
                assertEquals(2250, i)
                break
            }
        }
        assertTrue("持续虚假进度但活跃总耗时超 15 分钟必须触发超时", triggered)
        assertEquals(WatchdogTimeoutReason.MAX_ITEM_DURATION, lastDecision.reason)
        assertEquals(0L, lastDecision.totalFrozenGapMs)
        assertFalse(lastDecision.suspectFreeze)
        assertEquals(15 * 60_000L, lastDecision.activeTotalMs)
    }

    @Test
    fun `future isDone race on timeout tick returns result instead of throwing`() {
        var fakeNow = 0L
        val clock = TaggingWatchdogClock(
            startedWallMs = 0L,
            inactivityLimitMs = 1_200L,
            maxItemLimitMs = 10_000L,
            pollIntervalMs = 400L,
        )
        var pollCount = 0
        var cancelled = false
        val racingFuture = object : Future<String> {
            private var done = false
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                cancelled = true
                return true
            }
            override fun isCancelled(): Boolean = cancelled
            override fun isDone(): Boolean = done
            override fun get(): String = "ok-result"
            override fun get(timeout: Long, unit: TimeUnit): String {
                if (timeout == 0L && done) return "ok-result"
                pollCount++
                fakeNow += 400L
                if (pollCount == 3) {
                    // 第 3 次轮询时刚好达到 1200ms 超时阈值，但工作线程此刻恰好完成
                    done = true
                }
                throw TimeoutException("simulated poll timeout")
            }
        }

        val result = awaitFutureWithWatchdog(
            future = racingFuture,
            itemName = "race.png",
            mediaId = 42L,
            clock = clock,
            nowWallMs = { fakeNow },
            lastProgressWallMs = { 0L },
            onResetProgressForPause = {},
            isCancelled = { false },
            isPaused = { false },
            onAbandon = {},
        )
        assertEquals("ok-result", result)
        assertFalse("竞态成功取回结果后不应取消 future", cancelled)
    }

    @Test
    fun `paused duration does not count toward active or idle timeout`() {
        var now = 0L
        val clock = TaggingWatchdogClock(startedWallMs = now, inactivityLimitMs = 4_000L)

        // 先活跃跑 2s
        repeat(5) {
            now += 400L
            assertFalse(clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = 0L, paused = false).shouldTimeout)
        }
        assertEquals(2_000L, clock.activeTotalMs)
        assertEquals(2_000L, clock.activeIdleMs)

        // 暂停 30 分钟（每 400ms 轮询或大幅跳跃）都不计入活跃耗时
        now += 30 * 60_000L
        val pausedDecision = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = 0L, paused = true)
        assertFalse(pausedDecision.shouldTimeout)
        assertEquals(2_000L, clock.activeTotalMs)
        assertEquals(2_000L, clock.activeIdleMs)

        // 恢复后继续计算剩余 2s 额度（前 4 次不超时，第 5 次凑满 4s 超时）
        repeat(4) {
            now += 400L
            assertFalse(clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = 0L, paused = false).shouldTimeout)
        }
        now += 400L
        val finalDecision = clock.shouldTimeout(nowWallMs = now, lastProgressWallMs = 0L, paused = false)
        assertTrue(finalDecision.shouldTimeout)
        assertEquals(4_000L, clock.activeTotalMs)
    }

    @Test
    fun `timeout exception fields and alert copy distinguish freeze from true stall`() {
        // 兼容旧两参构造默认值
        val legacy = TaggingTimeoutException("old.jpg", 125_000L)
        assertEquals(125_000L, legacy.activeElapsedMs)
        assertEquals(125_000L, legacy.wallElapsedMs)
        assertEquals(0L, legacy.frozenGapMs)
        assertEquals(0, legacy.freezeCount)
        assertFalse(legacy.suspectFreeze)
        val stallAlert = formatTaggingTimeoutAlert(legacy)
        assertTrue(stallAlert.contains("125"))
        assertTrue(stallAlert.contains("损坏"))

        // 冻结超时构造
        val frozen = TaggingTimeoutException(
            itemName = "frozen.jpg",
            idleMs = 120_000L,
            activeElapsedMs = 121_000L,
            wallElapsedMs = 1_081_000L,
            frozenGapMs = 960_000L,
            freezeCount = 1,
            mediaId = 99L,
        )
        assertTrue(frozen.suspectFreeze)
        val freezeAlert = formatTaggingTimeoutAlert(frozen)
        assertTrue(freezeAlert.contains("冻结"))
        assertTrue(freezeAlert.contains("无限制"))
        assertTrue(freezeAlert.contains("锁定"))
        assertFalse("冻结超时文案不得误导用户检查文件损坏", freezeAlert.contains("损坏"))

        // 整批含超时跳过完成文案
        val msg = formatTaggingCompletionMessage(
            TaggingSummary(tagged = 4, failed = 1, errors = listOf("a"), timedOut = 1),
        )
        assertTrue(msg.contains("已完成其余项目"))
        assertTrue(msg.contains("1 项超时跳过"))
    }

    private sealed class ScriptedOutcome {
        data object Success : ScriptedOutcome()
        data object Timeout : ScriptedOutcome()
        data class Failure(val error: Throwable) : ScriptedOutcome()
    }

    private class ScriptedAutoTagger(
        context: Context,
        private val outcomeAtCall: (Int, String) -> ScriptedOutcome,
    ) : AutoTagger(context) {
        var calls = 0
        override fun configure(options: TaggingOptions) = Unit
        override fun ensureLoaded(onStatus: (String) -> Unit) = Unit
        override fun ensureHighLoaded(onStatus: (String) -> Unit): Boolean = true
        override fun releaseHighSession() = Unit
        override fun tagImage(
            file: File,
            displayName: String,
            onStage: (String, Float) -> Unit,
        ): TaggingResult {
            calls++
            when (val outcome = outcomeAtCall(calls, displayName)) {
                ScriptedOutcome.Success -> return TaggingResult(tags = listOf("插画"), isR18 = false)
                ScriptedOutcome.Timeout -> throw TaggingTimeoutException(
                    itemName = displayName,
                    idleMs = 120_000L,
                    activeElapsedMs = 120_000L,
                    wallElapsedMs = 120_000L,
                    frozenGapMs = 0L,
                    freezeCount = 0,
                )
                is ScriptedOutcome.Failure -> throw outcome.error
            }
        }
    }

    private fun runBatchScenario(
        itemCount: Int,
        outcomeAtCall: (Int, String) -> ScriptedOutcome,
        onProgress: (TaggingProgress) -> Unit = {},
    ): Pair<Result<TaggingSummary>, ScriptedAutoTagger> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        AppLogger.init(ctx)
        AppLogger.clear()
        AppLogger.flush()
        File(ctx.filesDir, "media").deleteRecursively()
        File(ctx.filesDir, "thumbs").deleteRecursively()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val crypto = CryptoManager(ctx, masterKeyOverride = SecretKeySpec(keyBytes, "AES"))
        val tagger = ScriptedAutoTagger(ctx, outcomeAtCall)
        val repo = MediaRepository(
            context = ctx,
            database = db,
            crypto = crypto,
            autoTagger = tagger,
        )
        try {
            return runBlocking {
                for (i in 1..itemCount) {
                    val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(0xFF000000.toInt() + i * 1000)
                    val tmp = File(ctx.cacheDir, "timeout_case_${itemCount}_$i.png")
                    tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bmp.recycle()
                    repo.importPlainFile(tmp, "item_$i.png", "image/png", 1_000_000L + i)
                    tmp.delete()
                }
                val res = runCatching { repo.tagPending(TaggingOptions(), onProgress = onProgress) }
                res to tagger
            }
        } finally {
            db.close()
            File(ctx.filesDir, "media").deleteRecursively()
            File(ctx.filesDir, "thumbs").deleteRecursively()
        }
    }

    @Test
    fun `awaitFutureWithWatchdog preserves OutOfMemoryError instead of wrapping`() {
        var fakeNow = 0L
        val clock = TaggingWatchdogClock(startedWallMs = 0L)
        val oomFuture = object : Future<String> {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean = true
            override fun isCancelled(): Boolean = false
            override fun isDone(): Boolean = true
            override fun get(): String = throw OutOfMemoryError("simulated OOM")
            override fun get(timeout: Long, unit: TimeUnit): String {
                throw java.util.concurrent.ExecutionException(OutOfMemoryError("simulated OOM"))
            }
        }
        try {
            awaitFutureWithWatchdog(
                future = oomFuture,
                itemName = "oom.png",
                mediaId = 7L,
                clock = clock,
                nowWallMs = { fakeNow },
                lastProgressWallMs = { 0L },
                onResetProgressForPause = {},
                isCancelled = { false },
                isPaused = { false },
                onAbandon = {},
            )
            fail("Expected OutOfMemoryError")
        } catch (e: OutOfMemoryError) {
            assertEquals("simulated OOM", e.message)
        }
    }

    @Test
    fun `failures are skipped with live failedCount in progress and batch finishes remaining items`() {
        val observedFailedCounts = mutableListOf<Int>()
        val (result, tagger) = runBatchScenario(
            itemCount = 5,
            outcomeAtCall = { call, _ ->
                when (call) {
                    1 -> ScriptedOutcome.Failure(IllegalStateException("decode failed"))
                    3 -> ScriptedOutcome.Timeout
                    4 -> ScriptedOutcome.Failure(OutOfMemoryError("oom on item 4"))
                    else -> ScriptedOutcome.Success
                }
            },
            onProgress = { progress -> observedFailedCounts += progress.failedCount },
        )
        val summary = result.getOrThrow()
        assertEquals(5, tagger.calls)
        assertEquals(2, summary.tagged)
        assertEquals(3, summary.failed)
        assertEquals(1, summary.timedOut)
        assertFalse(summary.abortedByConsecutiveFailures)
        assertTrue(observedFailedCounts.containsAll(listOf(0, 1, 2, 3)))
        assertEquals(3, observedFailedCounts.last())
    }

    @Test
    fun `seven consecutive failures do not trip circuit breaker and batch recovers`() {
        val (result, tagger) = runBatchScenario(
            itemCount = 10,
            outcomeAtCall = { call, _ ->
                if (call <= 7) ScriptedOutcome.Failure(IllegalStateException("fail $call"))
                else ScriptedOutcome.Success
            },
        )
        val summary = result.getOrThrow()
        assertEquals(10, tagger.calls)
        assertEquals(3, summary.tagged)
        assertEquals(7, summary.failed)
        assertFalse(summary.abortedByConsecutiveFailures)
    }

    @Test
    fun `eight consecutive failures trip circuit breaker without throwing and write error report`() {
        val (result, tagger) = runBatchScenario(
            itemCount = 11,
            outcomeAtCall = { call, _ ->
                when {
                    call in listOf(2, 5, 8) -> ScriptedOutcome.Timeout
                    call == 6 -> ScriptedOutcome.Failure(OutOfMemoryError("oom $call"))
                    call <= 8 -> ScriptedOutcome.Failure(IllegalStateException("fail $call"))
                    else -> ScriptedOutcome.Success
                }
            },
        )
        val summary = result.getOrThrow()
        assertEquals("连续 8 次失败触发熔断后不应继续跑第 9~11 条", 8, tagger.calls)
        assertEquals(0, summary.tagged)
        assertEquals(8, summary.failed)
        assertEquals(3, summary.timedOut)
        assertTrue(summary.abortedByConsecutiveFailures)
        assertEquals(8, summary.consecutiveFailures)
        assertTrue(summary.errorReportLogged)

        val entries = AppLogger.recentErrorEntries(50)
        assertTrue(
            "错误环形缓冲应包含结构化打标错误报告",
            entries.any { "TAGGING ERROR REPORT" in it && "TaggingErrorReport" in it },
        )
    }

    @Test
    fun `success resets consecutive failure counter so 7 fail 1 ok 7 fail does not trip`() {
        val (result, tagger) = runBatchScenario(
            itemCount = 15,
            outcomeAtCall = { call, _ ->
                if (call == 8) ScriptedOutcome.Success
                else ScriptedOutcome.Failure(RuntimeException("transient $call"))
            },
        )
        val summary = result.getOrThrow()
        assertEquals(15, tagger.calls)
        assertEquals(1, summary.tagged)
        assertEquals(14, summary.failed)
        assertFalse(summary.abortedByConsecutiveFailures)
    }

    @Test
    fun `completion and abort alert builders plus notification expose failure counts and retry`() {
        val completedAlert = buildCompletionWithFailuresAlert(
            TaggingSummary(
                tagged = 18,
                failed = 4,
                errors = listOf("a", "b", "c", "d"),
                timedOut = 1,
            ),
        )
        assertEquals(TaggingAlertKind.COMPLETED_WITH_FAILURES, completedAlert.kind)
        assertTrue(completedAlert.canRetryFailed)
        assertTrue(completedAlert.title.contains("4"))
        assertTrue(completedAlert.message.contains("重新打标"))

        val abortAlert = buildConsecutiveFailureAlert(
            TaggingSummary(
                tagged = 2,
                failed = 8,
                errors = emptyList(),
                timedOut = 3,
                abortedByConsecutiveFailures = true,
                consecutiveFailures = 8,
                suspectFreeze = true,
                totalFrozenGapMs = 60_000L,
                errorReportLogged = true,
            ),
        )
        assertEquals(TaggingAlertKind.CONSECUTIVE_FAILURE_ABORT, abortAlert.kind)
        assertTrue(abortAlert.errorReportLogged)
        assertTrue(abortAlert.message.contains("连续 8 项"))
        assertTrue(abortAlert.message.contains("无限制"))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        TaggingService.resetSessionState(987654321L)
        val notify = TaggingService.buildNotification(
            context = ctx,
            processed = 4,
            total = 10,
            fraction = 0.40f,
            preparing = false,
            stage = "已跳过失败项",
            phase = "tagging",
            failedCount = 3,
        )
        val title = notify.extras.getString(android.app.Notification.EXTRA_TITLE).orEmpty()
        assertTrue("通知标题应包含失败计数: $title", title.contains("失败3项"))
    }
}
