package com.pictag.app

import android.app.Notification
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.ImportMediaCategory
import com.pictag.app.data.ImportStorageMode
import com.pictag.app.data.MediaFormatClassifier
import com.pictag.app.data.PendingImport
import com.pictag.app.data.PerformanceTier
import com.pictag.app.data.resolveMemoryTierGb
import com.pictag.app.data.SettingsRepository
import com.pictag.app.data.TaggingMode
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingProfile
import com.pictag.app.data.TaggingSensitivity
import com.pictag.app.data.estimateImportOccupiedBytes
import com.pictag.app.data.toTaggingOptions
import com.pictag.app.ui.formatBytes
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsTaggingTest {
    @Test
    fun adjustTagThresholdStartsFromDefaultAccumulatesAndClamps() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        repo.clearTagThresholds()

        // First nudge starts from the taxonomy default, not from zero.
        val raised = repo.adjustTagThreshold("white_pantyhose", defaultThreshold = 0.35f, delta = 0.08f)
        assertEquals(0.43f, raised, 0.0001f)
        assertEquals(0.43f, repo.settings.first().tagThresholds.getValue("white_pantyhose"), 0.0001f)

        // Later nudges build on the stored override and ignore the default.
        val lowered = repo.adjustTagThreshold("white_pantyhose", defaultThreshold = 0.35f, delta = -0.06f)
        assertEquals(0.37f, lowered, 0.0001f)

        // Clamped to 0.12..0.92 at both ends.
        repeat(12) { repo.adjustTagThreshold("white_pantyhose", 0.35f, 0.08f) }
        assertEquals(0.92f, repo.settings.first().tagThresholds.getValue("white_pantyhose"), 0.0001f)
        repeat(20) { repo.adjustTagThreshold("white_pantyhose", 0.35f, -0.06f) }
        assertEquals(0.12f, repo.settings.first().tagThresholds.getValue("white_pantyhose"), 0.0001f)

        // Other tags are untouched and can be reset independently.
        repo.adjustTagThreshold("furry", 0.25f, -0.06f)
        val stored = repo.settings.first().tagThresholds
        assertEquals(setOf("white_pantyhose", "furry"), stored.keys)
        assertEquals(0.19f, stored.getValue("furry"), 0.0001f)
        repo.setTagThreshold("furry", null)
        assertEquals(setOf("white_pantyhose"), repo.settings.first().tagThresholds.keys)

        repo.clearTagThresholds()
        assertTrue(repo.settings.first().tagThresholds.isEmpty())
    }

    @Test
    fun taggingDefaultsRoundTripIncludingV102Fields() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        repo.clearTagThresholds()
        repo.setTagThreshold("glasses", 0.5f)
        repo.setTaggingDefaults(
            TaggingOptions(
                mode = TaggingMode.CASCADE,
                videoKeyframes = false,
                profile = TaggingProfile.FURRY,
                sensitivity = TaggingSensitivity.STRICT,
                includeCharacterTags = true,
            ),
        )

        val options = repo.settings.first().toTaggingOptions()
        assertEquals(TaggingMode.CASCADE, options.mode)
        assertFalse(options.videoKeyframes)
        assertEquals(TaggingProfile.FURRY, options.profile)
        assertEquals(TaggingSensitivity.STRICT, options.sensitivity)
        assertTrue(options.includeCharacterTags)
        // Stored per-tag thresholds travel with the options handed to the tagger.
        assertEquals(mapOf("glasses" to 0.5f), options.thresholdOverrides)

        // Back to the shipped defaults so other tests see a clean store.
        repo.setTaggingDefaults(TaggingOptions())
        repo.clearTagThresholds()
        val defaults = repo.settings.first().toTaggingOptions()
        assertEquals(TaggingProfile.AUTO, defaults.profile)
        assertEquals(TaggingSensitivity.BALANCED, defaults.sensitivity)
        assertFalse(defaults.includeCharacterTags)
    }

    @Test
    fun taggingNotificationOmitsXiaomiFocusExtrasAndKeepsMonotonicProgress() {
        val context: Context = ApplicationProvider.getApplicationContext()
        TaggingService.resetSessionState(123456789L)

        val prep = TaggingService.buildNotification(
            context = context,
            processed = 0,
            total = 0,
            fraction = 0f,
            preparing = true,
            stage = "正在准备…",
            phase = "prepare",
        )
        assertNull(prep.extras.getString("miui.focus.param"))
        assertEquals(123456789L, prep.`when`)
        assertTrue(prep.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))

        val stage1 = TaggingService.buildNotification(
            context = context,
            processed = 5,
            total = 10,
            fraction = 0.36f,
            preparing = false,
            stage = "正在识别…",
            phase = "tagging",
        )
        assertNull(stage1.extras.getString("miui.focus.param"))
        assertEquals(123456789L, stage1.`when`)
        assertFalse(stage1.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals(36, stage1.extras.getInt(Notification.EXTRA_PROGRESS))

        val stage2Transition = TaggingService.buildNotification(
            context = context,
            processed = 0,
            total = 6,
            fraction = 0.20f,
            preparing = true,
            stage = "构建中文搜图特征",
            phase = "stage2",
        )
        assertNull(stage2Transition.extras.getString("miui.focus.param"))
        assertEquals(123456789L, stage2Transition.`when`)
        assertFalse(stage2Transition.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertTrue(stage2Transition.extras.getInt(Notification.EXTRA_PROGRESS) >= 36)
    }

    @Test
    fun automaticLimitSurvivesSettingsReloadAndCanReturnToUnlimited() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        for (limit in listOf(1, 18, 34, 0)) {
            repo.setTaggingDefaults(TaggingOptions(automaticTagLimit = limit))
            val restored = SettingsRepository(context).settings.first().toTaggingOptions()
            assertEquals(limit, restored.automaticTagLimit)
        }
    }

    @Test
    fun legacyCountDoesNotOverrideTheExplicitLimit() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        repo.setTaggingDefaults(
            TaggingOptions(
                sensitivity = TaggingSensitivity.STRICT,
                maxTags = 9,
            ),
        )
        val roundTripped = repo.settings.first().toTaggingOptions()
        assertEquals(TaggingSensitivity.STRICT, roundTripped.sensitivity)
        assertEquals(TaggingSensitivity.STRICT.maxTags, roundTripped.maxTags)
        assertEquals(1, TaggingOptions(maxTags = 0).clampedMaxTags)
        assertEquals(34, TaggingOptions(maxTags = 99).clampedMaxTags)

        assertEquals("0 KB", formatBytes(0L))
        assertEquals("50 KB", formatBytes(512L * 100L))
        assertEquals("2.5 MB", formatBytes(1024L * 1024L * 2L + 512L * 1024L))
        assertEquals("2.0 GB", formatBytes(2L * 1024L * 1024L * 1024L))

        repo.setTaggingDefaults(TaggingOptions())
        assertEquals(TaggingSensitivity.BALANCED.maxTags, repo.settings.first().toTaggingOptions().maxTags)
    }

    @Test
    fun mediaFormatClassifierCountsImagesGifsVideosAndOtherAndEstimatesSpace() {
        assertEquals(ImportMediaCategory.IMAGE_STATIC, MediaFormatClassifier.classify("image/jpeg", "photo.jpg"))
        assertEquals(ImportMediaCategory.IMAGE_GIF, MediaFormatClassifier.classify("image/gif", "anim.gif"))
        assertEquals(ImportMediaCategory.IMAGE_GIF, MediaFormatClassifier.classify("application/octet-stream", "anim.GIF"))
        assertEquals(ImportMediaCategory.VIDEO, MediaFormatClassifier.classify("video/mp4", "clip.mp4"))
        assertEquals(ImportMediaCategory.VIDEO, MediaFormatClassifier.classify(null, "movie.mkv"))
        assertEquals(ImportMediaCategory.OTHER, MediaFormatClassifier.classify("text/plain", "notes.txt"))
        assertEquals(ImportMediaCategory.OTHER, MediaFormatClassifier.classify("image/svg+xml", "vector.svg"))

        val pending = PendingImport(
            uris = listOf(Uri.parse("file:///a.png"), Uri.parse("file:///b.gif"), Uri.parse("file:///c.mp4"), Uri.parse("file:///d.txt")),
            itemCount = 4,
            estimatedBytes = 10_000_000L + 4_000_000L + 20_000_000L + 1_000_000L,
            freeBytes = 500_000_000L,
            sizeUnknown = false,
            imageCount = 2,
            gifCount = 1,
            videoCount = 1,
            otherCount = 1,
            compressibleImageBytes = 10_000_000L,
            gifBytes = 4_000_000L,
            videoBytes = 20_000_000L,
            otherBytes = 1_000_000L,
        )
        assertEquals(3, pending.importableCount)
        val rawEstimate = estimateImportOccupiedBytes(pending, ImportStorageMode.COPY_ENCRYPTED, compressImages = false)
        val webpEstimate = estimateImportOccupiedBytes(pending, ImportStorageMode.COPY_ENCRYPTED, compressImages = true)
        val linkEstimate = estimateImportOccupiedBytes(pending, ImportStorageMode.LINK_EXTERNAL, compressImages = false)

        // Expect rawEstimate excludes 1 MB of OTHER and adds 3 * 56 KB thumb/index
        assertEquals(34_000_000L + 3L * 56L * 1024L, rawEstimate)
        // Expect webpEstimate compresses the 10 MB static image to 42% while keeping GIF + Video intact
        assertEquals(4_200_000L + 24_000_000L + 3L * 56L * 1024L, webpEstimate)
        // Expect LINK_EXTERNAL stores only 3 * 56 KB
        assertEquals(3L * 56L * 1024L, linkEstimate)
    }

    @Test
    fun albumLayoutAndGyro3dSettingsPersistAndClamp() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        // 全局默认回到"等比方格"（=饱满版式）；画廊瀑布流改为每个文件夹独立选择。
        assertEquals("grid", repo.settings.first().albumLayout)
        // 3D（含陀螺仪视差）默认关闭：打开任意图片必须是完全静止的原图。
        assertFalse(repo.settings.first().gyro3dEnabled)

        repo.setAlbumLayout("grid")
        assertEquals("grid", repo.settings.first().albumLayout)
        repo.setAlbumLayout("invalid_mode")
        assertEquals("grid", repo.settings.first().albumLayout)

        // setter 仅为兼容旧调用方保留（已 @Deprecated），持久化语义不变
        @Suppress("DEPRECATION")
        repo.setGyro3dEnabled(true)
        assertTrue(repo.settings.first().gyro3dEnabled)

        repo.setAlbumLayout("grid")
        @Suppress("DEPRECATION")
        repo.setGyro3dEnabled(false)
        assertFalse(repo.settings.first().gyro3dEnabled)
    }

    @Test
    fun performanceTierPersistsAndResolvesMemoryTier() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        // 默认「自动」：不锁定具体档位，运行时按设备内存探测。
        assertEquals(PerformanceTier.AUTO.key, repo.settings.first().performanceTier)
        val auto = PerformanceTier.fromKey(repo.settings.first().performanceTier)
        assertEquals(PerformanceTier.AUTO, auto)

        repo.setPerformanceTier("high")
        assertEquals(PerformanceTier.HIGH, PerformanceTier.fromKey(repo.settings.first().performanceTier))
        repo.setPerformanceTier("low")
        assertEquals(PerformanceTier.LOW, PerformanceTier.fromKey(repo.settings.first().performanceTier))
        // 非法值一律回落到「自动」，绝不把用户卡在一个不存在的档位里
        repo.setPerformanceTier("ultra")
        assertEquals(PerformanceTier.AUTO, PerformanceTier.fromKey(repo.settings.first().performanceTier))

        // 手动档必须覆盖设备探测值；自动档必须等于探测值
        val settingsHigh = repo.settings.first().copy(performanceTier = PerformanceTier.HIGH.key)
        assertEquals(16, settingsHigh.resolveMemoryTierGb(context, deviceTierGb = 8))
        val settingsAuto = repo.settings.first().copy(performanceTier = PerformanceTier.AUTO.key)
        assertEquals(12, settingsAuto.resolveMemoryTierGb(context, deviceTierGb = 12))

        assertEquals(PerformanceTier.ordered, listOf(PerformanceTier.AUTO, PerformanceTier.LOW, PerformanceTier.MID, PerformanceTier.HIGH))
        assertEquals(8, PerformanceTier.LOW.tierGb)
        assertEquals(12, PerformanceTier.MID.tierGb)
        assertEquals(16, PerformanceTier.HIGH.tierGb)

        repo.setPerformanceTier(PerformanceTier.AUTO.key)
    }
}
