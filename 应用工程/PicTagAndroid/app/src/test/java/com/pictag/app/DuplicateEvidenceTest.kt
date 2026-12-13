package com.pictag.app

import com.pictag.app.data.AiFeatureCodec
import com.pictag.app.data.DuplicateEvidence
import com.pictag.app.data.DuplicateScanGroup
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.PerceptualHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 查重语义分离（矩阵 T13 / T21）。
 *
 * 核心约束：**只有字节相同或规范化像素相同的组才允许提供删除入口**；
 * pHash / blockHash / 语义近似永远只是参考，不能成为清理依据。
 */
class DuplicateEvidenceTest {

    private fun media(id: Long) = MediaEntity(
        id = id,
        displayName = "m$id.webp",
        mimeType = "image/webp",
        mediaType = "image",
        encryptedName = "enc$id",
        encryptedThumbName = null,
        sizeBytes = 1,
        width = 8,
        height = 8,
        durationMs = null,
        takenAt = 0,
        importedAt = 0,
        contentHash = "hash$id",
    )

    @Test
    fun visualNearGroupsNeverOfferDeletion() {
        val group = DuplicateScanGroup(
            isExact = false,
            similarityPercent = 97,
            items = listOf(media(1), media(2)),
            evidence = DuplicateEvidence.VISUAL_NEAR,
        )
        assertFalse("近似组不得提供删除入口", group.deletable)
        assertTrue(group.evidenceLabel.contains("仅参考"))
    }

    @Test
    fun onlyByteOrPixelIdenticalGroupsAreDeletable() {
        val byteGroup = DuplicateScanGroup(
            isExact = true,
            similarityPercent = 100,
            items = listOf(media(1), media(2)),
            evidence = DuplicateEvidence.BYTE_IDENTICAL,
        )
        val pixelGroup = DuplicateScanGroup(
            isExact = true,
            similarityPercent = 100,
            items = listOf(media(3), media(4)),
            evidence = DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL,
        )
        assertTrue(byteGroup.deletable)
        assertTrue(pixelGroup.deletable)
        assertTrue(byteGroup.evidenceLabel.contains("SHA-256"))
        assertTrue(pixelGroup.evidenceLabel.contains("像素"))
    }

    @Test
    fun defaultEvidenceFollowsExactness() {
        assertEquals(
            DuplicateEvidence.BYTE_IDENTICAL,
            DuplicateScanGroup(true, 100, listOf(media(1), media(2))).evidence,
        )
        assertEquals(
            DuplicateEvidence.VISUAL_NEAR,
            DuplicateScanGroup(false, 90, listOf(media(1), media(2))).evidence,
        )
    }

    @Test
    fun perceptualSimilarityUsesSixtyThreeValidBits() {
        assertEquals(63, PerceptualHash.VALID_BITS)
        assertEquals("完全相同时必须显示 100%", 100, PerceptualHash.similarityPercent(0))
        assertEquals("差 1 位 = 62/63 ≈ 98%", 98, PerceptualHash.similarityPercent(1))
        assertEquals(0, PerceptualHash.similarityPercent(PerceptualHash.VALID_BITS))
        assertTrue(PerceptualHash.isValidDistance(0))
        assertTrue(PerceptualHash.isValidDistance(PerceptualHash.VALID_BITS))
        assertFalse("超出 63 位即异常", PerceptualHash.isValidDistance(64))
        assertEquals("非法距离不显示百分比", 0, PerceptualHash.similarityPercent(-1))
        assertEquals(0, PerceptualHash.similarityPercent(64))
    }

    @Test
    fun degeneratePerceptualHashesAreFiltered() {
        assertTrue(PerceptualHash.isDegenerateHash(0L))
        assertTrue(PerceptualHash.isDegenerateHash(0x0000_0000_0000_000FL))
        assertTrue(PerceptualHash.isDegenerateHash(0x7FFF_FFFF_FFFF_FFFFL))
        assertFalse(PerceptualHash.isDegenerateHash(0x5555_5555_5555_5555L))
    }

    @Test
    fun imageAndTextTowersAreDifferentSpaces() {
        assertEquals(768, AiFeatureCodec.IMAGE_SEMANTIC_DIM)
        assertEquals(1024, AiFeatureCodec.IMAGE_VISUAL_DIM)
        assertEquals(512, AiFeatureCodec.TEXT_SEMANTIC_DIM)

        val imageVec = ByteArray(AiFeatureCodec.IMAGE_SEMANTIC_DIM * 2)
        val text512 = FloatArray(AiFeatureCodec.TEXT_SEMANTIC_DIM)
        val text768 = FloatArray(AiFeatureCodec.IMAGE_SEMANTIC_DIM)
        assertFalse(
            "512 维文本塔与 768 维图像语义不在同一空间，必须显式降级",
            AiFeatureCodec.semanticSpaceCompatible(imageVec, text512),
        )
        assertFalse("空向量不得视为兼容", AiFeatureCodec.semanticSpaceCompatible(null, text512))
        assertFalse(AiFeatureCodec.semanticSpaceCompatible(imageVec, null))
        // 维度相同只是必要条件：768 维文本向量在维度上"可能兼容"，
        // 但现役文本塔是 512 维，因此真实链路必然走标签兜底（见上一个断言）。
        assertTrue(
            "维度相同时函数只表达必要条件，不能当成空间兼容的充分证明",
            AiFeatureCodec.semanticSpaceCompatible(imageVec, text768),
        )
    }
}
