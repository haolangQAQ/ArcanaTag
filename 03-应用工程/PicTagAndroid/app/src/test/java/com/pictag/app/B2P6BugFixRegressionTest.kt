package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppSettings
import com.pictag.app.data.SettingsRepository
import com.pictag.app.ui.SelectionOps
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class B2P6BugFixRegressionTest {

    @Test
    fun `xnnpack is disabled in AutoTagger and MarianTranslator`() {
        val autoTagger = File("src/main/java/com/pictag/app/data/AutoTagger.kt")
        val translator = File("src/main/java/com/pictag/app/data/MarianTranslator.kt")
        assertTrue("AutoTagger.kt must exist", autoTagger.exists())
        assertTrue("MarianTranslator.kt must exist", translator.exists())

        val taggerText = autoTagger.readText()
        val translatorText = translator.readText()
        assertFalse("AutoTagger must not call addXnnpack(", taggerText.contains("addXnnpack("))
        assertFalse("MarianTranslator must not call addXnnpack(", translatorText.contains("addXnnpack("))
        assertTrue(
            "AutoTagger 必须指向带中间层引出的 v3.2.2 主模型（v1/Fortuna 共用同一份）",
            taggerText.contains("models/student_v3_2_2_fortuna_q8.onnx"),
        )
    }

    @Test
    fun `all FastSideScrollbar calls in Collections, SeriesOrganizer, and SimilarMedia align CenterEnd`() {
        val targets = listOf(
            File("src/main/java/com/pictag/app/ui/CollectionsScreen.kt"),
            File("src/main/java/com/pictag/app/ui/SeriesOrganizerSheet.kt"),
            File("src/main/java/com/pictag/app/ui/SimilarMediaSheet.kt"),
        )
        for (file in targets) {
            assertTrue("${file.path} must exist", file.exists())
            val chunks = file.readText().split("FastSideScrollbar(").drop(1)
            assertTrue("${file.name} must contain at least one FastSideScrollbar", chunks.isNotEmpty())
            for ((idx, chunk) in chunks.withIndex()) {
                val callSnippet = chunk.lines().take(12).joinToString("\n")
                assertTrue(
                    "${file.name} FastSideScrollbar #$idx must align CenterEnd",
                    callSnippet.contains("Alignment.CenterEnd"),
                )
            }
        }
    }

    @Test
    fun `settings repository persists albumsMainLayout and albumsGridColumns 1 to 4`() = runBlocking {
        val defaults = AppSettings()
        assertEquals("grid", defaults.albumsMainLayout)
        assertEquals(2, defaults.albumsGridColumns)

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = SettingsRepository(ctx)

        repo.setAlbumsMainLayout("list")
        assertEquals("list", repo.settings.first().albumsMainLayout)
        repo.setAlbumsMainLayout("invalid_mode")
        assertEquals("grid", repo.settings.first().albumsMainLayout)

        for (cols in 1..4) {
            repo.setAlbumsGridColumns(cols)
            assertEquals(cols, repo.settings.first().albumsGridColumns)
        }
        repo.setAlbumsGridColumns(99)
        assertEquals(4, repo.settings.first().albumsGridColumns)
        repo.setAlbumsGridColumns(2)
        repo.setAlbumsMainLayout("grid")
    }

    @Test
    fun `string key SelectionOps toggleSelectAllKeys and invertKeys preserve off-filter selections`() {
        val visible = listOf("sig_a", "sig_b", "sig_c")
        val initial = setOf("sig_b", "sig_other_tab")

        val inverted = SelectionOps.invertKeys(initial, visible)
        assertEquals(setOf("sig_a", "sig_c", "sig_other_tab"), inverted)

        val allSelected = SelectionOps.toggleSelectAllKeys(inverted, visible)
        assertEquals(setOf("sig_a", "sig_b", "sig_c", "sig_other_tab"), allSelected)
        assertTrue(SelectionOps.isAllKeysSelected(allSelected, visible))

        val clearedVisible = SelectionOps.toggleSelectAllKeys(allSelected, visible)
        assertEquals(setOf("sig_other_tab"), clearedVisible)
        assertFalse(SelectionOps.isAllKeysSelected(clearedVisible, visible))
    }
}
