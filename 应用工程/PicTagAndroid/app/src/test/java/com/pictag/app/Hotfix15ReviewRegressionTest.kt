package com.pictag.app

import com.pictag.app.data.BinaryRating
import com.pictag.app.data.FrameCoverage
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.R18TagEvidence
import com.pictag.app.data.RatingDecision
import com.pictag.app.data.RatingEvidence
import com.pictag.app.data.RoutedRating
import com.pictag.app.data.TaggingResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** hotfix.15 最终审查 §10 的确定性回归用例（纯逻辑部分）。 */
@RunWith(RobolectricTestRunner::class)
class Hotfix15ReviewRegressionTest {
    private fun entity(
        isR18: Boolean = false,
        manualR18: Boolean? = null,
        modelR18: Boolean? = null,
        ratingEditedAt: Long = 0,
        ratingReview: Boolean = false,
        tagStatus: String = "done",
    ) = MediaEntity(
        displayName = "a.png", mimeType = "image/png", mediaType = "image",
        encryptedName = "file", encryptedThumbName = null, sizeBytes = 1, width = 1, height = 1,
        durationMs = null, takenAt = 0, importedAt = 0, isR18 = isR18,
        manualR18 = manualR18, modelR18 = modelR18, ratingEditedAt = ratingEditedAt,
        ratingReview = ratingReview, tagStatus = tagStatus,
    )

    @Test
    fun missingFullEvidenceIsNotTurnedIntoConfidentNegativeByWeakPanels() {
        // 审查 §5.3 的静态反例：null + [0.85, 0.12] 过去返回 0.12。
        assertNull(BinaryRating.withPanels(null, listOf(0.85f, 0.12f)))
        assertNull(BinaryRating.withPanels(null, listOf(0.90f, 0.89f)))
        assertNull(BinaryRating.withPanels(null, emptyList()))
        assertEquals(0.96f, BinaryRating.withPanels(null, listOf(0.96f))!!, 0f)
        // 有整图证据时保持旧行为。
        assertEquals(0.2f, BinaryRating.withPanels(0.2f, listOf(0.85f, 0.12f))!!, 0f)
        assertEquals(0.7f, BinaryRating.withPanels(0.2f, listOf(0.85f, 0.7f))!!, 0f)
        assertEquals(0.96f, BinaryRating.withPanels(0.2f, listOf(0.96f))!!, 0f)
    }

    @Test
    fun oneLowScoredFrameWithOtherMissingFramesMustReview() {
        // 审查 §5.2：一帧 0.1 成功、其余帧评分缺失，不能当成已确认全年龄。
        val missingOthers = FrameCoverage(
            basePlanned = 10, baseDecoded = 10, baseScored = 1, baseMissing = 9,
        )
        assertTrue(missingOthers.needsReview())
        assertTrue(missingOthers.scoreCoverage < 0.2f)

        val complete = FrameCoverage(
            basePlanned = 10, baseDecoded = 10, baseSkipped = 1, baseScored = 9, baseMissing = 0,
            extraPlanned = 2, extraScored = 2, extraMissing = 0,
        )
        assertFalse(complete.needsReview())
        assertEquals(1f, complete.scoreCoverage, 0f)

        val sceneGap = complete.copy(scenePlanned = 2, sceneCovered = 1)
        assertTrue("场景帧未覆盖必须待复核", sceneGap.needsReview())

        val extraMissing = complete.copy(extraMissing = 1)
        assertTrue("补充/邻帧评分失败必须待复核", extraMissing.needsReview())

        val unconfirmed = complete.copy()
        assertTrue(unconfirmed.needsReview(positiveUnconfirmed = true))
    }

    @Test
    fun staleMarkerDistinguishesCarriedOverRatingFromNewConclusion() {
        val reviewResult = TaggingResult(tags = emptyList(), isR18 = false, ratingReview = true)
        // 首次打标（pending、无旧结果）不算陈旧。
        assertFalse(BinaryRating.stale(entity(tagStatus = "pending"), reviewResult))
        // 旧结果存在且本次证据不足 → 陈旧。
        assertTrue(BinaryRating.stale(entity(isR18 = true, modelR18 = true), reviewResult))
        assertTrue(BinaryRating.stale(entity(isR18 = false, tagStatus = "done"), reviewResult))
        assertFalse("可靠新结论不陈旧", BinaryRating.stale(entity(isR18 = true), reviewResult.copy(ratingReview = false)))
    }

