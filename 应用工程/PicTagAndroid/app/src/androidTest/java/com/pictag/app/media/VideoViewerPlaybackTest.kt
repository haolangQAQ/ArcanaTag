package com.pictag.app.media

import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pictag.app.GalleryViewModel
import com.pictag.app.PicTagApplication
import com.pictag.app.data.MediaItem
import com.pictag.app.ui.DuplicateTestHostActivity
import com.pictag.app.ui.ViewerPage
import com.pictag.app.ui.theme.PicTagTheme
import java.io.File
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoViewerPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<DuplicateTestHostActivity>()

    @Test fun a_originalShortA() = checkFixture("sample1.mp4")
    @Test fun a_originalShortB() = checkFixture("sample2.mp4")
    @Test fun a_ordinaryControl() = checkFixture("control.mp4")
    @Test fun matrixAvcWithAudio() = checkFixture("matrix/h264-aac.mp4")
    @Test fun matrixSilentAvc() = checkFixture("matrix/silent-avc.mp4")
    @Test fun matrixHevc() = checkFixture("matrix/hevc-hvc1-aac.mp4")
    @Test fun matrixVp9Webm() = checkFixture("matrix/vp9-opus.webm")
    @Test fun matrixAvcMov() = checkFixture("matrix/h264-aac.mov")
    @Test fun matrixAvcMkv() = checkFixture("matrix/h264-aac.mkv")
    @Test fun matrixAnimatedGif() = checkFixture("matrix/animated.gif")

    private fun checkFixture(fixture: String) {
        val app = compose.activity.application as PicTagApplication
        val repository = app.container.repository
        val file = File(File(app.getExternalFilesDir(null), "playback_fixtures"), fixture)
        assertTrue("Missing fixture: " + fixture, file.isFile && file.length() > 0)
        val viewModel = GalleryViewModel(app)
        val gif = file.extension.equals("gif", ignoreCase = true)
        val item = runBlocking {
            withTimeout(60_000L) {
                val outcome = repository.importUris(listOf(Uri.fromFile(file)), onProgress = {})
                assertEquals("Import failed for " + fixture, 1, outcome.imported)
                val entity = repository.observeMedia(outcome.importedIds.single()).filterNotNull().first()
                MediaItem(entity.id, entity.displayName, entity.mediaType, emptyList(), false,
                    entity.takenAt, false, durationMs = entity.durationMs, entity = entity)
            }
        }
        val visible = mutableStateOf(false)
        compose.setContent {
            PicTagTheme {
                Box(Modifier.fillMaxSize()) {
                    if (visible.value) {
                        ViewerPage(
                            item = item,
                            isCurrent = true,
                            viewModel = viewModel,
                            chromeVisible = false,
                            onChromeVisibleChange = {},
                            holdChrome = false,
                            isLandscape = false,
                            onToggleOrientation = {},
                            fitWidthMode = false,
                            onZoomChange = { _, _ -> },
                            bottomInset = 0.dp,
                        )
                    } else {
                        Button(onClick = { visible.value = true }) { Text("Open fixture") }
                    }
                }
            }
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        repeat(3) { attempt ->
            compose.onNodeWithText("Open fixture").performTouchInput { click() }
            val signatures = mutableSetOf<Int>()
            try {
                compose.waitUntil(30_000L) {
                    if (gif) {
                        var showingAnimation = false
                        instrumentation.runOnMainSync {
                            val view = findView(compose.activity.window.decorView) {
                                it is ImageView && (it.drawable as? AnimatedImageDrawable)?.isRunning == true
                            }
                            showingAnimation = view?.isShown == true
                        }
                        if (showingAnimation) {
                            // Synthetic GIF only. Sample the actual screen, without persisting any screenshot.
                            instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                                try {
                                    val sample = IntArray(24 * 24) { i ->
                                        val x = bitmap.width / 6 + (i % 24) * bitmap.width / 36
                                        val y = bitmap.height / 3 + (i / 24) * bitmap.height / 72
                                        bitmap.getPixel(x, y)
                                    }
                                    if (sample.any { it != sample[0] }) signatures.add(sample.contentHashCode())
                                } finally { bitmap.recycle() }
                            }
                        }
                    } else {
                        instrumentation.runOnMainSync {
                            val texture = findView(compose.activity.window.decorView) { it is TextureView } as? TextureView
                            texture?.takeIf { it.isShown && it.isAvailable }?.getBitmap(48, 48)?.let { bitmap ->
                                try {
                                    val pixels = IntArray(48 * 48)
                                    bitmap.getPixels(pixels, 0, 48, 0, 0, 48, 48)
                                    if (pixels.any { it != pixels[0] }) signatures.add(pixels.contentHashCode())
                                } finally { bitmap.recycle() }
                            }
                        }
                    }
                    signatures.size >= 3
                }
            } catch (failure: Exception) {
                throw AssertionError(fixture + " no moving display on open " + (attempt + 1) +
                    " (" + signatures.size + " distinct frames)", failure)
            }
            compose.runOnIdle { visible.value = false }
        }
    }

    private fun findView(root: View, matches: (View) -> Boolean): View? {
        if (matches(root)) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findView(root.getChildAt(i), matches)?.let { return it }
        }
        return null
    }
}
