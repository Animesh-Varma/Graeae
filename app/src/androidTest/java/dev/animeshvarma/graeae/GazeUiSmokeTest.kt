package dev.animeshvarma.graeae

import android.Manifest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator smoke test: the app launches with camera permission, shows the
 * start control, and a start either enters the calibration overlay (front
 * camera available) or shows the visible camera-error state (no front camera).
 * It never asserts gaze accuracy - that needs a physical camera and a face.
 */
@RunWith(AndroidJUnit4::class)
class GazeUiSmokeTest {

    @get:Rule(order = 0)
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun idleShowsStartControl() {
        compose.onNodeWithText("Graeae Neural Core").assertIsDisplayed()
        compose.onNodeWithText("Initiate Neural Calibration").assertIsDisplayed()
        compose.onNodeWithText("Calibration detail").assertIsDisplayed()
        compose.onNodeWithText("Standard (17 points)").assertIsDisplayed()
    }

    @Test
    fun overlaySettingsScreenRendersControlsAndReturns() {
        compose.onNodeWithText("Overlay settings").performClick()
        compose.onNodeWithText("Hole size").assertIsDisplayed()
        compose.onNodeWithText("Show").assertIsDisplayed()
        compose.onNodeWithText("Dim").assertIsDisplayed()
        compose.onNodeWithText("Show circle / pointer ring").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Let touches through", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Back").performScrollTo().performClick()
        compose.onNodeWithText("Initiate Neural Calibration").assertIsDisplayed()
    }

    @Test
    fun startEntersCalibrationOrShowsCameraError() {
        compose.onNodeWithText("Initiate Neural Calibration").performClick()

        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithText("look at each dot", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Try again").fetchSemanticsNodes().isNotEmpty()
        }

        val calibrating = compose.onAllNodesWithText("look at each dot", substring = true)
            .fetchSemanticsNodes().isNotEmpty()
        if (calibrating) {
            compose.onNodeWithText("Point 1 of 17 — look at the dot and hold your gaze.").assertIsDisplayed()
            // The emulated front feed has no face, so the guidance must surface after the grace period.
            compose.waitUntil(timeoutMillis = 6_000) {
                compose.onAllNodesWithText("No face detected", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Cancel").performClick()
        } else {
            // The error state must not be mistaken for calibration.
            assert(
                compose.onAllNodesWithText("look at each dot", substring = true)
                    .fetchSemanticsNodes().isEmpty()
            ) { "calibration overlay must not show when the camera failed to start" }
            // Exactly one visible "Try again" label (unmerged tree catches duplicates inside the button).
            compose.onAllNodesWithText("Try again", useUnmergedTree = true).assertCountEquals(1)
            compose.onNodeWithText("Try again").assertIsDisplayed()
            compose.onNodeWithText("Dismiss").performClick()
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Initiate Neural Calibration").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Initiate Neural Calibration").assertIsDisplayed()
    }
}
