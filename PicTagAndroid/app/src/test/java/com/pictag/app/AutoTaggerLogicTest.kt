package com.pictag.app

import com.pictag.app.data.AutoTagger
import com.pictag.app.data.GifHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic parts of the tagger that can run without the ONNX models. */
class AutoTaggerLogicTest {
    @Test
    fun cropsBoostLocalDetailsButNotWholePictureTags() {
        val full = mapOf(
            "solo" to 0.90f,
            "explicit" to 0.20f,
            "general" to 0.05f,
            "feet" to 0.10f,
            "collar" to 0.60f,
        )
        val topCrop = mapOf(
            "portrait" to 0.95f,
            "general" to 0.90f,
            "no_humans" to 0.10f,
            "collar" to 0.50f,
        )
        val bottomCrop = mapOf(
            "feet" to 0.80f,
            "foot_focus" to 0.85f,
            "no_humans" to 0.88f,
            "feet_out_of_frame" to 0.70f,
            "head_out_of_frame" to 0.92f,
            "explicit" to 0.70f,
            "male_focus" to 0.50f,
        )

        val fused = AutoTagger.mergeMultiCropScores(full, listOf(topCrop, bottomCrop))

        // Local detail found only in a crop is added, slightly attenuated.
        assertEquals(0.80f * 0.94f, fused.getValue("feet"), 0.0001f)
        // A weaker crop score never lowers the full-image score.
        assertEquals(0.60f, fused.getValue("collar"), 0f)
        // Explicit stays crop-boostable so R18 recall is not reduced.
        assertEquals(0.70f * 0.94f, fused.getValue("explicit"), 0.0001f)
        assertEquals(0.50f * 0.94f, fused.getValue("male_focus"), 0.0001f)

        // Whole-picture judgements keep the full-image value (or stay absent).
        assertEquals(0.90f, fused.getValue("solo"), 0f)
        assertEquals(0.05f, fused.getValue("general"), 0f)
        listOf("portrait", "no_humans", "foot_focus", "feet_out_of_frame", "head_out_of_frame")
            .forEach { tag -> assertFalse("$tag must not come from a crop", tag in fused) }

        // The inputs are not mutated.
        assertEquals(0.10f, full.getValue("feet"), 0f)
    }

    @Test
    fun fullImageOnlyCoversCompositionRatingAndFramingTags() {
        listOf(
            "solo", "1girl", "multiple_boys", "full_body", "close-up",
            "no_humans", "scenery", "general", "sensitive", "questionable",
            "cropped_legs", "out_of_frame", "lower_body", "ass_focus", "solo_focus",
        ).forEach { assertTrue(it, AutoTagger.isFullImageOnly(it)) }

        listOf(
            "explicit", "feet", "ass", "collar", "furry", "male_focus",
            // Clothing, not framing: must stay crop-boostable.
            "cropped_jacket", "cropped_shirt",
        ).forEach { assertFalse(it, AutoTagger.isFullImageOnly(it)) }
    }

    @Test
    fun videoFrameSkippingKeepsAtLeastOneFrame() {
        // Ordinary frames are always analysed.
        assertFalse(AutoTagger.shouldSkipVideoFrame(false, false, 0, false))
        assertFalse(AutoTagger.shouldSkipVideoFrame(false, false, 3, true))

        // A black/solid opening frame is skipped even when it is the first sample.
        assertTrue(AutoTagger.shouldSkipVideoFrame(true, false, 0, false))
        // Flat or repeated frames in the middle are skipped.
        assertTrue(AutoTagger.shouldSkipVideoFrame(true, false, 2, false))
        assertTrue(AutoTagger.shouldSkipVideoFrame(false, true, 2, false))
        // ...including the last sample once something was analysed.
        assertTrue(AutoTagger.shouldSkipVideoFrame(true, false, 1, true))
        assertTrue(AutoTagger.shouldSkipVideoFrame(false, true, 1, true))

        // Last sample with nothing analysed so far: use it rather than return nothing.
        assertFalse(AutoTagger.shouldSkipVideoFrame(true, false, 0, true))
    }

    @Test
    fun gifHeaderParserInspectsAnimatedSingleAndNonGifStreams() {
        val animatedGif = byteArrayOf(
            // Header GIF89a
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61,
            // Logical Screen Descriptor: 100x80, no GCT
            0x64, 0x00, 0x50, 0x00, 0x00, 0x00, 0x00,
            // GCE frame 1: delay 15 (=150ms)
            0x21, 0xF9.toByte(), 0x04, 0x00, 0x0F, 0x00, 0x00, 0x00,
            // Image descriptor frame 1 (no LCT, 1 data block)
            0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0x02, 0x02, 0x44, 0x01, 0x00,
            // GCE frame 2: delay 20 (=200ms)
            0x21, 0xF9.toByte(), 0x04, 0x00, 0x14, 0x00, 0x00, 0x00,
            // Image descriptor frame 2
            0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0x02, 0x02, 0x44, 0x01, 0x00,
            // Trailer
            0x3B,
        )
        val infoAnimated = GifHeaderParser.inspectBytes(animatedGif)
        assertTrue(infoAnimated.isGif)
        assertEquals(100, infoAnimated.width)
        assertEquals(80, infoAnimated.height)
        assertEquals(2, infoAnimated.frameCount)
        assertEquals(350, infoAnimated.totalDurationMs)

        val singleGif = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x37, 0x61,
            0x20, 0x00, 0x20, 0x00, 0x00, 0x00, 0x00,
            0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0x02, 0x02, 0x44, 0x01, 0x00,
            0x3B,
        )
        val infoSingle = GifHeaderParser.inspectBytes(singleGif)
        assertTrue(infoSingle.isGif)
        assertEquals(1, infoSingle.frameCount)

        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0, 0, 0, 0, 0)
        val infoPng = GifHeaderParser.inspectBytes(pngHeader)
        assertFalse(infoPng.isGif)
        assertEquals(0, infoPng.frameCount)
    }
}