    @Test
    fun manualRatingAndConcurrentEditsAlwaysWin() {
        val current = entity(isR18 = true, manualR18 = true, ratingEditedAt = 5)
        val observed = entity(isR18 = true, manualR18 = true, ratingEditedAt = 5)
        val newResult = TaggingResult(tags = emptyList(), isR18 = false)
        assertTrue(BinaryRating.commit(current, observed, newResult))
        assertFalse(BinaryRating.commit(entity(manualR18 = false), observed, newResult.copy(isR18 = true)))
        // 重打期间人工编辑：保留当前值。
        assertTrue(BinaryRating.commit(entity(isR18 = true, ratingEditedAt = 9), observed, newResult))
        // 旧 R18 + 证据不足：保留旧展示值，但由 ratingReview + ratingStale 标注。
        assertTrue(BinaryRating.commit(entity(isR18 = true, modelR18 = true), observed, newResult.copy(ratingReview = true)))
        // 无旧结果 + 证据不足：保持全年龄并待复核。
        assertFalse(BinaryRating.commit(entity(isR18 = false, tagStatus = "pending"), entity(tagStatus = "pending"), newResult.copy(ratingReview = true)))
    }

    @Test
    fun derivedExplicitNeverFeedsRawEvidence() {
        val snapshot = R18TagEvidence.snapshot(
            mapOf(
                "explicit" to 0.95f, // 派生回写值，不得进入原始证据
                "sex" to 0.82f,
                "nude" to 0.71f,
                "kiss" to 0.9f,
                "child" to 0.8f,
                "1girl" to 0.99f,
                "sex_toy" to 0.04f, // 低于快照阈值
            ),
        )
        assertFalse("派生 explicit 不得回流", "explicit" in snapshot)
        assertFalse("年龄标签不参与自动分级证据", "child" in snapshot)
        assertFalse("普通标签不入表", "1girl" in snapshot)
        assertFalse(snapshot.containsKey("sex_toy"))
        assertEquals(0.82f, snapshot["sex"]!!, 0f)
        val groups = R18TagEvidence.groups(snapshot)
        assertEquals(0.82f, groups["explicit_act"]!!, 0f)
        assertEquals(0.71f, groups["explicit_nudity"]!!, 0f)
        assertEquals(0.9f, groups["suggestive"]!!, 0f)
    }

    @Test
    fun ratingEvidenceKeepsRawExplicitAndDecisionReason() {
        val evidence = RatingEvidence(
            domain = RoutedRating.Domain.DRAWING,
            subjectDomain = RoutedRating.Domain.DRAWING,
            real = 0.1f,
            realRaw = floatArrayOf(0.1f, 0.9f),
            styles = null,
            wdGrades = floatArrayOf(0.2f, 0.1f, 0.1f, 0.05f),
            wdExplicitRaw = 0.05f,
            safety = 0.2f,
            safetyRaw = floatArrayOf(0.7f, 0.2f, 0.1f),
            anime = 0.3f,
            animeRaw = floatArrayOf(0.6f, 0.1f, 0.3f),
            s36 = null,
            s36Raw = null,
            explicit = null,
            explicitRaw = null,
            explicitSource = "not_run_drawing",
            tagEvidence = mapOf("sex" to 0.8f),
            conflict = false,
            missing = listOf("s36", "explicit"),
            threshold = 0.5f,
        )
        val json = evidence.toJson()
        assertEquals(0.05, json.getDouble("wdExplicitRaw"), 1e-4)
        assertEquals(0.8, json.getJSONObject("tagEvidence").getDouble("sex"), 1e-4)
        assertFalse("不得把派生 explicit 当作原始证据", json.getJSONObject("tagEvidence").has("explicit"))
        val decision = RatingDecision(
            isR18 = false, score = 0.3f, review = false, reason = "below_threshold", threshold = 0.5f,
        )
        assertEquals("routed-15", decision.strategyVersion)
    }

    @Test
    fun thresholdsAreReadFromOneEffectiveValue() {
        assertEquals(0.65f, BinaryRating.threshold(mapOf(BinaryRating.SETTING to 0.65f)), 0f)
        assertEquals(0.5f, BinaryRating.threshold(emptyMap()), 0f)
        assertEquals(0.8f, BinaryRating.threshold(mapOf(BinaryRating.SETTING to 0.99f)), 0f)
    }
}
