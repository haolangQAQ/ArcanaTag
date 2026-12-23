package com.pictag.app

import com.pictag.app.data.FrameEvidence
import com.pictag.app.data.TimedConcept
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.TagRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualRuntimeRegressionsTest {
    @Test fun alignedPreviewSeparatesLocalizedChangesFromNoiseAndFlatBackground() {
        val width = 448
        val height = 280
        val base = IntArray(width * height) { i -> 30 + (i * 53 + i / width * 7) % 175 }
        val noise = IntArray(base.size) { i -> base[i] + (i % 7) - 3 }
        val translated = IntArray(base.size) { i -> base[(i - 1).coerceAtLeast(0)] }
        fun compares(a: IntArray, b: IntArray) =
            com.pictag.app.data.MangaContinuityAnalyzer.localizedPreviewChange(a, b, width, height)
        assertTrue(!compares(base, base))
        assertTrue(!compares(base, noise))
        assertTrue(!compares(base, translated))
        val blank = IntArray(base.size) { 255 }
        val text = blank.copyOf()
        for (x in 201..209) for (y in 154..163) {
            translated[y * width + x] = 255
            text[y * width + x] = 0
        }
        assertTrue(compares(base, translated))
        assertTrue(!compares(blank, text))
    }

    @Test fun keepOneFullFrameCountAndWeightUnevenSamplesByTime() {
        val catalog = TagCatalog(listOf("no_humans", "solo", "e621_duo", "1boy", "1girl", "glasses").map { id ->
            TagRule(id, id, id, "其他", listOf(listOf(id)), 0.5f, emptyList(), 0.5f, emptyList())
        })
        val scores = mapOf(
            "no_humans" to 0.74f, "solo" to 0.87f, "e621_duo" to 0.72f,
            "1boy" to 0.9f, "1girl" to 0.67f, "glasses" to 0.85f,
        )
        val retained = catalog.mapScores(scores).map { it.first.id }.toSet()
        assertEquals(setOf("solo", "1boy", "glasses"), retained)
        val samples = listOf(
            TimedConcept("solo", 0, 0.9f), TimedConcept("e621_duo", 500, 0.8f),
            TimedConcept("solo", 900, 0.9f), TimedConcept("solo", 1000, 0.9f),
        )
        assertEquals("solo", FrameEvidence.dominantCount(samples, 1000))
        assertEquals("e621_duo", FrameEvidence.dominantCount(samples.take(2), 1000))
    }

    @Test fun sceneChangesSupplementUniformSamplingWithoutDroppingTheEnd() {
        val uniform = listOf(0L, 30L, 60L, 90L)
        val probes = (0L..90L step 10).map { it to IntArray(64) { _ -> if (it < 70L) 45 else 180 } }
        assertEquals(listOf(0L, 30L, 60L, 70L, 90L), FrameEvidence.scenePlan(uniform, probes))
        assertEquals(uniform, FrameEvidence.scenePlan(uniform, probes.take(4)))
    }

    @Test fun acceptedTagsAreNeverCappedByTheLegacyPreference() {
        val catalog = TagCatalog((0..147).map { number ->
            val id = "fixture$number"
            TagRule(id, "样本$number", id, "其他", listOf(listOf(id)), 0.50f, emptyList(), 0.5f, emptyList())
        })
        for (count in listOf(0, 1, 34, 35, 36, 37, 64, 65, 100, 147)) {
            val scores = (0 until count).associate { "fixture$it" to 0.99f } + ("fixture147" to 0.01f)
            val matches = catalog.mapScores(scores, maxTags = 1)
            assertEquals(count, matches.size)
            assertTrue(matches.none { it.first.id == "fixture147" })
        }
    }
}
