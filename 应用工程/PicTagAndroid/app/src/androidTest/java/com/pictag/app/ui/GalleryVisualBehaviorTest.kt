package com.pictag.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pictag.app.ui.theme.PicTagTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class GalleryVisualBehaviorTest {
    @get:Rule val compose = createAndroidComposeRule<DuplicateTestHostActivity>()

    @Test fun legacyImportButtonUsesLowerRightOffsetsAndAcceptsATouch() {
        val visible = mutableStateOf(true)
        var importInvocations = 0
        compose.setContent {
            PicTagTheme {
                Box(Modifier.fillMaxSize().testTag("gallery-test-bounds")) {
                    GalleryImportButton(
                        visible = visible.value,
                        expanded = true,
                        activeOrbit = false,
                        fabBottomProvider = { 80.dp },
                        onImport = { importInvocations++ },
                    )
                }
            }
        }

        val host = compose.onNodeWithTag("gallery-test-bounds").fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithTag("gallery_import_fab").assertIsDisplayed()
        val bounds = button.fetchSemanticsNode().boundsInRoot
        val density = compose.activity.resources.displayMetrics.density
        assertEquals(18 * density, host.right - bounds.right, 2f)
        assertEquals(80 * density, host.bottom - bounds.bottom, 2f)
        button.performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(1, importInvocations)
            visible.value = false
        }
        compose.onAllNodesWithTag("gallery_import_fab").assertCountEquals(0)
    }

    @Test fun emptyGalleryBubblesMoveWhileVisibleAndFreezeWhenInactive() {
        val active = mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PicTagTheme {
                GalleryEmptyState(
                    isFavorites = false,
                    isActivePage = active.value,
                    noFilters = true,
                    onGoToGallery = {},
                    onImport = {},
                )
            }
        }

        compose.mainClock.advanceTimeBy(96)
        val bubbles = compose.onNodeWithTag("gallery_empty_particles", useUnmergedTree = true).assertIsDisplayed()
        // Robolectric does not dispatch PixelCopy frame-commit callbacks on a paused clock.
        // Render the same bounds on a real bitmap there and retain PixelCopy on devices.
        fun captureParticles(): ImageBitmap {
            if (android.os.Build.FINGERPRINT != "robolectric") return bubbles.captureToImage()
            val bounds = bubbles.fetchSemanticsNode().boundsInWindow
            return compose.runOnUiThread {
                val bitmap = android.graphics.Bitmap.createBitmap(bounds.width.toInt(), bounds.height.toInt(),
                    android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                canvas.translate(-bounds.left, -bounds.top)
                compose.activity.window.decorView.draw(canvas)
                bitmap.asImageBitmap()
            }
        }
        val before = captureParticles()
        compose.mainClock.advanceTimeBy(1_200)
        val after = captureParticles()
        assertTrue("The bubble canvas must visibly change on the active gallery page", changedPixels(before, after) > 50)

        compose.runOnIdle { active.value = false }
        compose.mainClock.advanceTimeBy(96)
        val stopped = captureParticles()
        compose.mainClock.advanceTimeBy(1_200)
        assertEquals("An off-screen page should not spend frames animating", 0, changedPixels(stopped, captureParticles()))
    }

    private fun changedPixels(before: ImageBitmap, after: ImageBitmap): Int {
        assertEquals(before.width, after.width)
        assertEquals(before.height, after.height)
        val a = before.toPixelMap()
        val b = after.toPixelMap()
        var changed = 0
        for (y in 0 until before.height) {
            for (x in 0 until before.width) {
                if (a[x, y] != b[x, y]) changed++
            }
        }
        return changed
    }
}
