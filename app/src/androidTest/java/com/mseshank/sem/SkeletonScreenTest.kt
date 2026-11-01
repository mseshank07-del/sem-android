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
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Start demo") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Start demo").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Node: demo-node-01", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Sample type: simulated · SD confirmation: unavailable").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Stop demo").performScrollTo().performClick()
        compose.onNodeWithText("Demo stopped").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Resend last record").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Duplicate ignored — saved count unchanged").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Test incomplete message").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Message rejected — incomplete or invalid data").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("This session · duplicates: 1 · rejected: 1").performScrollTo().assertIsDisplayed()
    }
}
