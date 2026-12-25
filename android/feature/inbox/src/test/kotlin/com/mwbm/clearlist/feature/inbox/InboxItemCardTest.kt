package com.mwbm.clearlist.feature.inbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxChoiceProblem
import com.mwbm.clearlist.core.data.inbox.InboxDetailTarget
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxSaveModel
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/** Reviewing `item.save` and `item.set_details` (API_CONTRACT §19): nothing is saved or replaced without a tap. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class InboxItemCardTest {
    private companion object {
        const val MADE = "3f1e2d4c-0000-4000-8000-000000000001"
    }

    @get:Rule
    val compose = createComposeRule()

    private val chosen = mutableListOf<Pair<Destination, JsonElement?>>()
    private val item = UUID.randomUUID()
    private val list = UUID.randomUUID().toString()
    private val actionId = UUID.randomUUID().toString()

    private val made = mutableListOf<String>()
    private var outcome: InboxChoiceOutcome = InboxChoiceOutcome.Done()

    private fun show(
        kind: String,
        payload: String,
        target: InboxDetailTarget? = null,
        newList: String? = null,
    ) {
        val host =
            object : InboxHost by FakeInboxHost() {
                override suspend fun saveModel(action: InboxActionRow) =
                    InboxSaveModel(
                        listOf(DestinationContainer(id = list, name = "Ideas", kind = "list")) +
                            made.map { DestinationContainer(id = MADE, name = it, kind = "list") },
                        emptyList(),
                        newList = newList.takeIf { made.isEmpty() },
                    )

                override suspend fun makeList(
                    name: String,
                    grocery: Boolean,
                ): String {
                    made += name
                    return MADE
                }

                override suspend fun detailTarget(item: java.util.UUID) = target

                override suspend fun choose(
                    action: InboxActionRow,
                    destination: Destination,
                    inGroup: UUID?,
                    payload: JsonElement?,
                ): InboxChoiceOutcome {
                    chosen += destination to payload
                    return outcome
                }
            }
        val action =
            InboxActionRow(
                id = actionId,
                importId = "i",
                kind = kind,
                payload = Json.parseToJsonElement(payload),
                state = "proposed",
                version = 1,
            )
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.COMPACT, darkMode = false) {
                InboxItemCard(action, InboxRow(id = "i"), host, RowUi(), canChoose = true, finish = {}, onDismiss = {}, onUndo = {})
            }
        }
    }

    @Test
    fun `something nobody could name says so, and is saved only once named and placed`() {
        show("item.save", """{"new_ids":{"item":"$item"},"facts":{"v":1}}""")
        compose.onNodeWithText("Not sure what this is").assertIsDisplayed()
        compose.onNodeWithTag(InboxItemTags.placeTag(list)).performClick()
        compose.waitForIdle()
        assertEquals(0, chosen.size)
        compose.onNodeWithTag(InboxItemTags.NAME).performTextInput("Blue bowl")
        compose.onNodeWithTag(InboxItemTags.placeTag(list)).performClick()
        compose.waitForIdle()
        val (destination, payload) = chosen.single()
        assertEquals(Destination(false, "list", list), destination)
        assertEquals("Blue bowl", (payload as JsonObject).getValue("title").jsonPrimitive.content)
    }

    @Test
    fun `a list to make is suggested, made on one tap and used again after a failure`() {
        outcome = InboxChoiceOutcome.Refused(InboxChoiceProblem.Unavailable)
        show("item.save", """{"title":"Blue bowl","new_ids":{"item":"$item"},"facts":{"v":1}}""", newList = "Pottery")
        val id = actionId
        compose
            .onNodeWithTag(
                inboxSuggestionTag(id),
            ).assertTextContains("New list “Pottery”")
            .assertTextContains("None of your lists fit this.")
        compose.onNodeWithTag(InboxItemTags.placeTag(list)).assertDoesNotExist()
        assertEquals(emptyList<String>(), made)
        compose.onNodeWithTag(inboxSaveToTag(id)).assertTextContains("Make New List").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(inboxSuggestionTag(id)).assertTextContains("Your choice").assertTextContains("Pottery")
        compose.onNodeWithTag(inboxSaveToTag(id)).assertTextContains("Save").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Pottery"), made)
        assertEquals(List(2) { Destination(false, "list", MADE) }, chosen.map { it.first })
    }

    @Test
    fun `with nothing suggested and no words, a new list is offered beside the places`() {
        show("item.save", """{"title":"Blue bowl","new_ids":{"item":"$item"},"facts":{"v":1}}""")
        compose.onNodeWithTag(inboxNewListTag(actionId)).performClick()
        compose.onNodeWithTag(INBOX_PICKER_NEW_LIST_TAG).assertIsSelected()
        compose.onNodeWithTag(INBOX_PICKER_LIST_NAME_TAG).performTextInput("Pottery")
        compose.onNodeWithTag(INBOX_PICKER_SAVE_TAG).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Pottery"), made)
        assertEquals(Destination(false, "list", MADE), chosen.single().first)
    }

    @Test
    fun `a value the person set is shown beside the new one and stays unless picked`() {
        val old = """{"id":"f1","label":"Price","kind":"money","minor":2450,"currency":"GBP","basis":"you"}"""
        show(
            "item.set_details",
            """{"new_ids":{},"target":{"item":"$item","checked":true},"parts":[
            {"part":"fields","new":{"id":"f1","label":"Price","kind":"money","minor":2650,"currency":"GBP","basis":"printed"},"old":$old},
            {"part":"summary","new":"Matt sage tile","old":null}]}""",
            InboxDetailTarget("Tile", """{"v":1,"fields":[$old]}""", editable = true),
        )
        compose.onNodeWithText("New: £26.50").assertExists()
        compose.onNodeWithText("Now: £24.50", substring = true).assertExists()
        compose.onNodeWithTag(InboxItemTags.part("fields")).assertIsOff()
        compose.onNodeWithTag(InboxItemTags.part("summary")).assertIsOn()
        compose.onNodeWithTag(InboxItemTags.ACCEPT).performClick()
        compose.waitForIdle()
        val (destination, payload) = chosen.single()
        assertEquals(Destination(false, "item", item.toString()), destination)
        val parts = (payload as JsonObject).getValue("parts").jsonArray.map { it.jsonObject }
        assertEquals(listOf("summary"), parts.map { it.getValue("part").jsonPrimitive.content })
        assertEquals(true, "old" in parts.single())
    }
}
