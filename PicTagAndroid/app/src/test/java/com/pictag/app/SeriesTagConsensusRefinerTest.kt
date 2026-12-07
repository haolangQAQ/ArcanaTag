package com.pictag.app

import com.pictag.app.data.ClusterTagInput
import com.pictag.app.data.SeriesTagConsensusRefiner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesTagConsensusRefinerTest {
    @Test
    fun promotesSharedCoreIdentityTagsWhilePreservingManualAndSuppressingTransientTags() {
        val members = listOf(
            ClusterTagInput(
                mediaId = 1L,
                autoTags = listOf("兽人男性", "狼人", "微笑", "路卡利欧（宝可梦）", "一名女性"),
                manualTags = setOf("原创角色"),
                suppressedTags = emptySet(),
            ),
            ClusterTagInput(
                mediaId = 2L,
                autoTags = listOf("兽人男性", "狼人", "脸红", "项圈"),
                manualTags = emptySet(),
                suppressedTags = emptySet(),
            ),
            ClusterTagInput(
                mediaId = 3L,
                autoTags = listOf("兽人男性", "狼人", "项圈", "闭眼"),
                manualTags = emptySet(),
                suppressedTags = setOf("项圈"),
            ),
            ClusterTagInput(
                mediaId = 4L,
                autoTags = listOf("兽人男性", "项圈", "含对话/文字"),
                manualTags = emptySet(),
                suppressedTags = emptySet(),
            ),
        )

        val updates = SeriesTagConsensusRefiner.refine(members, clusterKind = "comic")
        val byId = updates.associateBy { it.mediaId }

        val u1 = byId[1L]
        assertTrue("Isolated Pokemon hallucination should be pruned", "路卡利欧（宝可梦）" in u1!!.removedTags)
        assertTrue("Isolated female hallucination should be pruned", "一名女性" in u1.removedTags)
        assertTrue("Shared core tag 项圈 promoted to member 1", "项圈" in u1.addedTags)
        assertFalse("Transient tag 微笑 must not be promoted", "微笑" in (byId[2L]?.addedTags ?: emptyList()))

        val u3 = byId[3L]
        assertTrue("Suppressed tag must not be re-added", u3 == null || "项圈" !in u3.addedTags)

        val u4 = byId[4L]!!
        assertTrue("Shared core tag 狼人 promoted to member 4", "狼人" in u4.addedTags)
    }

    @Test
    fun neverRemovesUserManualOutlierTags() {
        val members = listOf(
            ClusterTagInput(1L, autoTags = listOf("兽人男性"), manualTags = setOf("一名女性"), suppressedTags = emptySet()),
            ClusterTagInput(2L, autoTags = listOf("兽人男性"), manualTags = emptySet(), suppressedTags = emptySet()),
            ClusterTagInput(3L, autoTags = listOf("兽人男性"), manualTags = emptySet(), suppressedTags = emptySet()),
            ClusterTagInput(4L, autoTags = listOf("兽人男性"), manualTags = emptySet(), suppressedTags = emptySet()),
        )
        val updates = SeriesTagConsensusRefiner.refine(members, clusterKind = "diff")
        assertEquals(emptyList<Any>(), updates)
    }
}
