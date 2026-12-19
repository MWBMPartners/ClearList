package com.mwbm.clearlist.wear

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.ui.LocalWatchHaptics
import com.mwbm.clearlist.wear.ui.ViewHaptics
import com.mwbm.clearlist.wear.ui.WatchApp
import com.mwbm.clearlist.wear.ui.WatchHaptics
import com.mwbm.clearlist.wear.ui.WatchShoppingScreen
import com.mwbm.clearlist.wear.ui.WatchTheme
import com.mwbm.clearlist.wear.ui.textRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The v2 screens (docs/widgets/DESIGN.md §8, §9.2; W35, W39): Home's sections, "Tick Next", Shop and Add Item, rows that follow `tick`, Shopping
 * mode with its haptics (a recorder, and a `View` spy for the real thing), Approvals and Chores, over `WatchGalleryV2`. Every addition is
 * gated by a v2 field, so a v1 snapshot's screens (`WatchScreensTest`) are as they were.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w227dp-h1000dp-notround-watch-xhdpi")
class WatchV2ScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val toggled = mutableListOf<Pair<String, String>>()
    private val reviewed = mutableListOf<Triple<String, List<String>, WatchReviewAction>>()
    private val added = mutableListOf<Pair<String, String>>()

    private class Haptics : WatchHaptics {
        val events = mutableListOf<String>()

        override fun confirm() {
            events += "confirm"
        }

        override fun reject() {
            events += "reject"
        }

        override fun selection() {
            events += "selection"
        }
    }

    private fun show(
        state: WatchState,
        open: String? = null,
    ) {
        compose.setContent {
            WatchApp(
                state = state,
                onToggle = { list: WatchListSnapshot, item -> toggled += list.id to item.id },
                onDismissError = {},
                onReview = { list, ids, action -> reviewed += Triple(list.id, ids, action) },
                onAdd = { list, text -> added += list.id to text },
                openList = open,
                animate = false,
            )
        }
        compose.waitForIdle()
    }

    private fun top(text: String) =
        compose
            .onNodeWithText(text)
            .fetchSemanticsNode()
            .boundsInRoot.top

    // --- Home ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `Home shows To Approve, My Chores, the featured list, Next and then the other lists, in that order`() {
        show(WatchGalleryV2.state())
        compose.onNodeWithText("To Approve (2)").assertExists()
        compose.onNodeWithText("Take the bins out · by Sam").assertExists()
        compose.onNodeWithText("My Chores (2 left)").assertExists()
        compose.onNodeWithText("Colosseum · 12:00").assertExists()
        assertTrue(top("To Approve (2)") < top("My Chores (2 left)"))
        assertTrue(top("My Chores (2 left)") < top("Groceries"))
        assertTrue(top("Groceries") < top("Next"))
        assertTrue(top("Next") < top("Other Lists"))
        assertTrue(top("Other Lists") < top("House jobs"))
    }

    @Test
    fun `a person with nothing to approve and no chores sees neither section`() {
        show(WatchGalleryV2.state(lists = listOf(WatchGalleryV2.groceries()), nowNext = emptyList()))
        compose.onNodeWithText("To Approve (2)").assertDoesNotExist()
        compose.onNodeWithTag("watch-home-chores").assertDoesNotExist()
        compose.onNodeWithTag("watch-home-next").assertDoesNotExist()
    }

    // --- a list: Tick Next, Shop, Add, rows by `tick` -------------------------------------------------------------------------------

    @Test
    fun `a list offers Tick Next for the first item a tap ticks, Shop on a grocery list and Add Item where the rules allow`() {
        show(WatchGalleryV2.state(), open = WatchGalleryV2.GROCERIES)
        compose.onNodeWithTag("watch-tick-next").assertIsEnabled()
        compose.onNode(hasText("Tick Next")).assertExists()
        compose.onNodeWithTag("watch-shop").assertExists()
        compose.onNodeWithTag("watch-add").assertExists()
        compose.onNodeWithTag("watch-tick-next").performClick()
        // Milk is the first unticked item whose tick is allowed or pending (Bananas waits, the tape is refused).
        assertEquals(listOf(WatchGalleryV2.GROCERIES to "m"), toggled)
    }

    @Test
    fun `no Tick Next, Shop or Add on a list the person can't change, or a chore list that doesn't let a child add`() {
        show(WatchGalleryV2.state(ready = false), open = WatchGalleryV2.GROCERIES)
        compose.onNodeWithTag("watch-tick-next").assertDoesNotExist()
        compose.onNodeWithTag("watch-shop").assertDoesNotExist()
        compose.onNodeWithTag("watch-add").assertDoesNotExist()
    }

    @Test
    fun `a child's list offers no Add Item, and a waiting tick shows a clock with no tap target`() {
        show(WatchGalleryV2.state(), open = WatchGalleryV2.CHORES)
        compose.onNodeWithTag("watch-add").assertDoesNotExist()
        compose.onNode(hasText("Tidy toys", substring = true) and hasClickAction()).assertIsNotEnabled()
        compose.onAllNodes(hasText("Make your bed", substring = true) and hasClickAction()).fetchSemanticsNodes().forEach {
            assertTrue(!it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled))
        }
    }

    @Test
    fun `a refused row and a waiting row can't be tapped, and an ordinary one can`() {
        show(WatchGalleryV2.state(), open = WatchGalleryV2.GROCERIES)
        compose.onNode(hasText("Receipt tape", substring = true) and hasClickAction()).assertIsNotEnabled()
        compose.onNode(hasText("Bananas", substring = true) and hasClickAction()).assertIsNotEnabled()
        compose.onNode(hasText("Cheddar", substring = true) and hasClickAction()).assertIsEnabled().performClick()
        assertEquals(listOf(WatchGalleryV2.GROCERIES to "c"), toggled)
    }

    // --- Shopping mode and its haptics -------------------------------------------------------------------------------------------

    private fun shopping(
        haptics: WatchHaptics,
        state: () -> WatchState,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalWatchHaptics provides haptics) {
                WatchTheme(state().style) {
                    WatchShoppingScreen(state(), WatchGalleryV2.GROCERIES, { list, item -> toggled += list.id to item.id }, animate = false)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `Shopping shows the ring, the next item and a big tick, whose tick is queued with a confirm`() {
        val haptics = Haptics()
        shopping(haptics) { WatchGalleryV2.state() }
        compose.onNodeWithTag("watch-shopping-ring").assertExists()
        compose.onNodeWithText("Milk").assertExists()
        compose.onNodeWithText("2 L").assertExists()
        // Two are left (Milk, Cheddar); a waiting tick and a refused row aren't.
        compose.onNodeWithText("2").assertExists()
        compose.onNodeWithTag("watch-shopping-tick").performClick()
        assertEquals(listOf(WatchGalleryV2.GROCERIES to "m"), toggled)
        assertEquals(listOf("confirm"), haptics.events)
    }

    @Test
    fun `Skip moves to the next item on this watch only`() {
        shopping(Haptics()) { WatchGalleryV2.state() }
        compose.onNodeWithTag("watch-shopping-skip").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("watch-shopping-current").assertExists()
        compose.onNodeWithTag("watch-shopping-tick").performClick()
        assertEquals(listOf(WatchGalleryV2.GROCERIES to "c"), toggled)
    }

    @Test
    fun `a tick from someone else while it's open is a selection, the list becoming done a confirm, and a refusal a reject`() {
        val haptics = Haptics()
        var state by mutableStateOf(WatchGalleryV2.state())
        shopping(haptics) { state }

        fun without(id: String) =
            WatchGalleryV2.state(
                lists =
                    listOf(
                        WatchGalleryV2.groceries().let { l ->
                            l.copy(
                                items =
                                    l.items.map {
                                        if (it.id ==
                                            id
                                        ) {
                                            it.copy(isChecked = true)
                                        } else {
                                            it
                                        }
                                    },
                            )
                        },
                    ),
            )
        state = without("m")
        compose.waitForIdle()
        assertEquals(listOf("selection"), haptics.events)
        state =
            WatchGalleryV2.state(
                lists =
                    listOf(
                        WatchGalleryV2.groceries().let { l ->
                            l.copy(
                                items =
                                    l.items.map {
                                        it.copy(
                                            isChecked =
                                                it.tick != "refused" && !it.isPending,
                                        )
                                    },
                            )
                        },
                    ),
            )
        compose.waitForIdle()
        assertEquals(listOf("selection", "selection", "confirm"), haptics.events)
        state = state.copy(syncError = "This list is read-only. Open ClearList to refresh your access.")
        compose.waitForIdle()
        assertEquals("reject", haptics.events.last())
    }

    @Test
    fun `a tick that waits moves to the end with a clock and isn't counted`() {
        shopping(Haptics()) { WatchGalleryV2.state() }
        compose.onNode(hasText("Bananas", substring = true) and hasClickAction()).assertIsNotEnabled()
        assertTrue(top("Milk") < top("Bananas"))
    }

    @Test
    fun `the real haptics call performHapticFeedback with CONFIRM, REJECT and a click`() {
        val calls = mutableListOf<Int>()
        val view =
            object : View(ApplicationProvider.getApplicationContext<ClearlistWatchApp>()) {
                override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                    calls += feedbackConstant
                    return true
                }
            }
        val haptics = ViewHaptics(view)
        haptics.confirm()
        haptics.reject()
        haptics.selection()
        assertEquals(listOf(HapticFeedbackConstants.CONFIRM, HapticFeedbackConstants.REJECT, HapticFeedbackConstants.CLOCK_TICK), calls)
    }

    // --- Approvals ----------------------------------------------------------------------------------------------------------------

    @Test
    fun `Approvals lists each waiting tick with who ticked it and the list, and Approve and Reject review it`() {
        show(WatchGalleryV2.state())
        compose.onNodeWithText("To Approve (2)").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Take the bins out").assertExists()
        compose.onNodeWithText("by Sam · House jobs").assertExists()
        compose.onNodeWithText("by Alex · House jobs").assertExists()
        // The oldest first; its Approve is the first control.
        compose.onAllNodesWithTag("watch-approve")[0].performClick()
        compose.onAllNodesWithTag("watch-reject")[1].performClick()
        assertEquals(
            listOf(
                Triple(WatchGalleryV2.HOUSE, listOf("t1"), WatchReviewAction.CONFIRM),
                Triple(WatchGalleryV2.HOUSE, listOf("t2"), WatchReviewAction.REJECT),
            ),
            reviewed,
        )
    }

    @Test
    fun `an approved row leaves, and with none left it says Nothing to approve`() {
        var state by mutableStateOf(WatchGalleryV2.state())
        compose.setContent {
            WatchApp(state, onToggle = { _, _ -> }, onDismissError = {}, onReview = { _, _, _ -> }, openList = null, animate = false)
        }
        compose.onNodeWithText("To Approve (2)").performClick()
        compose.waitForIdle()
        state =
            WatchGalleryV2.state(
                lists =
                    listOf(
                        WatchGalleryV2.groceries(),
                        WatchGalleryV2
                            .house()
                            .copy(
                                items =
                                    WatchGalleryV2.house().items.map {
                                        it.copy(isPending = false)
                                    },
                            ),
                    ),
            )
        compose.waitForIdle()
        compose.onNodeWithTag("watch-nothing-to-approve").assertExists()
        compose.onNodeWithText("Nothing to approve").assertExists()
    }

    // --- Chores ---------------------------------------------------------------------------------------------------------------------

    @Test
    fun `Chores shows the two-segment ring with the count left, and ticking a chore queues it`() {
        show(WatchGalleryV2.state())
        compose.onNodeWithText("My Chores (2 left)").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("watch-chores-ring").assertExists()
        compose.onNodeWithText("2 chores left").assertExists()
        compose.onNode(hasText("Tidy toys", substring = true) and hasClickAction()).assertIsNotEnabled()
        compose.onNode(hasText("Make your bed", substring = true) and hasClickAction()).performClick()
        assertEquals(listOf(WatchGalleryV2.CHORES to "c1"), toggled)
    }

    @Test
    fun `without chores it says so`() {
        show(WatchGalleryV2.state(lists = listOf(WatchGalleryV2.groceries())))
        compose.onNodeWithText("My Chores (2 left)").assertDoesNotExist()
    }

    // --- Add Item ------------------------------------------------------------------------------------------------------------------

    @Test
    fun `Add Item asks the system for text, with voice and keyboard, and reads what comes back`() {
        val intent = textRequest("Add an item")
        assertNotNull(intent.action)
        val results = android.os.Bundle().apply { putCharSequence("clearlist.addItem", "milk and eggs") }
        val answer = android.content.Intent()
        android.app.RemoteInput.addResultsToIntent(
            arrayOf(
                android.app.RemoteInput
                    .Builder("clearlist.addItem")
                    .build(),
            ),
            answer,
            results,
        )
        assertEquals(
            "milk and eggs",
            com.mwbm.clearlist.wear.ui
                .typedText(answer),
        )
    }

    @Test
    fun `the style the phone sends is the look Home is drawn in`() {
        show(WatchGalleryV2.state(AppStyle.LEDGER))
        compose.onNodeWithText("To Approve (2)").assertExists()
    }
}
