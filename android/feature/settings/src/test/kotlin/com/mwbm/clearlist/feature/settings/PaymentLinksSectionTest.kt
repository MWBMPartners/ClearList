package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings ▸ Payments (iOS `PaymentLinksSection`, ViewsPaymentLinksSection.swift; holiday plan M8, docs/plans/designs/M8-balances.md
 * §9.8, T8 review finding 8): one row per provider with its address in front, the rule it broke under the field and read with it,
 * a note when the server has no payment links, and a save on leaving the field.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class PaymentLinksSectionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(PaymentLinksState(texts = mapOf(PaymentProvider.MONZO to "sam-smith")))

    private fun show() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    FormSections(
                        listOf(
                            paymentLinksSection(
                                state,
                                { provider, text ->
                                    calls += "edit ${provider.raw} $text"
                                    state = state.copy(texts = state.texts + (provider to text), errors = state.errors - provider)
                                },
                                { calls += "commit ${it.raw}" },
                            ),
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun `payments lists the three providers with their addresses and iOS's footer`() {
        show()
        compose.onNode(hasText("Payments") and isHeading()).assertIsDisplayed()
        for (provider in PaymentProvider.entries) {
            compose.onNodeWithText(provider.displayName).assertExists()
            compose.onNodeWithText(provider.domain + "/").assertExists()
            compose.onNodeWithTag("payments-${provider.raw}").assertExists()
        }
        compose.onNodeWithText("sam-smith").assertExists()
        compose
            .onNodeWithText(
                "Add your own payment links so people on your shared lists can pay you back. Only people you share a list with can see " +
                    "them. ClearList never handles the money.",
            ).performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `typing edits the field and leaving it saves`() {
        show()
        compose.onNodeWithTag("payments-paypal").performTextInput("samsmith")
        compose.onNodeWithTag("payments-revolut").performClick()
        compose.waitForIdle()
        assertEquals(listOf("edit paypal samsmith", "commit paypal"), calls.take(2))
    }

    /** T8 review finding 8: the broken rule is also the field's hint (TalkBack's state description). */
    @Test
    fun `a broken rule shows under the field and is read with it`() {
        state = state.copy(errors = mapOf(PaymentProvider.MONZO to "Use 2 to 40 letters, numbers or hyphens."))
        show()
        compose.onNodeWithTag("payments-error-monzo").assertIsDisplayed()
        compose.onNodeWithText("Use 2 to 40 letters, numbers or hyphens.").assertIsDisplayed()
        val config = compose.onNodeWithTag("payments-monzo").fetchSemanticsNode().config
        assertEquals("Monzo", config.getOrNull(SemanticsProperties.ContentDescription)?.single())
        assertEquals("Use 2 to 40 letters, numbers or hyphens.", config.getOrNull(SemanticsProperties.StateDescription))
        assertTrue(
            compose
                .onNodeWithTag("payments-paypal")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.StateDescription) == null,
        )
    }

    @Test
    fun `a server without payment links says so and its fields are off`() {
        state = state.copy(unavailable = true)
        show()
        compose.onNodeWithTag("payments-unavailable").assertIsDisplayed()
        compose.onNodeWithText("Payment links aren't available yet.").assertIsDisplayed()
        compose.onNodeWithTag("payments-monzo").assertIsNotEnabled()
    }

    @Test
    fun `a failed save says so in the warning colour`() {
        state = state.copy(failed = true)
        show()
        compose.onNodeWithTag("payments-save-failed").assertIsDisplayed()
        compose.onNodeWithText("Couldn't save your payment link. Try again.").assertIsDisplayed()
    }
}
