package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppleAccountDeletion
import com.mwbm.clearlist.core.data.DeletionMethod
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Account ▸ Delete Account as a tap and TalkBack meet it (iOS ViewsSettingsView.swift:171-176, :319-328 and
 * `DeleteAccountView`): the row (`delete-account`) asking first, in words naming the provider; Resume Account Deletion
 * while one is pending; and the sheet's states: Continue with Google (`confirm-account-deletion-google`), the request
 * under way with Cancel off, Retry and its note, the error, the Apple stopgap's support page, and closing once deleted.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class DeleteAccountScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var sheet by mutableStateOf(DeleteAccountState())
    private val actions =
        DeleteAccountActions(
            continueWithGoogle = { calls += "google" },
            retry = { calls += "retry" },
            openSupport = { calls += "support $it" },
        )

    private fun settings(
        pending: Boolean = false,
        google: Boolean = true,
    ) {
        val state = SettingsSamples.account(ClearlistStyle.NATIVE, dark = false, pending = pending)
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            SettingsFrame(
                state.copy(account = state.account.copy(confirmsWithGoogle = google)),
                subpages = SettingsSubpages(deleteAccount = { onDismiss -> DeleteAccountSheet(sheet, actions, onDismiss) }),
            )
        }
    }

    private fun showSheet(state: DeleteAccountState) {
        sheet = state
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            OverSettings({ SettingsFrame(SettingsSamples.account(ClearlistStyle.NATIVE, dark = false)) }) {
                DeleteAccountSheet(sheet, actions) { calls += "closed" }
            }
        }
    }

    private fun button(label: String) = compose.onNode(hasText(label) and hasClickAction())

    @Test
    fun `Delete Account asks first, naming Google, then opens the sheet`() {
        settings()
        compose
            .onNodeWithTag(
                DELETE_ACCOUNT_TAG,
            ).performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        compose.onNodeWithTag(DELETE_ACCOUNT_TAG).performClick()
        compose.onNodeWithText("Delete your Clearlist account permanently?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Your cloud backups, owned shared lists, and memberships will be deleted. Other members will lose access to lists " +
                    "you own. Personal device data will remain. You will confirm with Google before deletion.",
            ).assertIsDisplayed()
        button("Cancel").performClick()
        assertEquals(0, compose.onAllNodesWithText("Confirm your Google Account").fetchSemanticsNodes().size)
        compose.onNodeWithTag(DELETE_ACCOUNT_TAG).performClick()
        compose.onAllNodesWithText("Delete Account")[1].performClick()
        compose.onNodeWithText("Confirm your Google Account").assertIsDisplayed()
    }

    @Test
    fun `an Apple account's question names Apple`() {
        settings(google = false)
        compose.onNodeWithTag(DELETE_ACCOUNT_TAG).performScrollTo().performClick()
        compose.onNodeWithText("You will confirm with Apple before deletion.", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a pending deletion turns Sign Out off and Resume Account Deletion opens the sheet`() {
        settings(pending = true)
        compose.onNodeWithText("Sign Out").performScrollTo().assertIsNotEnabled()
        compose
            .onNodeWithText(
                "Deletion is in progress. Retry it before signing out or changing accounts; personal data on this device remains available.",
            ).performScrollTo()
            .assertIsDisplayed()
        button("Resume Account Deletion").performScrollTo().performClick()
        compose.onNodeWithText("Confirm your Google Account").assertIsDisplayed()
    }

    @Test
    fun `nothing pending, no Resume`() {
        settings()
        assertEquals(0, compose.onAllNodesWithText("Resume Account Deletion").fetchSemanticsNodes().size)
        compose.onNodeWithText("Sign Out").performScrollTo().assertIsEnabled()
    }

    @Test
    fun `a Google account continues with Google`() {
        showSheet(DeleteAccountState(method = DeletionMethod.Google))
        compose.onNode(hasText("Delete Account") and isHeading()).assertIsDisplayed()
        compose.onNode(hasText("Confirm your Google Account") and isHeading()).assertIsDisplayed()
        compose
            .onNodeWithText(
                "Continue with the Google Account linked to this Clearlist account to permanently delete your account, cloud " +
                    "backups, and lists you own in collaboration. Your memberships in other lists will be removed. Personal lists, " +
                    "receipts, and history stored on this device will remain.",
            ).assertIsDisplayed()
        // One button for TalkBack, the logo decorative.
        compose
            .onNodeWithTag(CONFIRM_DELETION_GOOGLE_TAG)
            .assert(hasText("Continue with Google"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals(listOf("google"), calls)
    }

    @Test
    fun `while deleting, the sheet says so and Cancel is off`() {
        showSheet(DeleteAccountState(isDeleting = true, pending = true))
        compose.onNodeWithText("Deleting account…").assertIsDisplayed()
        button("Cancel").assertIsNotEnabled()
        assertEquals(0, compose.onAllNodesWithText("Retry Account Deletion").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Continue with Google").fetchSemanticsNodes().size)
    }

    @Test
    fun `a pending deletion offers Retry with its note, and an error shows under it`() {
        showSheet(DeleteAccountState(pending = true, errorMessage = "Supabase error 500: Account deletion could not finish."))
        compose
            .onNodeWithText(
                "Deletion has started. This retries the saved request without signing in again. You can keep using personal data " +
                    "while the request is pending.",
            ).assertIsDisplayed()
        compose.onNodeWithText("Supabase error 500: Account deletion could not finish.").assertIsDisplayed()
        button("Retry Account Deletion").performClick()
        assertEquals(listOf("retry"), calls)
        button("Cancel").assertIsEnabled().performClick()
        compose.waitUntil(3_000) { "closed" in calls }
    }

    @Test
    fun `an Apple account can't be deleted here yet and is sent to the support page`() {
        showSheet(DeleteAccountState(method = DeletionMethod.Apple(AppleAccountDeletion.NotYet())))
        compose.onNode(hasText("Confirm your Apple ID") and isHeading()).assertIsDisplayed()
        compose
            .onNodeWithText(
                "Clearlist for Android can't confirm an Apple ID yet, so this account can't be deleted here. Delete it in Clearlist " +
                    "on an iPhone, or ask us to delete it through the support page.",
            ).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Continue with Google").fetchSemanticsNodes().size)
        button("Open Support Page").performClick()
        assertEquals(listOf("support https://clearl1st.mwbm.io/support"), calls)
    }

    @Test
    fun `the sheet closes itself once the account has been deleted`() {
        showSheet(DeleteAccountState(isDeleting = true))
        compose.runOnIdle { sheet = DeleteAccountState(finished = true) }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Deleting account…").fetchSemanticsNodes().size)
        assertTrue("closed" in calls)
    }
}
