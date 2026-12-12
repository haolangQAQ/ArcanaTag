package com.pictag.app

import com.pictag.app.data.PerceptualHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class PerceptualHashTest {
    private fun makePattern(freqX: Double, freqY: Double, brightnessOffset: Float = 0f): FloatArray {
        val size = PerceptualHash.SIZE
        return FloatArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            val v = 128.0 + 70.0 * cos(x * freqX) * sin(y * freqY) + brightnessOffset
            v.toFloat().coerceIn(0f, 255f)
        }
    }

    @Test
    fun identicalImagesHaveZeroDistance() {
        val img = makePattern(0.25, 0.35)
        val h1 = PerceptualHash.formatHex(PerceptualHash.computeDctHash(img))
        val h2 = PerceptualHash.formatHex(PerceptualHash.computeDctHash(img.copyOf()))
        assertEquals(0, PerceptualHash.hammingDistance(h1, h2))
        assertEquals(100, PerceptualHash.similarityPercent(0))
    }

    @Test
    fun brightnessShiftRemainsVerySimilar() {
        val img1 = makePattern(0.22, 0.31, brightnessOffset = 0f)
        val img2 = makePattern(0.22, 0.31, brightnessOffset = 22f)
        val h1 = PerceptualHash.formatHex(PerceptualHash.computeDctHash(img1))
        val h2 = PerceptualHash.formatHex(PerceptualHash.computeDctHash(img2))
        val dist = PerceptualHash.hammingDistance(h1, h2)
        assertTrue("Expected distance <= 6, was $dist", dist <= 6)
    }

    @Test
    fun distinctPatternsHaveLargeDistance() {
        val img1 = makePattern(0.18, 0.25)
        val img2 = makePattern(1.15, 0.95)
        val h1 = PerceptualHash.formatHex(PerceptualHash.computeDctHash(img1))
        val h2 = PerceptualHash.formatHex(PerceptualHash.computeDctHash(img2))
        val dist = PerceptualHash.hammingDistance(h1, h2)
        assertTrue("Expected distance > 8, was $dist", dist > 8)
    }

    @Test
    fun clustersGroupSimilarItemsAndExcludeSingletons() {
        val clusters = PerceptualHash.findSimilarClusters(
            items = listOf(
                1L to "0000000000000000",
                2L to "000000000000000f", // dist 4 from 1
                3L to "ffffffffffffffff", // singleton
                4L to "0f0f0f0f0f0f0f0f", // dist 32
                5L to "0f0f0f0f0f0f0f0e", // dist 1 from 4
            ),
            maxDistance = 8,
        )
        assertEquals(2, clusters.size)
        assertEquals(setOf(listOf(1L, 2L), listOf(4L, 5L)), clusters.toSet())
    }
}
