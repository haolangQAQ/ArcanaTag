package com.pictag.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pictag.app.data.SettingsRepository
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.TagRule
import com.pictag.app.data.TaggingSensitivity
import com.pictag.app.data.VaultStats
import com.pictag.app.data.toTaggingOptions
import com.pictag.app.ui.theme.PicTagTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TagDensitySettingsTest {
    @get:Rule val compose = createAndroidComposeRule<DuplicateTestHostActivity>()

    @Test fun importDensityCanSwitchBetweenAllChoicesAndReturnToTheDefault() {
        compose.setContent {
            var current by remember { mutableStateOf(TaggingSensitivity.BALANCED) }
            PicTagTheme {
                Column {
                    TagDensitySelector(selected = current, onSelect = { current = it }, forImport = true)
                }
            }
        }
        compose.onNodeWithTag("import-tag-density-BALANCED").assertIsSelected()
        listOf(TaggingSensitivity.STRICT, TaggingSensitivity.RECALL, TaggingSensitivity.BALANCED).forEach { choice ->
            compose.onNodeWithTag("import-tag-density-${choice.name}").performTouchInput { click(center) }
            TaggingSensitivity.entries.forEach { density ->
                val radio = compose.onNodeWithTag("import-tag-density-${density.name}")
                if (density == choice) radio.assertIsSelected() else radio.assertIsNotSelected()
            }
        }
    }

    @Test fun touchingDensitySelectsTheRadioAndTheNextJobAndPersistsTheActualThreshold() {
        val repo = SettingsRepository(compose.activity.applicationContext)
        val original = runBlocking { withTimeout(5_000) { repo.settings.first() } }
        val allowWrite = CompletableDeferred<Unit>()
        val writeFinished = AtomicBoolean(false)
        var usedForNextJob: TaggingSensitivity? = null
        try {
            val initial = original.copy(taggingSensitivity = TaggingSensitivity.BALANCED.name, taggingMaxTags = 26)
            runBlocking { repo.setTaggingDefaults(initial.toTaggingOptions()) }
            compose.setContent {
                val settings by repo.settings.collectAsState(initial)
                val scope = rememberCoroutineScope()
                PicTagTheme {
                    SettingsScreen(
                        settings = settings,
                        isDecoyMode = false,
                        tagCatalog = null,
                        onDarkThemeChange = {},
                        onLayoutChange = {},
                        onGridColumnsChange = {},
                        onSortChange = { _, _ -> },
                        onFlagSecureChange = {},
                        onSetPin = {},
                        onClearPin = {},
                        onSetDecoyPin = {},
                        onClearDecoyPin = {},
                        onTagPending = { usedForNextJob = it },
                        onRetryFailedTagging = {},
                        taggingRunning = false,
                        onTaggingDefaultsChange = { change ->
                            scope.launch {
                                allowWrite.await()
                                repo.updateTaggingDefaults(change)
                                writeFinished.set(true)
                            }
                        },
                        onSetTagThreshold = { _, _ -> },
                        onClearTagThresholds = {},
                        onDiagnose = {},
                        onClearDiagnostics = {},
                        diagnostics = null,
                        onResetAndRetag = { _, _, _ -> },
                        bottomNavSpace = 0.dp,
                        isActivePage = false,
                        scrollToTopRequest = 0,
                        onExportBackup = {},
                        onOpenDuplicateScan = {},
                        vaultStats = VaultStats(totalCount = 1, pendingCount = 1),
                    )
                }
            }

            compose.onNodeWithTag("settings-page").performScrollToIndex(3)
            compose.onNodeWithText("AI 自动打标").performTouchInput { click(center) }
            val balanced = compose.onNodeWithTag("tag-density-BALANCED")
            val recall = compose.onNodeWithTag("tag-density-RECALL")
            balanced.performScrollTo().assertIsSelected()
            recall.performTouchInput { click(center) }.assertIsSelected()
            balanced.assertIsNotSelected()

            // Starting a job immediately must use the visible choice, even while the write is held.
            compose.onNodeWithTag("start-settings-tagging").performScrollTo().performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(TaggingSensitivity.RECALL, usedForNextJob) }
            runBlocking {
                withTimeout(5_000) {
                    assertEquals(TaggingSensitivity.BALANCED, repo.settings.first().toTaggingOptions().sensitivity)
                    repo.updateTaggingDefaults { it.copy(automaticTagLimit = 12) }
                }
            }
            allowWrite.complete(Unit)
            // Keep pumping the main looper while the UI coroutine resumes and DataStore writes.
            compose.waitUntil(timeoutMillis = 10_000) { writeFinished.get() }
            runBlocking {
                withTimeout(5_000) {
                    val persisted = SettingsRepository(compose.activity.applicationContext).settings.first().toTaggingOptions()
                    assertEquals(TaggingSensitivity.RECALL, persisted.sensitivity)
                    assertEquals(12, persisted.automaticTagLimit)
                    val catalog = TagCatalog(listOf(
                        TagRule(
                            id = "neutral_example",
                            zh = "测试颜色",
                            en = "example_color",
                            category = "test",
                            rules = listOf(listOf("example_color")),
                            threshold = 0.50f,
                            excludeTags = emptyList(),
                            excludeThreshold = 0.4f,
                            filenameKeywords = emptyList(),
                        ),
                    ))
                    val scores = mapOf("example_color" to 0.48f)
                    assertEquals(emptyList<String>(), catalog.mapScores(scores, sensitivity = TaggingSensitivity.BALANCED).map { it.first.id })
                    assertEquals(listOf("neutral_example"), catalog.mapScores(scores, sensitivity = persisted.sensitivity).map { it.first.id })
                }
            }
        } finally {
            runBlocking { withTimeout(5_000) { repo.setTaggingDefaults(original.toTaggingOptions()) } }
        }
    }
}
