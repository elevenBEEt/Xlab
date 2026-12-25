package com.xlab.camera

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Starts the real app, without a camera, and walks through its pages. */
@RunWith(RobolectricTestRunner::class)
class LaunchTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun opensAndEveryPageCanBeReachedAndLeft() {
        rule.onNodeWithContentDescription("Take photo").assertIsDisplayed()
        rule.onNodeWithContentDescription("Settings").performClick()
        rule.onNodeWithText("Fuji Velvia").performClick()
        rule.onNodeWithText("Contrast").assertIsDisplayed()
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText("Edit film").performClick()
        rule.onNodeWithText("Strength").assertIsDisplayed()
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithContentDescription("Your photos").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("No photos yet").assertIsDisplayed() }.isSuccess }
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithContentDescription("Take photo").assertIsDisplayed()
    }

    @Test fun volumeKeyIsTakenByTheCamera() {
        rule.onNodeWithContentDescription("Take photo").assertIsDisplayed()
        assertTrue(rule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
    }
}
