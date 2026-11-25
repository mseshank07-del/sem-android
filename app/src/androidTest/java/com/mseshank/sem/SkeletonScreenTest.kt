package com.mseshank.sem

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class SkeletonScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun appOpensInHardwareWorkspaceAndShowsSdHistory() {
        compose.onNodeWithText("Scan for sensor").assertIsDisplayed()
        compose.onNodeWithText("Start live demo").assertDoesNotExist()
        compose.onNodeWithTag("sem-tab-1").performClick()
        compose.onNodeWithText("No sensor connected").assertIsDisplayed()
        compose.onNodeWithText("Scan for SEM nodes").assertIsDisplayed()
        compose.onNodeWithText("Simulation").assertDoesNotExist()
        compose.onNodeWithTag("sem-tab-2").performClick()
        compose.onNodeWithText("readings copied from the sensor", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Export CSV").assertIsDisplayed()
        compose.onNodeWithTag("sem-tab-3").performClick()
        compose.onNodeWithText("Request recovery").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Demo checks").assertDoesNotExist()
    }
}
