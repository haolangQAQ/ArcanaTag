package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Hotfix9Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun termsAreDirectedAndChinesePhrasesAreStable() {
        val catalog = TagCatalog.load(context)
        val dict = ConceptDictionary.load(context, catalog)
        assertEquals(dict.parse("白发 眼镜 黑丝"), dict.parse("白毛戴着眼镜穿着黑色丝袜"))
        assertEquals(dict.parse("玩乳头"), dict.parse("玩弄乳頭"))
        val root = dict.parse("乳头").single()
        assertFalse("nipple_play" in root.ids)
        assertTrue("nipple_tweak" in dict.expand(root).ids)
        assertFalse("nipples" in dict.expand(dict.parse("捏乳头").single()).ids)
        assertTrue("nipple_pull" in dict.parse("排除乳頭").single().ids)
        assertEquals("blindfold", catalog.idByZh["遮眼布"])
        assertEquals("eyepatch", catalog.idByZh["单眼眼罩"])
        assertNull(catalog.idByZh["眼罩"])
    }

    @Test fun actionGateUsesOnlyEvidenceForTheSpecificConcept() {
        val catalog = TagCatalog.load(context)
        val parent = catalog.mapScoresDetailed(mapOf("nipples" to 0.99f))
        assertFalse(parent.matched.any { it.first.id == "nipple_play" })
        val below = mapOf("nipple_play" to ActionScore(0.6f, 0.7f))
        val above = mapOf("nipple_play" to ActionScore(0.8f, 0.7f))
        assertFalse(catalog.mapScoresDetailed(emptyMap(), actions = below).matched.any { it.first.id == "nipple_play" })
        assertTrue(catalog.mapScoresDetailed(emptyMap(), actions = above).matched.any { it.first.id == "nipple_play" })
    }

    @Test fun incompleteTranslationPackIsNeverActivated() = kotlinx.coroutines.runBlocking {
        val tmp = java.io.File.createTempFile("truncated", ".part", context.cacheDir)
        try {
            val failure = runCatching {
                TranslationPack.verifyCopy(byteArrayOf(1, 2, 3).inputStream(), tmp) {}
            }
            assertTrue(failure.isFailure)
            assertNull(TranslationPack.active(context))
        } finally {
            tmp.delete()
        }
    }

    @Test fun manualOverridesAndMissingEvidenceCannotDowngradeTheRating() {
        val item = MediaEntity(displayName = "a.png", mimeType = "image/png", mediaType = "image",
            encryptedName = "file", encryptedThumbName = null, sizeBytes = 1, width = 1, height = 1,
            durationMs = null, takenAt = 0, importedAt = 0, isR18 = true)
        val prediction = TaggingResult(tags = emptyList(), isR18 = false)
        assertTrue(BinaryRating.commit(item, item, prediction.copy(ratingReview = true)))
        assertTrue(BinaryRating.commit(item.copy(manualR18 = true), item, prediction))
        assertTrue(BinaryRating.commit(item.copy(ratingEditedAt = 1), item, prediction))
        assertFalse(BinaryRating.commit(item.copy(manualR18 = false), item, prediction.copy(isR18 = true)))
        assertFalse(BinaryRating.commit(item, item, prediction))
    }

    @Test fun optionalRatingIsBoundToItsEncoderAndLicense() {
        val sha = "a".repeat(64)
        val source = JSONObject().put("id", "fixture").put("license", "MIT").put("sha256", sha)
        val weights = JSONArray().also { array -> repeat(1792) { array.put(0) } }
        val probe = JSONObject().put("bias", 0).put("threshold", 0.5).put("safetyWeight", 1).put("weights", weights)
        val data = JSONObject().put("version", 1).put("license", "Apache-2.0").put("encoderSha256", sha)
            .put("sources", JSONArray().put(source)).put("rating", probe)
        val heads = SpecialistHeads.parse(data, emptySet())
        val x = FloatArray(768) { 1f }
        val y = FloatArray(1024) { 1f }
        assertEquals(0.8f, heads.predict(sha, x, y, 0.8f).rating!!, 1e-5f)
        assertNull(heads.predict("other", x, y, 0.8f).rating)
        assertNull(heads.predict(sha, x, y, null).rating)
        source.put("license", "unknown")
        assertTrue(runCatching { SpecialistHeads.parse(data, emptySet()) }.isFailure)
        assertNull(BinaryRating.probability(floatArrayOf(Float.NaN, 0f)))
        assertTrue(BinaryRating.legacyProbability(floatArrayOf(1000f, -1000f))!! > 0.99f)
    }
}
