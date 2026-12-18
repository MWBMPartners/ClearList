package com.mwbm.clearlist.feature.sharing

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The People sheet with the membership RPCs (client spec §3), Native style, light: src/test/screenshots/share/members-<state>-native-light.png.
 * The owner's trip (Leave Trip beside Stop Sharing), a delegated admin's (no menu on the owner's row), the last person's Leave, and the
 * dialogs: Make {name} the Owner?, Leave “{trip}”? naming the successor, and Delete {list}? for the last person. The dialogs open through
 * the controls' click action, not a touch, so no press ripple is left fading in the capture.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class MembershipScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(state: ShareListState) {
        compose.showForCapture(ClearlistStyle.NATIVE, false) { Sheet(state, SheetDetent.Large, ShareListActions()) }
        compose.mainClock.advanceTimeBy(2_000)
    }

    private fun path(name: String) = "src/test/screenshots/share/members-$name-native-light.png"

    private fun scrolledToLeave(
        state: ShareListState,
        name: String,
    ) {
        show(state)
        compose.onNodeWithTag("share-leave").performScrollTo()
        compose.waitForIdle()
        compose.captureRoot(path(name))
    }

    @Test
    fun ownerTripDanger() = scrolledToLeave(ShareListSamples.tripOwnerMembership(), "owner-trip")

    @Test
    fun adminTripDanger() = scrolledToLeave(ShareListSamples.tripAdminMembership(), "admin-trip")

    @Test
    fun soleOwnerDanger() = scrolledToLeave(ShareListSamples.soleOwner(), "sole-owner")

    @Test
    fun viewerDanger() = scrolledToLeave(ShareListSamples.viewerMembership(), "viewer")

    @Test
    fun transferDialog() {
        show(ShareListSamples.tripOwnerMembership())
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasContentDescription("Manage Jo"),
            ).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("member-transfer-ownership").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        compose.captureScreen(path("transfer-dialog"))
    }

    @Test
    fun ownerLeaveDialog() {
        show(ShareListSamples.tripOwnerMembership())
        compose.onNodeWithTag("share-leave").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        compose.captureScreen(path("leave-dialog"))
    }

    @Test
    fun deleteDialog() {
        show(ShareListSamples.soleOwner())
        compose.onNodeWithTag("share-leave").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        compose.captureScreen(path("delete-dialog"))
    }
}
