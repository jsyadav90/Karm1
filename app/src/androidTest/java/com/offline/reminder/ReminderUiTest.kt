package com.offline.reminder

import android.Manifest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderUiTest {
    @get:Rule
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun appLaunchesAndShowsKram() {
        composeRule.onAllNodesWithText("Kram").onFirst().assertIsDisplayed()
    }

    @Test
    fun settingsChangeKeepsSettingsScreenVisible() {
        composeRule.onAllNodesWithText("Settings").onLast().performClick()
        composeRule.onNodeWithContentDescription("Dark theme").performClick()
        composeRule.onAllNodesWithText("Settings").onFirst().assertIsDisplayed()
    }

    @Test
    fun addReminderAndDisplayIt() {
        composeRule.onNodeWithContentDescription("Add reminder").performClick()
        composeRule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Production UI test")
        composeRule.onNodeWithText("Tomorrow").performClick()
        composeRule.onNodeWithText("Production UI test").assertExists()
        composeRule.onNodeWithText("Save").performClick()
        composeRule.onAllNodesWithText("All").onLast().performClick()
        composeRule.onAllNodesWithText("All").onFirst().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Production UI test").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Production UI test").assertIsDisplayed()
    }
}
