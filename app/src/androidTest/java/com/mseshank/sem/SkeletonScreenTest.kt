package com.mseshank.sem

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

/** Tests real screen behaviour in an emulator; simulated data remains visibly labelled. */
class SkeletonScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun demoStartsAndStopsWithoutClaimingHardwareData() {
        compose.onNodeWithText("Simulation only — no hardware connected").assertIsDisplayed()
        compose.onNodeWithText("Start demo").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Node: demo-node-01", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Sample type: simulated · SD confirmation: unavailable").assertIsDisplayed()
        compose.onNodeWithText("Stop demo").performClick()
        compose.onNodeWithText("Demo stopped").assertIsDisplayed()
        compose.onNodeWithText("Start demo").assertIsDisplayed()
    }
}
