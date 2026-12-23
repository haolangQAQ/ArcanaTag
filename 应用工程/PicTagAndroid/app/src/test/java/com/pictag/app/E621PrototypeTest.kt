package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.FrameEvidence
import com.pictag.app.data.RoutedRating.Domain
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.VideoSampling
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * hotfix.15 / e621 D2 + D3:
 * - species cardinality guard (one concrete species family per character, family de-dup, early-return fix)
 * - video/GIF 1 fps sampling with floor/ceiling caps.
 */
@RunWith(RobolectricTestRunner::class)
class E621PrototypeTest {
    private val catalog get() = TagCatalog.load(ApplicationProvider.getApplicationContext<Context>())

    private fun labels(
        wd: Map<String, Float>,
        jtp: Map<String, Float> = emptyMap(),
        domain: Domain = Domain.DRAWING,
    ) = catalog.mapScoresDetailed(wd, jtpScores = jtp, domain = domain).matched.map { it.first.id }.toSet()

    @Test
    fun soloKeepsOnlyOneConcreteSpecies() {
        val ids = labels(
            mapOf(
                "solo" to .92f, "furry" to .90f, "pawpads" to .60f,
                "wolf" to .86f, "fox" to .80f, "cat" to .62f, "dragon" to .55f,
            ),
        )
        assertTrue("solo" in ids)
        assertTrue("wolf" in ids)
        assertFalse("fox" in ids)
        assertFalse("cat" in ids)
        assertFalse("dragon" in ids)
    }

    @Test
    fun speciesCountNeverExceedsCharacterCount() {
        // e621_duo is a JTP-only label (rules empty), so exercise FrameEvidence.resolve directly.
        val ids = FrameEvidence.resolve(
            listOf("e621_duo" to .90f, "wolf" to .86f, "fox" to .80f, "cat" to .62f, "dragon" to .55f)
                .map { catalog.byId.getValue(it.first) to it.second },
        ).map { it.first.id }.toSet()
        val species = ids.count { it in setOf("wolf", "fox", "cat", "dragon") }
        assertTrue("species=$species ids=$ids", species <= 2)
        // Same-family fox is absorbed by the stronger wolf; cat is the second family.
        assertTrue("wolf" in ids)
        assertTrue("cat" in ids)
        assertFalse("fox" in ids)
    }

    @Test
    fun unknownGroupStillCapsSpeciesFamilies() {
        val ids = FrameEvidence.resolve(
            listOf("e621_group" to .90f, "wolf" to .86f, "fox" to .80f, "cat" to .70f, "dragon" to .65f)
                .map { catalog.byId.getValue(it.first) to it.second },
        ).map { it.first.id }.toSet()
        assertTrue("e621_group" in ids)
        val species = ids.count { it in setOf("wolf", "fox", "cat", "dragon") }
        assertTrue("species=$species ids=$ids", species <= 2)
    }

    @Test
    fun earlyReturnPathWithoutCountOrGenderStillAppliesSpeciesCeiling() {
        // Regression for FrameEvidence L42: no headcount/gender labels used to bypass the guard.
        val ids = FrameEvidence.resolve(
            listOf("wolf" to .86f, "fox" to .80f, "cat" to .62f, "dragon" to .55f)
                .map { catalog.byId.getValue(it.first) to it.second },
        ).map { it.first.id }.toSet()
        assertEquals(setOf("wolf", "cat"), ids)
    }

    @Test
    fun noHumansClearsSpeciesAndGender() {
        val ids = labels(mapOf("no_humans" to .92f, "wolf" to .86f, "1girl" to .70f, "solo" to .60f))
        assertTrue("no_humans" in ids)
        assertFalse("wolf" in ids)
        assertFalse("1girl" in ids)
        assertFalse("solo" in ids)
    }

    @Test
    fun soloNeverEmitsBothBinaryGenders() {
        for ((g, b) in listOf(.86f to .85f, .95f to .60f, .60f to .95f)) {
            val ids = labels(mapOf("solo" to .92f, "1girl" to g, "1boy" to b))
            assertFalse("both genders: $ids", "1girl" in ids && "1boy" in ids)
        }
    }

    @Test
    fun videoSamplingIsOneFramePerSecondWithCaps() {
        assertEquals(3, VideoSampling.frameTimesUs(2_000L).size)
        assertEquals(10, VideoSampling.frameTimesUs(10_000L).size)
        assertEquals(60, VideoSampling.frameTimesUs(60_000L).size)
        assertEquals(240, VideoSampling.frameTimesUs(240_000L).size)
        assertEquals(240, VideoSampling.frameTimesUs(300_000L).size)
        val t10 = VideoSampling.frameTimesUs(10_000L)
        assertEquals(1_000_000L, t10[1])
        assertEquals(9_000_000L, t10[9])
        assertTrue(t10.zipWithNext().all { (a, b) -> b > a })
        val short = VideoSampling.frameTimesUs(2_000L)
        assertEquals(3, short.size)
        assertEquals(0L, short.first())
        assertTrue(short.last() < 2_000_000L)
        val long = VideoSampling.frameTimesUs(300_000L)
        assertEquals(0L, long.first())
        assertTrue(long.last() < 300_000_000L)
        assertTrue(long.zipWithNext().all { (a, b) -> b > a })
    }
}
