package com.pictag.app.data

import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

enum class WatchdogTimeoutReason {
    NONE,
    INACTIVITY,
    MAX_ITEM_DURATION,
}

data class WatchdogTimeoutDecision(
    val shouldTimeout: Boolean,
    val reason: WatchdogTimeoutReason = WatchdogTimeoutReason.NONE,
    val inThawGrace: Boolean = false,
    val detectedFreezeThisTick: Boolean = false,
    val activeIdleMs: Long = 0L,
    val activeTotalMs: Long = 0L,
    val wallElapsedMs: Long = 0L,
    val totalFrozenGapMs: Long = 0L,
    val maxSingleFreezeGapMs: Long = 0L,
    val freezeCount: Int = 0,
) {
    val reportedIdleMs: Long
        get() = when (reason) {
            WatchdogTimeoutReason.INACTIVITY -> activeIdleMs
            WatchdogTimeoutReason.MAX_ITEM_DURATION -> activeTotalMs
            WatchdogTimeoutReason.NONE -> activeIdleMs
        }

    val suspectFreeze: Boolean
        get() = totalFrozenGapMs > 0L || freezeCount > 0
}

/**
 * 冻结感知 Watchdog 时钟（纯 Kotlin，不依赖 Android Framework 静态单例）。
 *
 * 在 HyperOS Greezer / Linux cgroup freezer 冻结期间，进程内所有线程被挂起，
 * 但系统挂钟（elapsedRealtime / uptimeMillis）仍在推进。
 * 本时钟通过检测 400ms 轮询线程自身的调度断层（wallDelta >= FREEZE_GAP_THRESHOLD_MS）
 * 将冻结时长折叠出去，并在解冻后给予宽限窗口（POST_THAW_GRACE_MS），
 * 既避免解冻瞬间第一帧误杀，又保持对真实活跃卡死的精准兜底。
 */
class TaggingWatchdogClock(
    private val startedWallMs: Long,
    val inactivityLimitMs: Long = DEFAULT_INACTIVITY_LIMIT_MS,
    val maxItemLimitMs: Long = DEFAULT_MAX_ITEM_LIMIT_MS,
    val pollIntervalMs: Long = POLL_INTERVAL_MS,
    val freezeGapThresholdMs: Long = FREEZE_GAP_THRESHOLD_MS,
    val postThawGraceMs: Long = POST_THAW_GRACE_MS,
) {
    private var prevTickWallMs: Long = startedWallMs
    private var lastSeenProgressWallMs: Long = startedWallMs
    private var thawGraceUntilActiveMs: Long = 0L

    var activeTotalMs: Long = 0L
        private set

    var activeIdleMs: Long = 0L
        private set

    var totalFrozenGapMs: Long = 0L
        private set

    var maxSingleFreezeGapMs: Long = 0L
        private set

    var freezeCount: Int = 0
        private set

    fun shouldTimeout(
        nowWallMs: Long,
        lastProgressWallMs: Long = lastSeenProgressWallMs,
        paused: Boolean = false,
    ): WatchdogTimeoutDecision {
        val effectiveNow = maxOf(nowWallMs, prevTickWallMs)
        val wallDeltaMs = (effectiveNow - prevTickWallMs).coerceAtLeast(0L)
        val wallElapsedMs = (effectiveNow - startedWallMs).coerceAtLeast(0L)
        val hasProgress = lastProgressWallMs > lastSeenProgressWallMs
        if (hasProgress) {
            lastSeenProgressWallMs = lastProgressWallMs
        }
        prevTickWallMs = effectiveNow

        if (paused) {
            // 暂停期间不计活跃耗时与活跃空闲，并同步推进进度基线避免恢复瞬间误判。
            lastSeenProgressWallMs = maxOf(lastSeenProgressWallMs, effectiveNow)
            return snapshot(
                shouldTimeout = false,
                reason = WatchdogTimeoutReason.NONE,
                inThawGrace = activeTotalMs < thawGraceUntilActiveMs,
                detectedFreezeThisTick = false,
                wallElapsedMs = wallElapsedMs,
            )
        }

        if (wallDeltaMs >= freezeGapThresholdMs) {
            freezeCount += 1
            totalFrozenGapMs += (wallDeltaMs - pollIntervalMs).coerceAtLeast(0L)
            maxSingleFreezeGapMs = maxOf(maxSingleFreezeGapMs, wallDeltaMs)
            activeTotalMs += pollIntervalMs
            if (hasProgress) {
                activeIdleMs = 0L
            } else {
                activeIdleMs += pollIntervalMs
            }
            thawGraceUntilActiveMs = maxOf(thawGraceUntilActiveMs, activeTotalMs + postThawGraceMs)
            return snapshot(
                shouldTimeout = false,
                reason = WatchdogTimeoutReason.NONE,
                inThawGrace = true,
                detectedFreezeThisTick = true,
                wallElapsedMs = wallElapsedMs,
            )
        }

        activeTotalMs += wallDeltaMs
        if (hasProgress) {
            activeIdleMs = 0L
        } else {
            activeIdleMs += wallDeltaMs
        }

        val inGrace = activeTotalMs < thawGraceUntilActiveMs
        if (inGrace) {
            return snapshot(
                shouldTimeout = false,
                reason = WatchdogTimeoutReason.NONE,
                inThawGrace = true,
                detectedFreezeThisTick = false,
                wallElapsedMs = wallElapsedMs,
            )
        }

        val reason = when {
            activeIdleMs >= inactivityLimitMs -> WatchdogTimeoutReason.INACTIVITY
            activeTotalMs >= maxItemLimitMs -> WatchdogTimeoutReason.MAX_ITEM_DURATION
            else -> WatchdogTimeoutReason.NONE
        }
        return snapshot(
            shouldTimeout = reason != WatchdogTimeoutReason.NONE,
            reason = reason,
            inThawGrace = false,
            detectedFreezeThisTick = false,
            wallElapsedMs = wallElapsedMs,
        )
    }

    private fun snapshot(
        shouldTimeout: Boolean,
        reason: WatchdogTimeoutReason,
        inThawGrace: Boolean,
        detectedFreezeThisTick: Boolean,
        wallElapsedMs: Long,
    ) = WatchdogTimeoutDecision(
        shouldTimeout = shouldTimeout,
        reason = reason,
        inThawGrace = inThawGrace,
        detectedFreezeThisTick = detectedFreezeThisTick,
        activeIdleMs = activeIdleMs,
        activeTotalMs = activeTotalMs,
        wallElapsedMs = wallElapsedMs,
        totalFrozenGapMs = totalFrozenGapMs,
        maxSingleFreezeGapMs = maxSingleFreezeGapMs,
        freezeCount = freezeCount,
    )

    companion object {
        const val POLL_INTERVAL_MS = 400L
        const val FREEZE_GAP_THRESHOLD_MS = 10_000L
        const val POST_THAW_GRACE_MS = 15_000L
        const val DEFAULT_INACTIVITY_LIMIT_MS = 120_000L
        const val DEFAULT_MAX_ITEM_LIMIT_MS = 15 * 60_000L
    }
}

