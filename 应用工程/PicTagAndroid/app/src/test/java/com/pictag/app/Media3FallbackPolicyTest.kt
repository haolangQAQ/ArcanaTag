package com.pictag.app

import com.pictag.app.ui.canUseSystemVideoFallback
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3FallbackPolicyTest {
    @Test fun reportedStartupErrorCanRecoverOnlyOnCurrentSurface() {
        assertTrue(canUseSystemVideoFallback(hasRendered = false, surfaceIsCurrent = true))
        assertFalse(canUseSystemVideoFallback(hasRendered = false, surfaceIsCurrent = false))
    }

    @Test fun aPlaybackErrorDoesNotSwitchAwayFromARunningViewer() {
        assertFalse(canUseSystemVideoFallback(hasRendered = true, surfaceIsCurrent = true))
        assertFalse(canUseSystemVideoFallback(hasRendered = true, surfaceIsCurrent = false))
    }
}