package com.pictag.app

import com.pictag.app.data.TaggingMode
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.fastVideoSupplementalTimesUs
import org.junit.Assert.assertEquals
import org.junit.Test

class Hotfix5TaggingSpeedTest {
    @Test
    fun fastBudgetsOnlyChangeShortVideosWithKeyframesEnabled() {
        val fast = TaggingOptions(mode = TaggingMode.FAST)
        assertEquals(5, fast.videoFrameBudget(14_999L))
        assertEquals(6, fast.videoFrameBudget(15_000L))
        assertEquals(8, fast.videoFrameBudget(90_000L))
        assertEquals(8, fast.videoFrameBudget(0L))
        assertEquals(8, fast.videoFrameBudget(300_000L))
        assertEquals(12, fast.copy(videoKeyframes = false).videoFrameBudget(2_000L))
        assertEquals(8, fast.copy(mode = TaggingMode.HIGH).videoFrameBudget(2_000L))
        assertEquals(8, fast.copy(mode = TaggingMode.CASCADE).videoFrameBudget(2_000L))
    }

    @Test
    fun additionalProbesStayBetweenExistingFramesAndAreBounded() {
        val primary = listOf(0L, 10L, 12L, 26L, 30L)
        assertEquals(listOf(5L, 19L), fastVideoSupplementalTimesUs(primary, maxProbes = 8))
        assertEquals(listOf(19L), fastVideoSupplementalTimesUs(primary, maxProbes = 1))
        assertEquals(emptyList<Long>(), fastVideoSupplementalTimesUs(listOf(0L, 1L)))
    }
}