/**
 * 通用可注入轮询执行器：供 [MediaRepository.tagEntityWithWatchdog] 与 JVM 单测共用，
 * 确保 `future.isDone == true` 竞态优先返回结果、取消/暂停/冻结宽限逻辑与真实生产代码完全一致。
 */
internal fun <T> awaitFutureWithWatchdog(
    future: Future<T>,
    itemName: String,
    mediaId: Long,
    clock: TaggingWatchdogClock,
    nowWallMs: () -> Long,
    lastProgressWallMs: () -> Long,
    onResetProgressForPause: (Long) -> Unit,
    isCancelled: () -> Boolean,
    isPaused: () -> Boolean,
    onAbandon: () -> Unit,
    cpuElapsedMs: () -> Long = { -1L },
): T {
    try {
        while (true) {
            try {
                return future.get(clock.pollIntervalMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                val now = nowWallMs()
                if (isCancelled()) {
                    onAbandon()
                    runCatching { future.cancel(true) }
                    throw InterruptedException("用户已停止打标")
                }
                val paused = isPaused()
                if (paused) {
                    onResetProgressForPause(now)
                }
                val decision = clock.shouldTimeout(
                    nowWallMs = now,
                    lastProgressWallMs = lastProgressWallMs(),
                    paused = paused,
                )
                if (decision.shouldTimeout) {
                    // 竞态兜底：若工作线程恰好在此刻已完成，优先取回成功结果，避免误杀。
                    if (future.isDone) {
                        try {
                            return future.get(0, TimeUnit.MILLISECONDS)
                        } catch (_: TimeoutException) {
                            // 仍未就绪，继续按超时处理
                        }
                    }
                    onAbandon()
                    runCatching { future.cancel(true) }
                    throw TaggingTimeoutException(
                        itemName = itemName,
                        idleMs = decision.reportedIdleMs,
                        activeElapsedMs = decision.activeTotalMs,
                        wallElapsedMs = decision.wallElapsedMs,
                        frozenGapMs = decision.totalFrozenGapMs,
                        freezeCount = decision.freezeCount,
                        mediaId = mediaId,
                        suspectFreeze = decision.suspectFreeze,
                        cpuElapsedMs = cpuElapsedMs(),
                    )
                }
            }
        }
    } catch (e: InterruptedException) {
        onAbandon()
        runCatching { future.cancel(true) }
        throw e
    } catch (e: ExecutionException) {
        val cause = e.cause
        if (cause != null) throw cause
        throw RuntimeException(e)
    }
}
