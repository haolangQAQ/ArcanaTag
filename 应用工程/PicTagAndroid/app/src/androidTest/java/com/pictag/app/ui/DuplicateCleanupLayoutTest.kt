package com.pictag.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import com.pictag.app.DuplicateCleanupUiState
import com.pictag.app.PixelHashBackfillState
import com.pictag.app.data.DuplicateScanGroup
import com.pictag.app.data.MediaEntity
import com.pictag.app.ui.theme.PicTagTheme
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DuplicateCleanupLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<DuplicateTestHostActivity>()

    @Test fun unlimitedAtRightEdgeFollowsARealDrag() {
        val current = androidx.compose.runtime.mutableIntStateOf(0)
        compose.setContent {
            PicTagTheme { AnimatedTagCountSlider(current.intValue, { current.intValue = it }) }
        }
        val slider = compose.onNodeWithTag("automatic-tag-limit")
        compose.onNodeWithText("不设上限").assertIsDisplayed()
        slider.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(18, current.intValue) }
        slider.performTouchInput { swipeRight(startX = center.x, endX = right - 1f) }
        compose.runOnIdle { assertEquals(0, current.intValue) }
        compose.onNodeWithText("不设上限").assertIsDisplayed()
    }

    @Test fun threeGroupsShowTheirFirstCard() = checkLayout(3)
    @Test fun fourGroupsDoNotLoseTheListViewport() = checkLayout(4)
    @Test fun fourHundredSixteenGroupsCanReachTheLastCard() = checkLayout(416)

    @Test fun largeFontAndThumbnailsKeepTheFooterVisible() = checkLayout(416, true)

    private fun checkLayout(count: Int, withImages: Boolean = false) {
        val bytes = if (withImages) {
            val image = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            image.eraseColor(android.graphics.Color.BLUE)
            ByteArrayOutputStream().use { out ->
                image.compress(Bitmap.CompressFormat.PNG, 100, out)
                image.recycle()
                out.toByteArray()
            }
        } else null
        val groups = List(count) { index ->
            val members = List(2) { member ->
                val id = 2L * index + member + 1
                MediaEntity(
                    id = id, displayName = "样本$id.png", mimeType = "image/png",
                    mediaType = "image", encryptedName = "test$id", encryptedThumbName = null,
                    sizeBytes = 345L, width = 1280, height = 2772, durationMs = null,
                    takenAt = 0L, importedAt = 0L,
                )
            }
            DuplicateScanGroup(true, 100, members)
        }
        var previewId = 0L
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (withImages) 1.6f else 1f)) {
                PicTagTheme {
                    Box(Modifier.fillMaxSize().testTag("window")) {
                        AnimatedVisibility(visible = true) {
                            DuplicateCleanupScreen(
                                exactResult = groups,
                                exactFailed = false,
                                pixelHashState = PixelHashBackfillState(),
                                cleanupState = DuplicateCleanupUiState(),
                                onDismiss = {}, onRetry = {}, onStop = {}, onClearMessage = {}, onBackfill = {},
                                onConfirm = { error("预览测试不应触发清理") },
                                onPreview = { previewId = it.id },
                                thumbnail = { item, modifier ->
                                    if (bytes != null) {
                                        val thumbnail = remember(item.id) {
                                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
                                        }
                                        Image(thumbnail, "预览", modifier.testTag("thumbnail-${item.id}"))
                                    } else {
                                        Box(modifier.testTag("thumbnail-${item.id}"))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("dup-group-1").assertIsDisplayed()
        val list = compose.onNodeWithTag("dup-list").assertIsDisplayed()
        val window = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        val footer = compose.onNodeWithTag("dup-actions").fetchSemanticsNode().boundsInRoot
        val content = compose.onNodeWithTag("dup-content").fetchSemanticsNode().boundsInRoot
        assertTrue(content.height > window.height * 0.30f && content.bottom <= footer.top)
        assertEquals(window.bottom, footer.bottom, 1f)
        assertTrue(footer.height < window.height * 0.30f)
        compose.onNodeWithText("关闭").assertIsDisplayed()
        compose.onNodeWithText("样本1.png").assertIsDisplayed()
        compose.onNodeWithTag("thumbnail-1").performClick()
        compose.runOnIdle { assertEquals(1L, previewId) }
        list.performScrollToIndex(count - 1)
        compose.onNodeWithTag("dup-group-${2 * count - 1}").assertIsDisplayed()
        compose.onNodeWithText("样本${2 * count - 1}.png").assertIsDisplayed()
    }
}
