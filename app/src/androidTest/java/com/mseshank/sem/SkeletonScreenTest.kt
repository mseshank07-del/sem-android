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
        val latestLiveBeforeRecovery = compose.onNode(hasText("Node: demo-node-", substring = true))
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        compose.onNodeWithText("Status").performClick()
        compose.onNodeWithText("Resend last record").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Duplicate ignored — saved count unchanged").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Test incomplete message").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Message rejected — incomplete or invalid data").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("This session · duplicates: 1 · rejected: 1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Test corrupted frame").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("This session · duplicates: 1 · rejected: 2").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Test missing-record recovery").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Recovered records: 3").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Dashboard").performClick()
        compose.onNodeWithText(latestLiveBeforeRecovery).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("History").performClick()
        compose.onNodeWithText("Export CSV").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("Node: All nodes").performClick()
        compose.onNodeWithText("demo-node-01").performClick()
        compose.onNodeWithText("Node: demo-node-01").assertIsDisplayed()
        compose.onNodeWithText("Devices").performClick()
        compose.onNodeWithText("Bluetooth").performClick()
        compose.onNodeWithText("Scan for SEM nodes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Dashboard").performClick()
        compose.onNodeWithText("Live sensor workspace").assertIsDisplayed()
    }
}
