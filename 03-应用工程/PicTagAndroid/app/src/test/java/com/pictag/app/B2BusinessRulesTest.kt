package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.SeriesClusterDetector
import com.pictag.app.data.SettingsRepository
import com.pictag.app.ui.stackBadgeLabelOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class B2BusinessRulesTest {

    private fun media(
        id: Long,
        w: Int,
        h: Int,
        name: String = "p$id.jpg",
        takenAt: Long = id * 1000L,
    ) = MediaEntity(
        id = id,
        displayName = name,
        mimeType = "image/jpeg",
        mediaType = "image",
        encryptedName = "$id.enc",
        encryptedThumbName = "$id.thumb",
        sizeBytes = 1024L,
        durationMs = null,
        takenAt = takenAt,
        importedAt = takenAt,
        width = w,
        height = h,
    )

    // ── 条漫硬规则 ────────────────────────────────────────────────────────

    @Test
    fun singleTallImageIsWebtoonEvenWithoutGroup() {
        // 单张 800×2400（2.2 以上）必须直接进条漫，不再要求凑够 2 张
        val tall = media(1, 800, 2400)
        assertTrue(SeriesClusterDetector.isWebtoonAspect(tall))

        val detected = SeriesClusterDetector.detect(
            allMedia = listOf(tall),
            albums = emptyList(),
            ignoredSignatures = emptySet(),
            aiFeatures = emptyMap(),
        )
        assertTrue("单张长条漫必须产出候选", detected.isNotEmpty())
        assertEquals(
            com.pictag.app.data.SeriesClusterKind.VERTICAL_MANGA,
            detected.first().kind,
        )
    }

    @Test
    fun normalPortraitPhotoIsNotWebtoon() {
        // 9:16 竖图（1.78）不能被误判成条漫
        assertFalse(SeriesClusterDetector.isWebtoonAspect(media(1, 1080, 1920)))
        // 3:4 也一样
        assertFalse(SeriesClusterDetector.isWebtoonAspect(media(2, 1200, 1600)))
        // 尺寸缺失时不能乱判
        assertFalse(SeriesClusterDetector.isWebtoonAspect(media(3, 0, 0)))
    }

    @Test
    fun webtoonTakesPriorityOverVisualAlt() {
        // 两张长宽比 >= 2.2 的分镜：即使它们"构图相似"，也必须判条漫而不是差分
        val a = media(1, 800, 2400, "strip_01.jpg", 1000L)
        val b = media(2, 800, 2400, "strip_02.jpg", 2000L)
        val detected = SeriesClusterDetector.detect(
            allMedia = listOf(a, b),
            albums = emptyList(),
            ignoredSignatures = emptySet(),
            aiFeatures = emptyMap(),
        )
        assertTrue(detected.isNotEmpty())
        assertEquals(
            com.pictag.app.data.SeriesClusterKind.VERTICAL_MANGA,
            detected.first().kind,
        )
    }

    // ── 主页堆叠角标 ──────────────────────────────────────────────────────

    @Test
    fun stackBadgeLabelsAreConsistentWithMenuText() {
        assertEquals("漫画 · 12P", stackBadgeLabelOf("manga", 12))
        assertEquals("条漫 · 8P", stackBadgeLabelOf("vertical_manga", 8))
        assertEquals("差分 · 5P", stackBadgeLabelOf("diff", 5))
        // 普通文件夹也要有明确角标，不能再写"合集"
        assertEquals("文件夹 · 20P", stackBadgeLabelOf(null, 20))
    }

    // ── 每夹独立排版 ──────────────────────────────────────────────────────

    @Test
    fun globalDefaultLayoutIsGridAgain() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        assertEquals("grid", repo.settings.first().albumLayout)
        repo.setAlbumLayout("staggered")
        assertEquals("staggered", repo.settings.first().albumLayout)
        repo.setAlbumLayout("grid")
    }
}
