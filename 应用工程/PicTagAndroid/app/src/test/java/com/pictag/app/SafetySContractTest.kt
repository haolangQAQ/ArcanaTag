package com.pictag.app

import com.pictag.app.data.BinaryRating
import org.junit.Assert.*
import org.junit.Test

class SafetySContractTest {
    @Test fun probabilitiesAreAlreadyNormalizedAndBloodIsNotTheNsfwClass() {
        assertEquals(0.02f, BinaryRating.probability(floatArrayOf(0.97f, 0.02f, 0.01f))!!, 0f)
        assertEquals(0.96f, BinaryRating.probability(floatArrayOf(0.01f, 0.96f, 0.03f))!!, 0f)
        assertNull(BinaryRating.probability(floatArrayOf(0f, 1f)))
        assertNull(BinaryRating.probability(floatArrayOf(0f, Float.NaN, 1f)))
        assertNull(BinaryRating.probability(floatArrayOf(0f, 1f, 1f)))
        assertEquals(0.65f, BinaryRating.threshold(mapOf(BinaryRating.SETTING to 0.65f)), 0f)
    }

    @Test fun drawnContentUsesR18OnlyAndDisagreementCanChangeEitherDecision() {
        val borderline = BinaryRating.illustration(floatArrayOf(0.01f, 0.98f, 0.01f))
        assertTrue(BinaryRating.combine(0.95f, borderline)!! < BinaryRating.THRESHOLD)
        val adult = BinaryRating.illustration(floatArrayOf(0.01f, 0.02f, 0.97f))
        assertTrue(BinaryRating.combine(0.26f, adult)!! >= BinaryRating.THRESHOLD)
        assertNull(BinaryRating.illustration(floatArrayOf(1f, 1f, 0f)))
        assertNull(BinaryRating.combine(null, null))
        assertEquals(0.3f, BinaryRating.combine(0.3f, null)!!, 0f)
        assertEquals(0.2f, BinaryRating.withPanels(0.2f, listOf(0.85f, 0.12f))!!, 0f)
        assertEquals(0.7f, BinaryRating.withPanels(0.2f, listOf(0.85f, 0.7f))!!, 0f)
        assertEquals(0.96f, BinaryRating.withPanels(0.2f, listOf(0.96f))!!, 0f)
    }

    @Test fun syntheticShapesCannotBePromotedByTheDrawingClassifierAlone() {
        // ORT results for v2_fixture/test_0.png and test_1.png, both geometric shapes.
        assertFalse(BinaryRating.useIllustration(0.007f, 0.870f, 0f, 0f))
        assertFalse(BinaryRating.useIllustration(0.005f, 0.959f, 0f, 0f))
        assertTrue(BinaryRating.combine(0.04923f, 0.91302f)!! < 0.40f)
        assertTrue(BinaryRating.combine(0.04425f, 0.98762f)!! < 0.40f)
        assertNull(BinaryRating.combine(null, 0.98762f))
        assertFalse(BinaryRating.useIllustration(0.91f, 0.1f, 0f, 0f))
        assertTrue(BinaryRating.useIllustration(0.05f, 0.04f, 0.7f, 0f))
    }

    @Test fun weakVideoPeaksNeedDistinctNearbyFrames() {
        assertFalse(BinaryRating.confirmed(0.75f, listOf(0L)))
        assertFalse(BinaryRating.confirmed(0.75f, listOf(100L, 100L, 6_000_000L)))
        assertTrue(BinaryRating.confirmed(0.75f, listOf(100L, 6_000_000L, 240_000L)))
        assertTrue(BinaryRating.confirmed(0.97f, listOf(1_000_000L)))
    }
}
