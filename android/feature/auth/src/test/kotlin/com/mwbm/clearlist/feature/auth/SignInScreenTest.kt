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
import androidx.lifecycle.Lifecycle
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
import com.mwbm.clearlist.core.network.Pkce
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
 * The sign-in screen and sheet (iOS `AuthView`) with Credential Manager and the browser scripted, over the app's real
 * sign-in flow and auth client: iOS's words, what each button asks for, cancelling, errors, the browser's callback, and
 * how TalkBack reads it.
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
    fun `the gate reads as iOS's AuthView, and Continue without signing in goes on without an account`() {
        var continued = 0
        showGate(onContinue = { continued++ })
        compose.onNodeWithText("Clearlist").assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        listOf(
            "Your smart shopping companion",
            "AI receipt scanning — 4 free scans a month",
            "Sync lists across all your devices",
            "Spending analytics and price tracking",
            "Share lists with household members",
            "Sign in with Google",
            "Sign in with Apple",
        ).forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        button("Continue without signing in").assertIsDisplayed().performClick()
        assertEquals(1, continued)
    }

    @Test
    fun `each provider is one button TalkBack reads by its label, and the logos and mark aren't read`() {
        showGate()
        for (label in listOf("Sign in with Google", "Sign in with Apple", "Continue without signing in")) {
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
    fun `Sign in with Apple opens Supabase's page in the browser, in the screen's colours`() {
        val harness = showGate(dark = true)
        button("Sign in with Apple").performClick()
        val (page, dark) = launchers.pages.single()
        val verifier = harness.verifiers.load()!!
        assertTrue(
            page,
            page.startsWith("https://example.invalid/auth/v1/authorize?provider=apple&redirect_to=clearlist%3A%2F%2Fauth%2Fcallback"),
        )
        assertTrue(page, "code_challenge=${Pkce.challenge(verifier)}&code_challenge_method=s256" in page)
        assertTrue(dark)
        assertTrue(harness.flow.state.value.isInBrowser)
    }

    @Test
    fun `coming back from the browser without signing in ends the attempt quietly`() {
        val harness = showGate()
        button("Sign in with Apple").performClick()
        assertTrue(harness.flow.state.value.isInBrowser)
        // The Custom Tab covers the app, then is closed.
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(SignInState(), harness.flow.state.value)
        assertNull(harness.verifiers.load())
        button("Sign in with Apple").assertIsDisplayed()
    }

    @Test
    fun `the browser's callback signs in with the page's verifier`() {
        val harness = showGate()
        button("Sign in with Apple").performClick()
        val verifier = harness.verifiers.load()!!
        compose.runOnUiThread { assertTrue(harness.flow.handleCallback("clearlist://auth/callback?code=the-code")) }
        compose.waitForIdle()
        assertTrue(harness.auth.isAuthenticated)
        val exchange = harness.project.sent.first { it.first.startsWith("POST /auth/v1/token") }
        assertEquals("POST /auth/v1/token?grant_type=pkce", exchange.first)
        assertTrue(exchange.second, "\"code_verifier\":\"$verifier\"" in exchange.second)
    }

    @Test
    fun `no browser to open the page says so`() {
        launchers.browserOpens = false
        showGate()
        button("Sign in with Apple").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't open the sign-in page. Install or turn on a web browser, then try again.").assertIsDisplayed()
    }

    @Test
    fun `without this build's Google client or Services ID, each button says it isn't set up and opens nothing`() {
        showGate(SignInHarness(SignInProviders()))
        button("Sign in with Google").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sign in with Google isn't set up in this build of Clearlist.").assertIsDisplayed()
        button("Sign in with Apple").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sign in with Apple isn't set up in this build of Clearlist.").assertIsDisplayed()
        assertEquals(emptyList<Any>(), launchers.googleRequests)
        assertEquals(emptyList<Any>(), launchers.pages)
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
        compose.onNodeWithText("Sign in with Apple").assertDoesNotExist()
        state = SignInState(errorMessage = "Supabase error 400: Bad ID token")
        compose.waitForIdle()
        compose.onNodeWithText("Supabase error 400: Bad ID token").assertIsDisplayed()
        compose.onNodeWithText("Signing in…").assertDoesNotExist()
        compose.onNodeWithText("Sign in with Apple").assertIsDisplayed()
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
        compose.onNodeWithText("Continue without signing in").assertDoesNotExist()
        compose.onNodeWithText("Sign in with Apple").assertIsDisplayed()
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
        button("Sign in with Apple").performClick()
        compose.runOnUiThread { harness.flow.handleCallback("clearlist://auth/callback?code=c") }
        compose.waitForIdle()
        assertTrue(harness.auth.isAuthenticated)
        assertEquals(list.toString(), harness.settings[AppSetting.OPEN_LIST_ID])
    }
}
