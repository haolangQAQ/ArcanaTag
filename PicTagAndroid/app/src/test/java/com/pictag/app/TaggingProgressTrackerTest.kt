package com.pictag.app

import com.pictag.app.data.TaggingItemOutcome
import com.pictag.app.data.TaggingProgressTracker
import com.pictag.app.data.TaggingStageWeights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #27 进度条口径验收：`(已完成张数 + 当前张内阶段权重) / 总张数`。
 *
 * 纯 JVM 逻辑，不依赖 Room / ONNX。
 */
class TaggingProgressTrackerTest {

    private fun assertMonotonicAndBounded(values: List<Float>) {
        assertTrue("至少要有一条进度输出", values.isNotEmpty())
        var previous = 0f
        values.forEachIndexed { index, value ->
            assertTrue("第 $index 条进度 $value 越界", value >= 0f && value <= 1f)
            assertTrue("第 $index 条进度 $value 小于上一条 $previous（回跳）", value >= previous)
            previous = value
        }
    }

    @Test
    fun stageWeightsFollowExecutionOrder() {
        val sequence = TaggingStageWeights.imageSequence
        assertEquals("阶段权重必须单调不减", sequence.sorted(), sequence)
        assertEquals(TaggingStageWeights.DECODE, sequence.first(), 0f)
        assertEquals(1f, sequence.last(), 0f)
        // 历史 bug：Camie 融合写成 0.78 却排在 NudeNet 0.72 之前，每次融合都倒退 6%。
        assertTrue(
            "Camie 融合必须早于 NudeNet 的权重",
            TaggingStageWeights.CAMIE_FUSION < TaggingStageWeights.NUDE_DETECT,
        )
        assertTrue(
            "Camie 融合必须晚于多视野增强",
            TaggingStageWeights.CAMIE_FUSION > TaggingStageWeights.DETAIL_CROPS_END,
        )
    }

    @Test
    fun detailCropWeightsStayInsideTheirBand() {
        for (count in 1..4) {
            val weights = (1..count).map { TaggingStageWeights.detailCrop(it, count) }
            assertEquals("裁切权重必须单调", weights.sorted(), weights)
            weights.forEach { weight ->
                assertTrue(weight >= TaggingStageWeights.DETAIL_CROPS_START)
                assertTrue(weight <= TaggingStageWeights.DETAIL_CROPS_END)
            }
            assertEquals(TaggingStageWeights.DETAIL_CROPS_END, weights.last(), 0f)
        }
        assertEquals(TaggingStageWeights.DETAIL_CROPS_END, TaggingStageWeights.detailCrop(1, 1), 0f)
    }

    @Test
    fun fractionMatchesCompletedPlusCurrentItemOverTotal() {
        val tracker = TaggingProgressTracker(4)
        assertEquals(0f, tracker.fraction, 0f)

        tracker.onItemFinished(TaggingItemOutcome.TAGGED)
        tracker.onItemFinished(TaggingItemOutcome.SKIPPED)
        assertEquals("2 张完成 / 共 4 张", 0.5f, tracker.fraction, 1e-6f)

        tracker.onItemProgress(0.5f)
        assertEquals((2f + 0.5f) / 4f, tracker.fraction, 1e-6f)
        assertEquals(2, tracker.completed)
    }

    @Test
    fun fullRunIsMonotonicBoundedAndEndsExactlyAtOne() {
        val itemCount = 5
        val tracker = TaggingProgressTracker(itemCount)
        val emitted = mutableListOf<Float>()
        repeat(itemCount) { index ->
            TaggingStageWeights.imageSequence.forEach { stage ->
                emitted += tracker.onItemProgress(stage)
            }
            // 成功 / 跳过 / 已缓存 / 失败 轮流出现，都必须推进进度。
            val outcome = TaggingItemOutcome.entries[index % TaggingItemOutcome.entries.size]
            emitted += tracker.onItemFinished(outcome)
        }
        emitted += tracker.finish()

        assertMonotonicAndBounded(emitted)
        assertEquals("结束时必须精确等于 1.0", 1f, emitted.last(), 0f)
        assertEquals(itemCount, tracker.completed)
    }

    @Test
    fun skippedCachedAndFailedItemsAllCountAsCompleted() {
        TaggingItemOutcome.entries.forEach { outcome ->
            val tracker = TaggingProgressTracker(1)
            assertEquals("$outcome 之前不该有进度", 0f, tracker.fraction, 0f)
            val after = tracker.onItemFinished(outcome)
            assertEquals("$outcome 必须计入已完成", 1f, after, 0f)
            assertEquals(1, tracker.completed)
        }
    }

    @Test
    fun twoItemImportReachesFullProgressInsteadOfStallingHalfway() {
        val tracker = TaggingProgressTracker(2)

        TaggingStageWeights.imageSequence.forEach { tracker.onItemProgress(it) }
        val afterFirst = tracker.onItemFinished(TaggingItemOutcome.TAGGED)
        assertEquals("第 1 张完成 = 50%", 0.5f, afterFirst, 1e-6f)

        TaggingStageWeights.imageSequence.forEach { tracker.onItemProgress(it) }
        val afterSecond = tracker.onItemFinished(TaggingItemOutcome.TAGGED)
        assertEquals("第 2 张完成必须到 100%，不能停在旧实现的 49%", 1f, afterSecond, 0f)
    }

    @Test
    fun rewindingStageInsideOneItemIsClampedInsteadOfJumpingBack() {
        val tracker = TaggingProgressTracker(2)
        val forward = tracker.onItemProgress(0.6f)
        val rewound = tracker.onItemProgress(0.5f)
        assertTrue("单张内部权重回退不得让进度条倒退", rewound >= forward)
        assertEquals(forward, rewound, 0f)
    }

    @Test
    fun emptyBatchDoesNotDivideByZeroAndFinishesAtOne() {
        val tracker = TaggingProgressTracker(0)
        assertEquals(0f, tracker.onItemProgress(0.5f), 0f)
        assertEquals(0f, tracker.fraction, 0f)
        assertEquals(1f, tracker.finish(), 0f)
    }
}
