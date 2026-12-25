package com.mwbm.clearlist.feature.inbox

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.FilingOffer
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * "Always Do This" and "Filed by your rule" on the sheet's rows (iOS `InboxRowView`, ViewsInboxRow.swift; S2-02): the button only on a
 * confirmed item no rule decided, the rule's own explanation in its place once it is made, a plain sentence when it can't be, and the
 * note naming the rule that filed (or only held back) an item.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxRulesSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val applied: InboxActionRow = InboxSamples.organised.actions.first()
    private val id = applied.id.lowercase()

    private fun rule(vararg pairs: Pair<String, JsonPrimitive>) = JsonObject(mapOf("rule" to JsonObject(pairs.toMap())))

    private fun show(
        action: InboxActionRow,
        host: InboxHost,
        state: (InboxStoreState) -> InboxStoreState = { it },
    ) {
        val row: InboxRow = InboxSamples.organised.copy(actions = listOf(action))
        compose.setContentForCapture {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                    Box(Modifier.fillMaxSize()) {
                        val sheet = rememberClearlistSheetState(InboxDetents, SheetDetent.Large)
                        InboxSheet(state(InboxSamples.state(row)), host, InboxOpeners(), onDismiss = {}, sheetState = sheet)
                    }
                }
            }
        }
    }

    private fun present(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `always do this is offered on a confirmed item and makes the rule the server explains`() {
        val host = FakeInboxHost(supportsRules = true)
        show(applied, host)
        compose.onNodeWithTag(inboxRulesAlwaysTag(id)).performClick()
        compose.waitForIdle()
        assertEquals(listOf(applied.id), host.alwaysAsked)
        compose.onNodeWithTag(inboxRulesSavedTag(id)).assertExists()
        assertTrue("the button goes once the rule is made", !present(inboxRulesAlwaysTag(id)))
    }

    @Test
    fun `a rule that cannot be made says so in a plain sentence and keeps the button`() {
        val host = FakeInboxHost(supportsRules = true, always = InboxAlwaysOutcome.Failed("ClearList can't make a rule from this item."))
        show(applied, host)
        compose.onNodeWithTag(inboxRulesAlwaysTag(id)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(inboxNoteTag(applied.importId.lowercase())).assertExists()
        assertTrue(present(inboxRulesAlwaysTag(id)) && !present(inboxRulesSavedTag(id)))
    }

    @Test
    fun `always do this is not offered where a rule already decided, nor without a host that makes rules`() {
        show(
            applied.copy(match = rule("applied" to JsonPrimitive(true), "explanation" to JsonPrimitive("x"))),
            FakeInboxHost(supportsRules = true),
        )
        assertTrue(!present(inboxRulesAlwaysTag(id)))
    }

    /** V2 asks by itself, once the person's own filing has shown what to ask. */
    @Test
    fun `always do this is not offered where ClearList can choose`() {
        show(applied, FakeInboxHost(supportsRules = true)) { it.copy(canChoose = true) }
        assertTrue(!present(inboxRulesAlwaysTag(id)))
    }

    @Test
    fun `the offer is answered once and says what it did`() {
        val answers = mutableListOf<Boolean>()
        val host =
            object : InboxHost by FakeInboxHost() {
                override suspend fun answerOffer(
                    offer: FilingOffer,
                    yes: Boolean,
                ) {
                    answers += yes
                }
            }
        show(applied, host) { it.copy(canChoose = true, offer = InboxSamples.offer) }
        compose
            .onNodeWithTag(
                "filing-offer",
            ).assert(hasText("The last 5 went to Summer. ClearList can put the next ones there without asking."))
        compose.onNodeWithTag("filing-offer-yes").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(listOf(true), answers)
        compose.onNodeWithContentDescription("ClearList files these by itself now").assertExists()
    }

    @Test
    fun `a screenshots host leaves the button out`() {
        show(applied, FakeInboxHost())
        assertTrue(!present(inboxRulesAlwaysTag(id)))
    }

    @Test
    fun `a row filed by a rule says so`() {
        show(
            applied.copy(
                match =
                    rule(
                        "automated" to JsonPrimitive(true),
                        "applied" to JsonPrimitive(true),
                        "explanation" to JsonPrimitive("Always file links from example.com."),
                    ),
            ),
            FakeInboxHost(supportsRules = true),
        )
        compose.onNodeWithTag(inboxRulesNoteTag(id)).assertExists()
        compose.onNodeWithTag(inboxRulesNoteTag(id)).assert(hasText("Filed by your rule: Always file links from example.com."))
    }
}
