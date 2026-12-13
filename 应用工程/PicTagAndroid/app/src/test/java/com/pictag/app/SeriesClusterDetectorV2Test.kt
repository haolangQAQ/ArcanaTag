package com.pictag.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.pictag.app.data.AiFeatureCodec
import com.pictag.app.data.MediaAiFeatureEntity
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.SeriesClusterDetector
import com.pictag.app.data.SeriesClusterKind
import com.pictag.app.data.tagsToJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SeriesClusterDetectorV2Test {
    private fun makeImage(
        id: Long,
        name: String,
        w: Int = 1000,
        h: Int = 1400,
        tags: List<String> = listOf("兽人男性", "胶衣"),
        hash: String? = "hash_$id",
        pHash: String? = null,
        takenAt: Long = 1_700_000_000_000L + id * 1000L,
    ) = MediaEntity(
        id = id,
        displayName = name,
        mimeType = "image/jpeg",
        mediaType = "image",
        encryptedName = "$id.bin",
        encryptedThumbName = null,
        sizeBytes = 2048L,
        width = w,
        height = h,
        durationMs = null,
        takenAt = takenAt,
        importedAt = takenAt,
        tagsJson = tagsToJson(tags),
        tagStatus = "done",
        contentHash = hash,
        perceptualHash = pHash,
    )

    @Test
    fun twitter15CharIdPrefixPairsVisualAltDiffsCleanly() {
        val tw1 = makeImage(1, "HN9TLgmbYAAEVlw.jpg", w = 1200, h = 1600, pHash = "0f0f0f0f0f0f0f0f")
        val tw2 = makeImage(2, "HN9TLe_akAAyCrp.jpg", w = 1200, h = 1600, pHash = "0f0f0f0f0f0f0f0e")
        val other = makeImage(3, "unrelated_pic.jpg", w = 800, h = 800, tags = listOf("风景"))

        assertEquals("HN9TL", SeriesClusterDetector.extractTwitterPrefix5(tw1.displayName))
        assertEquals("HN9TL", SeriesClusterDetector.extractTwitterPrefix5(tw2.displayName))
        assertNull(SeriesClusterDetector.extractTwitterPrefix5("123456789012345.jpg"))

        val clusters = SeriesClusterDetector.detect(
            allMedia = listOf(tw1, tw2, other),
            albums = emptyList(),
        )
        assertTrue(clusters.isNotEmpty())
        val alt = clusters.firstOrNull { it.kind == SeriesClusterKind.VISUAL_ALT }
        assertNotNull(alt)
        assertEquals(setOf(1L, 2L), alt!!.items.map { it.id }.toSet())
    }

    @Test
    fun maskedBlockSignatureAllowsSimilarityAcrossTextBubbleDifference() {
        val bmpA = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val bmpB = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val paint = Paint()
        val ca = Canvas(bmpA)
        val cb = Canvas(bmpB)
        for (y in 0 until 128 step 16) {
            for (x in 0 until 128 step 16) {
                paint.color = Color.rgb(60 + x, 40 + y, 130)
                ca.drawRect(x.toFloat(), y.toFloat(), x + 16f, y + 16f, paint)
                cb.drawRect(x.toFloat(), y.toFloat(), x + 16f, y + 16f, paint)
            }
        }
        // Paint speech bubble in top-left quadrant of B
        paint.color = Color.WHITE
        cb.drawRect(0f, 0f, 64f, 64f, paint)
        val sigA = AiFeatureCodec.computeBlockSignature(bmpA)
        val sigB = AiFeatureCodec.computeBlockSignature(bmpB, listOf(RectF(0f, 0f, 0.5f, 0.5f)))
        bmpA.recycle()
        bmpB.recycle()

        val img1 = makeImage(10, "comic_clean.webp", tags = listOf("少女", "制服"))
        val img2 = makeImage(11, "comic_dialogue.webp", tags = listOf("少女", "制服"))
        val unrelated = makeImage(12, "other_scene.webp", w = 1600, h = 900, tags = listOf("风景"))

        val f1 = MediaAiFeatureEntity(mediaId = 10, blockHash = sigA, stageMask = 1)
        val f2 = MediaAiFeatureEntity(mediaId = 11, blockHash = sigB, stageMask = 1)
        val features = mapOf(10L to f1, 11L to f2)

        val compHits = SeriesClusterDetector.findSimilarByComposition(
            targetId = 10L,
            allMedia = listOf(img1, img2, unrelated),
            aiFeatures = features,
        )
        assertTrue(compHits.isNotEmpty())
        assertEquals(11L, compHits.first().entity.id)
        assertFalse(12L in compHits.map { it.entity.id })
    }

    @Test
    fun findSimilarByStyleOrCharacterRanksBySiglipAndSparseCohesion() {
        val targetVec = FloatArray(768) { if (it % 2 == 0) 0.4f else 0.1f }
        val sameStyleVec = FloatArray(768) { if (it % 2 == 0) 0.39f else 0.11f }
        val diffStyleVec = FloatArray(768) { if (it % 2 == 0) -0.4f else 0.4f }

        val target = makeImage(1, "wolf_hero.webp", tags = listOf("兽人男性", "项圈", "狼人"))
        val same = makeImage(2, "wolf_hero_2.webp", tags = listOf("兽人男性", "项圈"))
        val different = makeImage(3, "landscape.webp", tags = listOf("风景", "夕阳"))

        val features = mapOf(
            1L to MediaAiFeatureEntity(mediaId = 1, siglipVec = AiFeatureCodec.encodeFloat16Vector(targetVec)),
            2L to MediaAiFeatureEntity(mediaId = 2, siglipVec = AiFeatureCodec.encodeFloat16Vector(sameStyleVec)),
            3L to MediaAiFeatureEntity(mediaId = 3, siglipVec = AiFeatureCodec.encodeFloat16Vector(diffStyleVec)),
        )
        val styleHits = SeriesClusterDetector.findSimilarByStyleOrCharacter(
            targetId = 1L,
            allMedia = listOf(target, same, different),
            aiFeatures = features,
        )
        assertEquals(listOf(2L), styleHits.map { it.entity.id })
    }

    @Test
    fun strictExactMatchDistinguishesIdenticalVsLocalizedDiffsAndVerticalMangaStrips() {
        val baseBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val reencodeBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val localDiffBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val paint = Paint()
        val c1 = Canvas(baseBmp)
        val c2 = Canvas(reencodeBmp)
        val c3 = Canvas(localDiffBmp)
        for (y in 0 until 128 step 16) {
            for (x in 0 until 128 step 16) {
                paint.color = Color.rgb(50 + x, 70 + y, 120)
                c1.drawRect(x.toFloat(), y.toFloat(), x + 16f, y + 16f, paint)
                paint.color = Color.rgb(52 + x, 71 + y, 121)
                c2.drawRect(x.toFloat(), y.toFloat(), x + 16f, y + 16f, paint)
                c3.drawRect(x.toFloat(), y.toFloat(), x + 16f, y + 16f, paint)
            }
        }
        // Modify 1 corner quadrant (4 of 16 cells) cleanly on localDiffBmp
        paint.color = Color.rgb(245, 220, 40)
        c3.drawRect(0f, 0f, 48f, 48f, paint)

        val sigBase = AiFeatureCodec.computeBlockSignature(baseBmp)
        val sigReencode = AiFeatureCodec.computeBlockSignature(reencodeBmp)
        val sigDiff = AiFeatureCodec.computeBlockSignature(localDiffBmp)
        baseBmp.recycle()
        reencodeBmp.recycle()
        localDiffBmp.recycle()

        assertTrue(AiFeatureCodec.strictBlockExactMatch(sigBase, sigReencode))
        assertFalse(AiFeatureCodec.strictBlockExactMatch(sigBase, sigDiff))
        val diffScore = AiFeatureCodec.localDiffSignatureScore(sigBase, sigDiff)
        assertTrue("Expected localDiffSignatureScore >= 0.76, got $diffScore", diffScore >= 0.76f)

        // Vertical manga strips: tall variable heights with same width + close timestamps
        val strip1 = makeImage(
            id = 20,
            name = "strip_01.webp",
            w = 800,
            h = 2600,
            pHash = "1111111111111111",
            takenAt = 1_700_000_000_000L,
        )
        val strip2 = makeImage(
            id = 21,
            name = "strip_02.webp",
            w = 802,
            h = 1950,
            pHash = "2222222222222222",
            takenAt = 1_700_000_050_000L,
        )
        val clusters = SeriesClusterDetector.detect(
            allMedia = listOf(strip1, strip2),
            albums = emptyList(),
        )
        val vertical = clusters.firstOrNull { it.kind == SeriesClusterKind.VERTICAL_MANGA }
        assertNotNull("Expected VERTICAL_MANGA cluster for tall matching-width strips", vertical)
        assertEquals(listOf(20L, 21L), vertical!!.items.map { it.id })

        // Micro-diff with phashDist == 0 + aspect match triggers VISUAL_ALT
        val d1 = makeImage(id = 30, name = "a.png", w = 1000, h = 1400, pHash = "aaaaaaaaaaaaaaaa", hash = "ha")
        val d2 = makeImage(id = 31, name = "b.png", w = 1000, h = 1400, pHash = "aaaaaaaaaaaaaaaa", hash = "hb")
        val altClusters = SeriesClusterDetector.detect(listOf(d1, d2), emptyList())
        assertTrue(altClusters.any { it.kind == SeriesClusterKind.VISUAL_ALT && it.items.size == 2 })
    }
}
