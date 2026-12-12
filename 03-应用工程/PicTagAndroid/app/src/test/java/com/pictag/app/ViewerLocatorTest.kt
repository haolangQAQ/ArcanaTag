package com.pictag.app

import com.pictag.app.data.GalleryListPolicy
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaItem
import com.pictag.app.data.ViewerLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #2 大图浏览器按 mediaId 定位的验收。
 *
 * 场景来自真实链路：图库里视频与图片混排，进入阅读模式后 `activeIds` 会被
 * 过滤成纯图片列表，任何裸下标都会整体错位。
 */
class ViewerLocatorTest {

    @Test
    fun indexOfFindsTheExactMedia() {
        val ids = listOf(10L, 20L, 30L, 40L)
        assertEquals(2, ViewerLocator.indexOf(ids, 30L))
        assertEquals(0, ViewerLocator.indexOf(ids, 10L))
    }

    @Test
    fun indexOfFallsBackToFirstWhenTargetIsGone() {
        val ids = listOf(10L, 20L, 30L)
        assertEquals("被删/被过滤的 id 不能抛异常", 0, ViewerLocator.indexOf(ids, 999L))
        assertEquals(0, ViewerLocator.indexOf(ids, null))
        assertEquals(0, ViewerLocator.indexOf(emptyList(), 10L))
    }

    @Test
    fun readingModeFilterKeepsTheSameImage() {
        // 打开时：[视频, 图A, 图B]，用户点的是图A（下标 1）
        val viewerIds = listOf(1L, 2L, 3L)
        // 阅读模式把视频过滤掉后：activeIds = [图A, 图B]
        val activeIds = listOf(2L, 3L)
        val index = ViewerLocator.reanchorIndex(viewerIds, 1, activeIds)
        assertEquals("过滤后仍然停在图A，而不是下标 1 的图B", 0, index)
        assertEquals(2L, activeIds[index])
    }

    @Test
    fun diffLockFilterKeepsTheSameImage() {
        // 差分锁只保留图片：原列表 [图A, 视频, 图B]，当前在图B（下标 2）
        val viewerIds = listOf(11L, 12L, 13L)
        val activeIds = listOf(11L, 13L)
        val index = ViewerLocator.reanchorIndex(viewerIds, 2, activeIds)
        assertEquals(1, index)
        assertEquals(13L, activeIds[index])
    }

    @Test
    fun removedCurrentItemClampsInsteadOfJumpingToFirst() {
        val previous = listOf(1L, 2L, 3L, 4L)
        val next = listOf(1L, 2L, 3L)
        // 当前这张（id=4）被删掉：夹紧到新列表末尾，不要跳回第一张
        assertEquals(2, ViewerLocator.reanchorIndex(previous, 3, next))
    }

    @Test
    fun emptyOrUnchangedListsAreSafe() {
        assertEquals(0, ViewerLocator.reanchorIndex(listOf(1L, 2L), 1, emptyList()))
        assertEquals(1, ViewerLocator.reanchorIndex(listOf(1L, 2L), 1, listOf(1L, 2L)))
        assertEquals(0, ViewerLocator.reanchorIndex(emptyList(), 0, listOf(9L)))
    }
}

/**
 * #14 列表「原地更新」策略的验收。
 */
class GalleryListPolicyTest {

    private fun item(id: Long, favorite: Boolean = false, name: String = "pic_$id.png"): MediaItem =
        MediaItem(
            id = id,
            name = name,
            type = "image",
            tags = listOf("标签$id"),
            isR18 = false,
            timestamp = id * 1000,
            favorite = favorite,
            entity = MediaEntity(
                id = id,
                displayName = name,
                mimeType = "image/png",
                mediaType = "image",
                encryptedName = "$id.bin",
                encryptedThumbName = null,
                sizeBytes = 1024,
                width = 100,
                height = 100,
                durationMs = null,
                takenAt = id * 1000,
                importedAt = id * 1000,
                favorite = favorite,
                tagStatus = "done",
            ),
        )

    @Test
    fun placementAnimationOnlyForStackExpansion() {
        assertFalse("普通浏览刷新绝不能带位移动画", GalleryListPolicy.shouldAnimatePlacement(false))
        assertTrue("展开/收起堆叠需要动画", GalleryListPolicy.shouldAnimatePlacement(true))
    }

    @Test
    fun optimisticFavoriteOnlyFlipsTheFlag() {
        val original = item(7L, favorite = false)
        val updated = GalleryListPolicy.withOptimisticFavorite(original, true)
        assertTrue(updated.favorite)
        assertEquals("id 不能变", original.id, updated.id)
        assertEquals("顺序相关的时间戳不能变", original.timestamp, updated.timestamp)
        assertEquals("名称不能变", original.name, updated.name)
        assertEquals("标签不能变", original.tags, updated.tags)
    }

    @Test
    fun noOverrideOrSameValueKeepsTheSameInstance() {
        val original = item(8L, favorite = true)
        assertSame("没有覆盖值时应复用原对象，避免无谓重组", original, GalleryListPolicy.withOptimisticFavorite(original, null))
        assertSame("值相同也应复用原对象", original, GalleryListPolicy.withOptimisticFavorite(original, true))
    }

    @Test
    fun unfavoriteOverrideIsAppliedInPlace() {
        val original = item(9L, favorite = true)
        val updated = GalleryListPolicy.withOptimisticFavorite(original, false)
        assertFalse(updated.favorite)
        assertEquals(9L, updated.id)
    }
}
