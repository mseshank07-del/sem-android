package com.mseshank.sem

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class SkeletonScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun appOpensInHardwareWorkspaceAndShowsSdHistory() {
        compose.onNodeWithText("Sensor readings").assertIsDisplayed()
        compose.onNodeWithText("Start live demo").assertDoesNotExist()
        compose.onNodeWithText("Manage devices").performClick()
        compose.onNodeWithText("Bluetooth devices").assertIsDisplayed()
        compose.onNodeWithText("Scan for SEM nodes").assertIsDisplayed()
        compose.onNodeWithText("Simulation").assertDoesNotExist()
        compose.onNodeWithText("History").performClick()
        compose.onNodeWithText("SD card readings").assertIsDisplayed()
        compose.onNodeWithText("Export CSV").assertIsDisplayed()
        compose.onNodeWithText("Status").performClick()
        compose.onNodeWithText("Request recovery").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Demo checks").assertDoesNotExist()
    }
}
