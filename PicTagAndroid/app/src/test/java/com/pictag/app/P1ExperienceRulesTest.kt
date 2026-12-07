package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AiFeatureCodec
import com.pictag.app.data.AppSettings
import com.pictag.app.data.MediaAiFeatureEntity
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaQueryBuilder
import com.pictag.app.data.SeriesClusterDetector
import com.pictag.app.data.SeriesClusterKind
import com.pictag.app.data.SettingsRepository
import com.pictag.app.data.tagsToJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** P1：相册排序持久化、堆叠/爱心默认值、查重分离与漫画纠偏。 */
@RunWith(RobolectricTestRunner::class)
class P1ExperienceRulesTest {
    @Test
    fun settingsDefaultsAndTogglePersistence() = runBlocking {
        val defaults = AppSettings()
        assertTrue("首页自动堆叠默认开启", defaults.autoStackAlbumsInGallery)
        assertFalse("网格快捷喜欢默认关闭", defaults.gridQuickFavorite)
        assertEquals(2, defaults.albumsGridColumns)
        assertTrue(defaults.albumOrderIds.isEmpty())
        assertTrue(defaults.albumStackDisabledIds.isEmpty())

        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        repo.setAutoStackAlbumsInGallery(false)
        assertFalse(repo.settings.first().autoStackAlbumsInGallery)
        repo.setAutoStackAlbumsInGallery(true)
        assertTrue(repo.settings.first().autoStackAlbumsInGallery)

        repo.setGridQuickFavorite(true)
        assertTrue(repo.settings.first().gridQuickFavorite)
        repo.setGridQuickFavorite(false)
        assertFalse(repo.settings.first().gridQuickFavorite)

        repo.setAlbumsGridColumns(3)
        assertEquals(3, repo.settings.first().albumsGridColumns)
        repo.setAlbumsGridColumns(2)

        repo.setAlbumOrderIds(listOf(5L, 2L, 9L))
        assertEquals(listOf(5L, 2L, 9L), repo.settings.first().albumOrderIds)
        repo.prependAlbumOrderId(7L)
        assertEquals(listOf(7L, 5L, 2L, 9L), repo.settings.first().albumOrderIds)
        repo.prependAlbumOrderId(5L)
        assertEquals(listOf(5L, 7L, 2L, 9L), repo.settings.first().albumOrderIds)

        repo.setAlbumStackDisabled(5L, true)
        assertTrue(5L in repo.settings.first().albumStackDisabledIds)
        repo.setAlbumStackDisabled(5L, false)
        assertTrue(5L !in repo.settings.first().albumStackDisabledIds)

        repo.setAlbumOrderIds(emptyList())
    }

    @Test
    fun autoStackAlbumIdsAreUsedByExclusionSqlAndRoundTrip() {
        val filter = MediaFilterState(
            collapseClusterStacks = true,
            autoStackAlbumIds = setOf(11L, 22L),
        )
        val sql = MediaQueryBuilder.buildPagedQuery(filter).sql
        assertTrue(sql.contains("a.collapseInGallery = 1"))
        assertTrue(sql.contains("a.id IN (?,?)"))
        assertTrue("count/ids 预览查询必须与分页查询同源", MediaQueryBuilder.buildCountQuery(filter).sql.contains("a.id IN (?,?)"))
        assertEquals(filter, MediaFilterState.fromJson(filter.toJson()))
    }

    @Test
    fun exactDuplicateAndDiffVariantRulesAreSeparated() {
        val rules = SeriesClusterDetector.P1Similarity
        assertTrue(rules.isExactDuplicate(1f, 1.01f, 1))
        assertFalse(rules.isExactDuplicate(1f, 1.05f, 1))
        assertFalse(rules.isExactDuplicate(1f, 1f, 3))
        assertFalse(rules.isExactDuplicate(1f, 1f, 0, dinoCosine = 0.98f))

        assertTrue(rules.isDiffVariant(1f, 1.02f, 8, dinoCosine = 0.92f))
        assertFalse(rules.isDiffVariant(1f, 1.02f, 1, dinoCosine = 0.92f))
        assertFalse(rules.isDiffVariant(1f, 1.10f, 8, dinoCosine = 0.92f))
        assertTrue(rules.isDiffVariant(1f, 1.01f, 5, hasLocalDifference = true))

        assertTrue("高重叠必须是差分", rules.isHighOverlap(10, 0.91f))
        assertFalse(rules.isHighOverlap(20, 0.91f))
        assertFalse(rules.isHighOverlap(10, 0.80f))

        assertTrue("单图长条漫硬规则", rules.isComicLike(true, 5, 0.99f))
        assertFalse("高重叠不能判漫画", rules.isComicLike(false, 10, 0.91f))
        assertTrue("分镜变化才判漫画", rules.isComicLike(false, 22, 0.80f))
    }

    @Test
    fun highOverlapGroupIsForcedToDiffNotVerticalManga() {
        fun image(id: Long, name: String, pHash: String) = MediaEntity(
            id = id,
            displayName = name,
            mimeType = "image/jpeg",
            mediaType = "image",
            encryptedName = "$id.bin",
            encryptedThumbName = null,
            sizeBytes = 4096L,
            width = 1000,
            height = 1800,
            durationMs = null,
            takenAt = 1_700_000_000_000L + id,
            importedAt = 1_700_000_000_000L + id,
            tagsJson = tagsToJson(listOf("少女", "制服")),
            tagStatus = "done",
            contentHash = null,
            perceptualHash = pHash,
        )
        val vec = AiFeatureCodec.encodeFloat16Vector(FloatArray(384) { if (it % 2 == 0) 0.9f else 0.1f })
        val a = image(101, "variant_a.jpg", "0f0f0f0f0f0f0f0f")
        val b = image(102, "variant_b.jpg", "0f0f0f0f0f0f0f0d")
        val features = mapOf(
            101L to MediaAiFeatureEntity(mediaId = 101L, dinov2Vec = vec, stageMask = 1),
            102L to MediaAiFeatureEntity(mediaId = 102L, dinov2Vec = vec, stageMask = 1),
        )
        val clusters = SeriesClusterDetector.detect(
            allMedia = listOf(a, b),
            albums = emptyList(),
            aiFeatures = features,
        )
        val group = clusters.firstOrNull { setOf(101L, 102L).all { id -> id in it.items.map { m -> m.id } } }
        assertNotNull("高重叠组必须被识别", group)
        assertEquals(SeriesClusterKind.VISUAL_ALT, group!!.kind)
        assertFalse("绝不能把高重叠差分判成条漫", clusters.any {
            it.kind == SeriesClusterKind.VERTICAL_MANGA && setOf(101L, 102L).all { id -> id in it.items.map { m -> m.id } }
        })
    }
}
