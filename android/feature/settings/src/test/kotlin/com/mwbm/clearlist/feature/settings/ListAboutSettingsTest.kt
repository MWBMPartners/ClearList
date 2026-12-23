package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.AiList
import com.mwbm.clearlist.core.data.inbox.ListAboutState
import com.mwbm.clearlist.core.data.inbox.ListsAbout
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.featureslogic.ListLock
import com.mwbm.clearlist.core.featureslogic.ListLockReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Let the AI See My Lists" as a tap meets it (iOS ViewsListAbout.swift): when it is offered, its states, and removing words. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ListAboutSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private val actions = InboxSettingsActions(setAbout = { calls += "about:$it" }, readAgain = { calls += "again" })
    private val v2 = InboxSettingsSamples.on.copy(choices = true)
    private val on = ListAboutState(isOn = true, isAvailable = true, read = 2)

    private fun show(state: InboxSettingsState) =
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            Column(Modifier.verticalScroll(rememberScrollState())) { FormSections(listOf(inboxSettingsSection(state, actions, {}, {}))) }
        }

    private fun present(id: String) = compose.onAllNodesWithTag(id).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `it is not there in V1, nor where the server doesn't offer it`() {
        show(InboxSettingsSamples.on.copy(about = on))
        assertTrue(!present("lists-about"))
    }

    @Test
    fun `it is not there until the server says it is`() {
        show(v2)
        assertTrue(!present("lists-about"))
    }

    @Test
    fun `off, it says so and a tap asks`() {
        show(v2.copy(about = ListAboutState(isAvailable = true)))
        compose
            .onNodeWithTag(
                "lists-about-note",
            ).assertTextEquals("Off by default. Turn it on so ClearList can suggest the right list for what you capture.")
        compose.onNodeWithTag("lists-about").performScrollTo().performClick()
        assertEquals(listOf("about:true"), calls)
        assertTrue(!present("lists-about-again"))
    }

    @Test
    fun `offline and off, it can't be turned on`() {
        show(v2.copy(about = ListAboutState(stopped = "offline")))
        compose.onNodeWithTag("lists-about").assertIsNotEnabled()
    }

    @Test
    fun `stopped, it says why and offers to try again`() {
        show(v2.copy(about = on.copy(stopped = "paused", waiting = 3)))
        compose.onNodeWithTag("lists-about-note").assertTextEquals(
            "On. The AI can see 0 lists. 0 are private. AI reading is paused. ClearList tries again another day.",
        )
        compose.onNodeWithTag("lists-about-again").performScrollTo().performClick()
        compose.onNodeWithTag("lists-about").performScrollTo().performClick()
        assertEquals(listOf("again", "about:false"), calls)
    }

    @Test
    fun `agreed and not yet Done, it says so and leads to the choosing`() {
        show(v2.copy(about = on.copy(isReviewDue = true)))
        compose.onNodeWithTag("lists-about-note").assertTextEquals("On. Nothing is shared until you tap Done.")
        compose.onNodeWithTag("lists-review-row").assertExists()
        assertTrue(!present("lists-private-link") && !present("lists-about-again"))
    }

    @Test
    fun `it can be turned off where smart filing is off`() {
        val lists = listOf(AiList("a", "Owls", ListLock(false, null)), AiList("b", "Health", ListLock(true, ListLockReason.SENSITIVE)))
        show(InboxSettingsSamples.off.copy(choices = true, about = on.copy(lists = lists)))
        compose.onNodeWithTag("lists-about-note").assertTextEquals("On. The AI can see 1 list. 1 is private.")
        compose.onNodeWithTag("lists-about").performScrollTo().performClick()
        assertEquals(listOf("about:false"), calls)
    }

    @Test
    fun `unlocking one that looks sensitive asks first`() {
        val set = mutableListOf<Pair<String, Boolean>>()
        val lists = listOf(AiList("b", "Health", ListLock(true, ListLockReason.SENSITIVE), ListLockReason.SENSITIVE))
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            PrivateListsContent(lists, { id, locked -> set += id to locked }, {})
        }
        compose.onNodeWithTag("lists-private-b").performClick()
        assertTrue(set.isEmpty())
        compose.onNodeWithTag("list-unlock-confirm").performClick()
        assertEquals(listOf("b" to false), set)
    }

    @Test
    fun `words go one by one, by list and all together`() {
        val lists = listOf("a", "b").associateWith { ListsAbout.Entry(it, listOf("owls", "tiles")) }
        var about = ListsAbout(lists)
        val state = FilingState(about = lists.map { (id, entry) -> AboutWords(id, "List $id", entry.words) }.take(1))
        val filing = FilingActions(changeAbout = { about = it(about) })
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            Column(Modifier.verticalScroll(rememberScrollState())) { FormSections(filingSections(state, filing)) }
        }
        compose.onNodeWithText("What Your Lists Are For").assertExists()
        compose.onNodeWithContentDescription("Remove “owls”").performScrollTo().performClick()
        assertEquals(listOf("tiles"), about.lists.getValue("a").words)
        compose.onNodeWithTag("lists-about-remove-a").performScrollTo().performClick()
        assertEquals(listOf(0, 2), about.lists.values.map { it.words.size })
        compose.onNodeWithTag("lists-about-remove-all").performScrollTo().performClick()
        assertTrue(about.lists.values.all { it.words.isEmpty() && it.isRemoved })
    }
}
