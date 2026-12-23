package com.pictag.app

import com.pictag.app.data.ShortVideoRemuxPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortVideoRemuxPolicyTest {
    @Test
    fun realShortSilentSampleSizesAreEligibleButLargeOrLongSourcesAreNot() {
        assertTrue(ShortVideoRemuxPolicy.acceptsSource(488_334, 6_080))
        assertTrue(ShortVideoRemuxPolicy.acceptsSource(136_361, 990))
        assertFalse(ShortVideoRemuxPolicy.acceptsSource(8L * 1024 * 1024 + 1, 1_000))
        assertFalse(ShortVideoRemuxPolicy.acceptsSource(136_361, 30_001))
        assertFalse(ShortVideoRemuxPolicy.acceptsSource(0, null))
    }

    @Test
    fun onlySingleAvcTrackCanUseTheAlternatePath() {
        assertTrue(ShortVideoRemuxPolicy.acceptsTrack(1, "video/avc", 990_000))
        assertFalse(ShortVideoRemuxPolicy.acceptsTrack(2, "video/avc", 990_000))
        assertFalse(ShortVideoRemuxPolicy.acceptsTrack(1, "video/hevc", 990_000))
        assertFalse(ShortVideoRemuxPolicy.acceptsTrack(1, "video/avc", 31_000_000))
    }
}
