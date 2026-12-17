package com.mwbm.clearlist.feature.sharing

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.testing.screenshot.captureRoot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A shared trip's People with trip admins and AI planning privacy (AI trips A3; iOS `memberRow`, `privacySection`), Native style, light:
 * src/test/screenshots/share/trip-admins-<state>[-font-2]-native-light.png. OWNER Sam's own view: "Owner · Admin" and "Admin" as an
 * extra line, the role capsules, the "AI Planning Privacy" row with Revoke; VIEWER Jo's view: the badges and nothing to press.
 * `check` compares them pixel for pixel.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class TripAdminRowsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun owner() = compose.captureAdmins("owner", ShareListSamples.tripAdmins())

    @Test
    fun admin() = compose.captureAdmins("admin", ShareListSamples.tripAdminView())

    @Test
    fun viewer() = compose.captureAdmins("viewer", ShareListSamples.tripViewerView())
}

/** The same at font scale 2.0: the badge is its own line, the capsules and the Revoke button keep 48 dp. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS, fontScale = 2.0f)
class TripAdminRowsLargeTextScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun ownerAtFontScale2() = compose.captureAdmins("owner", ShareListSamples.tripAdmins(), "-font-2", scrollToPrivacy = true)

    @Test
    fun viewerAtFontScale2() = compose.captureAdmins("viewer", ShareListSamples.tripViewerView(), "-font-2")
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.captureAdmins(
    name: String,
    state: ShareListState,
    suffix: String = "",
    scrollToPrivacy: Boolean = false,
) {
    showForCapture(ClearlistStyle.NATIVE, false) { Sheet(state, SheetDetent.Large) }
    mainClock.advanceTimeBy(2_000)
    if (scrollToPrivacy) {
        onNodeWithTag("trip-ai-privacy").performScrollTo()
        waitForIdle()
    }
    captureRoot("src/test/screenshots/share/trip-admins-$name$suffix-native-light.png")
}
