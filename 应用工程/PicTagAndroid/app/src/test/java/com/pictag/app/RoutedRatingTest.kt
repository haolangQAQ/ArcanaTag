package com.pictag.app

import com.pictag.app.data.BinaryRating
import com.pictag.app.data.RoutedRating
import com.pictag.app.data.RoutedRating.Domain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutedRatingTest {
    private val drawing = floatArrayOf(0.02f, 0.13f, 0.28f, 0.56f, 0.01f)
    private val explicit = floatArrayOf(0.01f, 0.03f, 0.24f, 0.91f)
    private val sensitive = floatArrayOf(0.05f, 0.91f, 0.15f, 0.04f)
    private val questionable = floatArrayOf(0.02f, 0.12f, 0.82f, 0.05f)

    private fun route(
        real: Float? = null, styles: FloatArray? = null, realism: Float = 0f,
        noPeople: Float = 0f, comic: Float = 0f, furry: Float = 0f,
        cosplay: Float = 0f, render: Float = 0f,
    ) = RoutedRating.route(real, styles, realism, noPeople, comic, furry, cosplay, render)

    @Test fun domainsSeparateArtworkPhotographyAndConflicts() {
        assertEquals(Domain.DRAWING, route(0.08f, drawing))
        assertEquals(Domain.DRAWING, route(noPeople = 0.94f, furry = 0.85f))
        assertEquals(Domain.DRAWING, route(noPeople = 0.95f, comic = 0.88f))
        assertEquals(Domain.PHOTO, route(real = 0.98f, cosplay = 0.84f))
        assertEquals(Domain.PHOTO, route(realism = 0.86f))
        assertEquals(Domain.MIXED, route(0.95f, drawing))
        assertEquals(Domain.MIXED, route(0.08f, drawing, cosplay = 0.78f))
        assertEquals(Domain.MIXED, route(0.98f, render = 0.98f))
        assertEquals(Domain.MIXED, route(0.05f, floatArrayOf(0.96f, 0.01f, 0.01f, 0.01f, 0.01f)))
        assertEquals(Domain.OTHER, route(0.06f, floatArrayOf(0f, 0f, 0f, 0f, 1f)))
        assertEquals(Domain.OTHER, route(0.08f, noPeople = 0.91f))
        assertEquals(Domain.MIXED, route(Float.NaN, floatArrayOf(1f, 1f, 0f, 0f, 0f)))
    }

    @Test fun lowSafetyCannotVetoIndependentArtEvidence() {
        for (general in listOf(0.01f, 0.14f, 0.16f, null)) {
            val score = RoutedRating.decide(Domain.DRAWING, explicit, general, 0.96f, null)
            assertTrue(score!! >= 0.80f)
        }
        assertTrue(RoutedRating.decide(Domain.MIXED, explicit, 0.02f, 0.97f, 0.05f)!! >= 0.80f)
        assertTrue(RoutedRating.decide(Domain.DRAWING, questionable, 0.01f, 0.91f, null)!! >= 0.80f)
        val undecided = floatArrayOf(0.18f, 0.22f, 0.24f, 0.29f)
        assertTrue(RoutedRating.decide(Domain.DRAWING, undecided, 0.96f, 0.94f, null)!! >= 0.70f)
    }

    @Test fun suggestiveAndR15AreNotEnoughToPromoteDrawings() {
        assertTrue(RoutedRating.decide(Domain.DRAWING, sensitive, 0.98f, 0.02f, null)!! < 0.30f)
        assertTrue(RoutedRating.decide(Domain.DRAWING, questionable, 0.99f, 0.02f, null)!! < 0.30f)
        assertTrue(RoutedRating.decide(Domain.DRAWING, sensitive, 0.99f, 0.97f, null)!! < 0.30f)
        assertTrue(RoutedRating.decide(Domain.MIXED, sensitive, 0.98f, 0.03f, null)!! < 0.30f)
        assertTrue(RoutedRating.decide(Domain.DRAWING, null, 0.04f, 0.99f, null)!! < 0.30f)
    }

    @Test fun photographsAndScreenshotsIgnoreUnrelatedDrawingScores() {
        for (domain in listOf(Domain.PHOTO, Domain.OTHER)) {
            assertTrue(RoutedRating.decide(domain, explicit, 0.04f, 0.99f, 0.08f)!! < 0.30f)
            assertTrue(RoutedRating.decide(domain, sensitive, 0.97f, 0.01f, 0.95f)!! >= BinaryRating.STRONG)
            assertTrue(RoutedRating.decide(domain, explicit, 0.99f, 0.99f, 0.02f)!! < 0.30f)
        }
    }

    @Test fun malformedAndAbsentHeadsDoNotVote() {
        val bad = listOf(null, floatArrayOf(), FloatArray(4), floatArrayOf(0f, 0f, 0f, Float.NaN),
            floatArrayOf(0f, 0f, 0f, 1.2f), floatArrayOf(1f, 0f))
        for (scores in bad) {
            assertNull(RoutedRating.decide(Domain.DRAWING, scores, Float.NaN, 0.97f, null))
            assertEquals(0.2f, RoutedRating.decide(Domain.DRAWING, scores, 0.2f, null, null)!!, 0f)
        }
        assertNull(RoutedRating.decide(Domain.PHOTO, explicit, Float.POSITIVE_INFINITY, 1f, -1f))
        assertNull(RoutedRating.decide(Domain.MIXED, null, null, null, null))
    }

    @Test fun suggestivePhotoAndHighSafetyAloneStayBelowTheThreshold() {
        val suggestive = floatArrayOf(0.03f, 0.02f, 0.01f, 0.93f, 0.01f)
        assertEquals(0.03f, RoutedRating.explicitProbability(suggestive)!!, 0.0001f)
        assertNull(RoutedRating.explicitProbability(floatArrayOf(1f, 0f, 0f, 1f, 0f)))
        assertNull(RoutedRating.explicitProbability(floatArrayOf(1f, Float.NaN, 0f, 0f, 0f)))
        for (domain in listOf(Domain.PHOTO, Domain.MIXED, Domain.OTHER)) {
            assertTrue(RoutedRating.decide(domain, sensitive, 0.95f, 0.01f, 0.30f)!! < 0.40f)
        }
        assertTrue(RoutedRating.photoConflict(0.95f, 0.30f))
        assertTrue(!RoutedRating.photoConflict(0.97f, 0.93f))
    }

    @Test fun disputedArtGetsReviewedAndOneHeadCannotPromoteIt() {
        assertTrue(RoutedRating.needsReview(explicit, 0.10f, 0.15f))
        assertTrue(!RoutedRating.needsReview(sensitive, 0.05f, 0.04f))
        assertTrue(RoutedRating.decide(Domain.DRAWING, explicit, 0.04f, 0.10f, null, 0.03f)!! < 0.30f)
        assertTrue(RoutedRating.decide(Domain.DRAWING, explicit, 0.04f, 0.10f, null)!! < 0.30f)
        assertTrue(RoutedRating.decide(Domain.DRAWING, sensitive, 0.96f, 0.93f, null, 0.96f)!! > 0.90f)
        assertTrue(RoutedRating.decide(Domain.DRAWING, sensitive, 0.96f, 0.93f, null, 0.10f)!! < 0.30f)
        assertEquals(Domain.PHOTO, RoutedRating.subjectDomain(Domain.MIXED, 0.99f, 0.05f, 0.05f))
        assertEquals(Domain.MIXED, RoutedRating.subjectDomain(Domain.MIXED, 0.99f, 0.95f, 0.05f))
    }
}
