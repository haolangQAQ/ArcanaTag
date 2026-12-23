package com.pictag.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pictag.app.data.MAX_NUMBERED_TAG_LIMIT
import com.pictag.app.ui.theme.PicTagTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TagCountSliderTest {
    @get:Rule val compose = createAndroidComposeRule<DuplicateTestHostActivity>()

    @Test fun touchSelectionShowsImmediatelyBeforeStorageEcho() {
        val persisted = mutableIntStateOf(0)
        val commits = mutableListOf<Int>()
        compose.setContent {
            PicTagTheme { AnimatedTagCountSlider(persisted.intValue, { commits.add(it) }) }
        }

        compose.onNodeWithTag("automatic-tag-limit").performTouchInput { click(center) }
        compose.onNodeWithText("18 个").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(18), commits)
            assertEquals(0, persisted.intValue)
            persisted.intValue = 18
        }

        val presets = compose.onNodeWithTag("automatic-tag-limit-presets")
        presets.performTouchInput { click(center) }
        compose.onNodeWithTag("automatic-tag-limit-preset-" + (MAX_NUMBERED_TAG_LIMIT + 1))
            .performTouchInput { click(center) }
        compose.onNodeWithText("不设上限").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(18, 0), commits) }
    }

    @Test fun verticalSwipeOnTrackScrollsWithoutChangingLimit() {
        val scroll = ScrollState(0)
        val commits = mutableListOf<Int>()
        compose.setContent {
            PicTagTheme {
                Column(Modifier.verticalScroll(scroll)) {
                    Spacer(Modifier.height(100.dp))
                    AnimatedTagCountSlider(18, { commits.add(it) })
                    Spacer(Modifier.height(1_200.dp))
                }
            }
        }

        compose.onNodeWithTag("automatic-tag-limit").performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue(scroll.value > 0)
            assertTrue(commits.isEmpty())
        }
    }
}
