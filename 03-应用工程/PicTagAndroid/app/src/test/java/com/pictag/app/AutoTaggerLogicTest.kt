package com.pictag.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.GifHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pure-logic parts of the tagger that can run without the ONNX models. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    @Test
    fun wdConvNextInputCentersAspectRatioWithWhitePadding() {
        val tagger = AutoTagger(ApplicationProvider.getApplicationContext())
        val size = 448
        val plane = size * size

        // v3.2.2 契约：NCHW、**BGR**、[-1,1]，白底等比居中。
        fun assertPixelBgr(data: FloatArray, x: Int, y: Int, b: Float, g: Float, r: Float) {
            val idx = y * size + x
            assertEquals("B at ($x,$y)", b, data[idx], 0.02f)
            assertEquals("G at ($x,$y)", g, data[plane + idx], 0.02f)
            assertEquals("R at ($x,$y)", r, data[plane * 2 + idx], 0.02f)
        }

        // Landscape 200x100 -> 448x224 centered vertically (y in 112..336)
        val landscape = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        val landOut = try {
            tagger.wdConvNextInput(landscape)
        } finally {
            landscape.recycle()
        }
        assertEquals(3 * plane, landOut.size)
        assertPixelBgr(landOut, 224, 10, 1f, 1f, 1f)
        assertPixelBgr(landOut, 224, 438, 1f, 1f, 1f)
        assertPixelBgr(landOut, 224, 224, -1f, -1f, 1f)

        // Portrait 100x200 -> 224x448 centered horizontally (x in 112..336)
        val portrait = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        val portOut = try {
            tagger.wdConvNextInput(portrait)
        } finally {
            portrait.recycle()
        }
        assertEquals(3 * plane, portOut.size)
        assertPixelBgr(portOut, 10, 224, 1f, 1f, 1f)
        assertPixelBgr(portOut, 438, 224, 1f, 1f, 1f)
        assertPixelBgr(portOut, 224, 224, -1f, 1f, -1f)

        // Square 128x128 -> fills entire 448x448
        val square = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }
        val sqOut = try {
            tagger.wdConvNextInput(square)
        } finally {
            square.recycle()
        }
        assertEquals(3 * plane, sqOut.size)
        assertPixelBgr(sqOut, 0, 0, 1f, -1f, -1f)
        assertPixelBgr(sqOut, 224, 224, 1f, -1f, -1f)
    }

    @Test
    fun topLeftSquareInputAlignsTopLeftWithPadColor() {
        val tagger = AutoTagger(ApplicationProvider.getApplicationContext())
        val size = 64
        val plane = size * size

        fun assertPixelRgb(data: FloatArray, x: Int, y: Int, r: Float, g: Float, b: Float) {
            val idx = y * size + x
            assertEquals("R at ($x,$y)", r, data[idx], 0.02f)
            assertEquals("G at ($x,$y)", g, data[plane + idx], 0.02f)
            assertEquals("B at ($x,$y)", b, data[plane * 2 + idx], 0.02f)
        }

        // Landscape 200x100 -> 64x32 at top-left, gray padding below
        val gray = Color.rgb(114, 114, 114)
        val grayF = 114f / 255f
        val landscape = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        val landOut = try {
            tagger.topLeftSquareInput(landscape, size, gray)
        } finally {
            landscape.recycle()
        }
        assertEquals(3 * plane, landOut.size)
        assertPixelRgb(landOut, 16, 16, 1f, 0f, 0f)
        assertPixelRgb(landOut, 16, 56, grayF, grayF, grayF)

        // Portrait 100x200 -> 32x64 at top-left, black padding on right
        val portrait = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        val portOut = try {
            tagger.topLeftSquareInput(portrait, size, Color.BLACK)
        } finally {
            portrait.recycle()
        }
        assertEquals(3 * plane, portOut.size)
        assertPixelRgb(portOut, 16, 16, 0f, 1f, 0f)
        assertPixelRgb(portOut, 56, 16, 0f, 0f, 0f)

        // Square 64x64 -> fills entire 64x64
        val square = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }
        val sqOut = try {
            tagger.topLeftSquareInput(square, size, Color.BLACK)
        } finally {
            square.recycle()
        }
        assertEquals(3 * plane, sqOut.size)
        assertPixelRgb(sqOut, 0, 0, 0f, 0f, 1f)
        assertPixelRgb(sqOut, 60, 60, 0f, 0f, 1f)
    }
}
