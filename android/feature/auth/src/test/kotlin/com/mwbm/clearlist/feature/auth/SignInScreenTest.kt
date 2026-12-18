package com.mwbm.clearlist.feature.auth

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.GoogleCredentialResult
import com.mwbm.clearlist.core.data.SignInFlow
import com.mwbm.clearlist.core.data.SignInProviders
import com.mwbm.clearlist.core.data.SignInState
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.network.Nonce
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * The sign-in screen and sheet (iOS `AuthView`) with Credential Manager scripted, over the app's real sign-in flow and
 * auth client: iOS's words, Google as the only provider, what its button asks for, cancelling, errors, and how
 * TalkBack reads it.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class SignInScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val launchers = FakeLaunchers()

    private fun showGate(
        harness: SignInHarness = SignInHarness(),
        dark: Boolean = false,
        onContinue: () -> Unit = {},
    ): SignInHarness {
        compose.setContent {
            CompositionLocalProvider(LocalSignInLaunchers provides launchers) {
                ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) { SignInScreen(harness.viewModel, onContinue) }
            }
        }
        compose.waitForIdle()
        return harness
    }

    private fun button(label: String) = compose.onNode(hasText(label) and hasClickAction())

    @Test
    fun `the gate reads as iOS's AuthView, and Continue Without Signing In goes on without an account`() {
        var continued = 0
        showGate(onContinue = { continued++ })
        compose.onNodeWithText("ClearList").assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        listOf(
            "Your smart shopping companion",
            "AI receipt scanning — 4 free scans a month",
            "Sync lists across all your devices",
            "Spending analytics and price tracking",
            "Share lists with household members",
            "Sign in with Google",
        ).forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        // Android signs in with Google only: no Sign in with Apple.
        compose.onNodeWithText("Sign in with Apple").assertDoesNotExist()
        button("Continue Without Signing In").assertIsDisplayed().performClick()
        assertEquals(1, continued)
    }

    @Test
    fun `Google's is one button TalkBack reads by its label, and its logo and the mark aren't read`() {
        showGate()
        for (label in listOf("Sign in with Google", "Continue Without Signing In")) {
            button(label).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        }
        // No image on the screen has a description: the app mark and the providers' logos are decorative.
        assertEquals(
            0,
            compose
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
                .size,
        )
    }

    @Test
    fun `Sign in with Google asks Credential Manager for the nonce's hash, and its credential signs in`() {
        launchers.googleResult = GoogleCredentialResult.Credential("google-jwt", "Sam", "Jones")
        val harness = showGate()
        button("Sign in with Google").performClick()
        compose.waitForIdle()
        assertEquals("1234-web.apps.googleusercontent.com", launchers.googleRequests.single().serverClientId)
        assertEquals(Nonce.sha256("raw-nonce"), launchers.googleRequests.single().nonce)
        assertTrue(harness.auth.isAuthenticated)
        val exchange = harness.project.sent.first { it.first.startsWith("POST /auth/v1/token") }
        assertEquals("POST /auth/v1/token?grant_type=id_token", exchange.first)
        assertTrue(exchange.second, "\"nonce\":\"raw-nonce\"" in exchange.second)
    }

    @Test
    fun `a closed Google sheet says nothing, and no Google account says why`() {
        val harness = showGate()
        button("Sign in with Google").performClick()
        compose.waitForIdle()
        assertNull(harness.flow.state.value.errorMessage)
        assertEquals(0, compose.onAllNodesWithText(SignInFlow.NO_GOOGLE_ACCOUNT).fetchSemanticsNodes().size)
        launchers.googleResult = GoogleCredentialResult.NoAccount
        button("Sign in with Google").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("There's no Google account on this device. Add one in Settings, then try again.").assertIsDisplayed()
        assertFalse(harness.auth.isAuthenticated)
    }

    @Test
    fun `without this build's Google client, the button says it isn't set up and opens nothing`() {
        showGate(SignInHarness(SignInProviders()))
        button("Sign in with Google").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sign in with Google isn't set up in this build of ClearList.").assertIsDisplayed()
        assertEquals(emptyList<Any>(), launchers.googleRequests)
    }

    @Test
    fun `while the answer is exchanged, Signing in… takes the buttons' place, and an error shows below`() {
        var state by mutableStateOf(SignInState(isSigningIn = true))
        compose.setContent {
            ClearlistTheme(
                style = ClearlistStyle.NATIVE,
                darkMode = false,
            ) { SignInScreen(state, SignInActions(continueWithoutSigningIn = {})) }
        }
        compose.onNodeWithText("Signing in…").assertIsDisplayed()
        compose.onNodeWithText("Sign in with Google").assertDoesNotExist()
        state = SignInState(errorMessage = "Supabase error 400: Bad ID token")
        compose.waitForIdle()
        compose.onNodeWithText("Supabase error 400: Bad ID token").assertIsDisplayed()
        compose.onNodeWithText("Signing in…").assertDoesNotExist()
        compose.onNodeWithText("Sign in with Google").assertIsDisplayed()
    }

    @Test
    fun `the sheet offers Cancel, off while signing in, instead of Continue`() {
        var state by mutableStateOf(SignInState())
        var dismissed = 0
        compose.setContent {
            CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                ClearlistTheme(
                    style = ClearlistStyle.NATIVE,
                    darkMode = false,
                ) { SignInSheet(state, SignInActions(), onDismiss = { dismissed++ }) }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Continue Without Signing In").assertDoesNotExist()
        compose.onNodeWithText("Sign in with Google").assertIsDisplayed()
        compose.onNodeWithText("Sign in with Apple").assertDoesNotExist()
        state = SignInState(isSigningIn = true)
        compose.waitForIdle()
        button("Cancel").assertIsNotEnabled()
        state = SignInState()
        compose.waitForIdle()
        button("Cancel").assertIsEnabled().performClick()
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals(1, dismissed)
    }

    @Test
    fun `signing in from the share sheet's sign-in opens its list afterwards`() {
        val harness = SignInHarness()
        val list = UUID.randomUUID()
        compose.setContent {
            CompositionLocalProvider(
                LocalSignInLaunchers provides launchers,
                LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp),
            ) {
                ClearlistTheme(
                    style = ClearlistStyle.NATIVE,
                    darkMode = false,
                ) { SignInSheet(harness.viewModel, onDismiss = {}, returnToListId = list) }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        launchers.googleResult = GoogleCredentialResult.Credential("google-jwt", null, null)
        button("Sign in with Google").performClick()
        compose.waitForIdle()
        assertTrue(harness.auth.isAuthenticated)
        assertEquals(list.toString(), harness.settings[AppSetting.OPEN_LIST_ID])
    }
}
