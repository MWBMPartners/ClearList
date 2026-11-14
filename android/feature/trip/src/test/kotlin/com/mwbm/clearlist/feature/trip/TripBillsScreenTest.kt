package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.feature.listdetail.BillListName
import com.mwbm.clearlist.feature.listdetail.BillPick
import com.mwbm.clearlist.feature.listdetail.ListBills
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID

/**
 * Bills and alerts on the trip's screens (seams review S1, S2), as a tap reaches them: ports of iOS TripBillUITests
 * (ClearlistUITests/TripBillUITests.swift, same names) over [TripHarness] and fake bill screens, plus the menu entries, the pick
 * banner, a bill alert's routing and the mute (`trip-mute`, `trip-toast`; ViewsTripRootView.swift).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class TripBillsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val harness = TripHarness()
    private val london get() = harness.lists.first { it.name == TripSeed.LONDON_NAME }
    private val paris get() = harness.lists.first { it.name == TripSeed.PARIS_NAME }

    // What the app's stores would hold, and what the screens were told.
    private var held by mutableStateOf<List<BillSnapshot>>(emptyList())
    private var pick by mutableStateOf<BillPick?>(null)
    private var alertsMuted by mutableStateOf(false)
    private var muteResult by mutableStateOf<TripMuteResult?>(null)
    private var canScan by mutableStateOf(true)
    private val calls = mutableListOf<String>()
    private val scopesAsked = mutableListOf<Pair<UUID, List<String>>>()
    private val requested = MutableSharedFlow<RequestedBill>(extraBufferCapacity = 4)

    private fun bill(
        merchant: String,
        listId: UUID,
    ): BillSnapshot {
        val line = BillSnapshot.Line(UUID.randomUUID(), "Suppli", 2, totalMinor = 900, position = 0)
        val me = BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Me, position = 0)
        return BillSnapshot(
            id = UUID.randomUUID(),
            listId = listId,
            merchant = merchant,
            createdAt = Instant.parse("2026-11-12T08:00:00Z"),
            lines = listOf(line),
            participants = listOf(me),
            claims = listOf(BillMath.Claim(line.id, me.id, BillMath.PARTS_PER_UNIT)),
        )
    }

    /** The view model's bills ([TripViewModel.bills]'s rules, over [held]). */
    private fun billsState(): TripBillsState {
        val lists = harness.lists
        val root = harness.root
        val access = TripAccess(root.isSharedRemotely, root.shareRole?.raw)
        val byList = lists.associate { list -> list.id to held.filter { it.listId == list.id } }
        val has = { id: UUID -> byList[id].orEmpty() }
        return TripBillsState(
            lists.associate { node ->
                val scope = TripBills.scope(node, lists)
                node.id to
                    ListBills(
                        TripBills.count(scope, has),
                        offersScan = canScan && TripBills.showsScan(node, access, false, sharedCanCreate = true),
                        pick = pick.takeIf { node.isSharedRemotely },
                    )
            },
            byList,
        )
    }

    private fun show(shared: Boolean = false) {
        if (shared) harness.lists = harness.lists.map { it.copy(isSharedRemotely = true, shareRole = ShareRole.OWNER) }
        val actions =
            TripActions(
                setAlertsMuted = { calls += "mute $it" },
                dismissMuteResult = {
                    calls += "toast gone"
                    muteResult = null
                },
                dismissBillPick = { calls += "dismiss $it" },
                billsShown = { calls += "shown $it" },
            )
        compose.setContent {
            TripFrame {
                TripScreen(
                    harness.state,
                    actions,
                    onBack = {},
                    billsUi = TripBillsUi(billsState(), alertsMuted, muteResult),
                    requestedBills = requested,
                    billSlots =
                        TripBillSlots(
                            scanner = { listId, _, onSaved, onDismiss ->
                                BasicText(
                                    "Enter Bill Manually",
                                    Modifier
                                        .testTag("scanner-bill-manual")
                                        .clickable {
                                            val saved = bill("Trattoria", listId)
                                            held = held + saved
                                            onSaved(saved.id)
                                            onDismiss()
                                        },
                                )
                            },
                            bills = { listId, _, lists, onDismiss ->
                                scopesAsked += listId to lists.map { it.name }
                                BillsSheetStandIn(lists, onDismiss)
                            },
                            bill = { billId, listId, _, onDismiss ->
                                calls += "claim $billId on $listId"
                                BasicText("Suppli", Modifier.testTag("bill-line-Suppli"))
                                BasicText("Done", Modifier.testTag("bill-done").clickable(onClick = onDismiss))
                            },
                        ),
                )
            }
        }
    }

    /** The Bills sheet's rows by list, as [TripBills.sections] sections them (the real sheet is `:feature:bills`' BillsSheet). */
    @androidx.compose.runtime.Composable
    private fun BillsSheetStandIn(
        lists: List<BillListName>,
        onDismiss: () -> Unit,
    ) {
        val scope = lists.map { l -> harness.lists.first { it.id == l.id } }
        val sections = TripBills.sections(scope) { id -> held.filter { it.listId == id } }
        Column {
            for (section in sections) {
                if (scope.size > 1) BasicText(section.list.name, Modifier.testTag("section-${section.list.name}"))
                for (row in section.bills) {
                    BasicText(row.merchant.orEmpty(), Modifier.testTag("bill-row-${row.merchant}").clickable { calls += "open ${row.id}" })
                }
            }
            BasicText("Done", Modifier.testTag("bills-done").clickable(onClick = onDismiss))
        }
    }

    private fun tag(id: String) = compose.onNodeWithTag(id)

    private fun label(id: String): String =
        compose
            .onNodeWithTag(id)
            .fetchSemanticsNode()
            .config
            .let { config ->
                config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                    ?: config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull().orEmpty()
            }

    private fun more() = tag("trip-more").performClick()

    private fun openLondon() {
        tag("stop-card-${london.id.toString().lowercase()}").performClick()
        tag("stop-agenda").assertExists()
    }

    /** The trip's menu has Scan Bill and, while the trip has no bills, no Bills entry. */
    @Test
    fun testTheTripsMenuOffersScanBillAndNoBillsYet() {
        show()
        more()
        tag("list-scan-bill").assertIsDisplayed()
        compose.onAllNodesWithTag("list-bills").assertCountEquals(0)
    }

    /**
     * New List ▸ Trip, Add Stop, then the stop's More ▸ Scan Bill ▸ Enter Bill Manually: the stop's Bills (1) lists it, and so does
     * the trip's, under the stop's name.
     */
    @Test
    fun testABillAddedOnAStopShowsUnderTheTrip() {
        show()
        openLondon()
        // The stop's menu scans onto the stop.
        more()
        tag("list-scan-bill").assertIsDisplayed()
        compose.onAllNodesWithTag("list-bills").assertCountEquals(0)
        tag("list-scan-bill").performClick()
        tag("scanner-bill-manual").performClick()
        compose.waitForIdle()
        assertEquals("The bill is the stop's", london.id, held.single().listId)
        tag("bill-line-Suppli").assertExists() // the claim screen opens on the saved bill
        tag("bill-done").performClick()
        // The stop's Bills (1).
        more()
        assertEquals("Bills (1)", label("list-bills"))
        tag("list-bills").performClick()
        tag("bill-row-Trattoria").assertExists()
        assertEquals(listOf(london.id to listOf("London")), scopesAsked.takeLast(1))
        tag("bills-done").performClick()
        tag("stop-agenda").assertExists()
        // Back to the trip: its Bills (1) lists the stop's bill under the stop's name.
        tag("trip-back").performClick()
        tag("trip-overview").assertExists()
        more()
        assertEquals("Bills (1)", label("list-bills"))
        tag("list-bills").performClick()
        tag("section-London").assertExists()
        tag("bill-row-Trattoria").assertExists()
        assertEquals(harness.root.id, scopesAsked.last().first)
        assertEquals(listOf(harness.root.name, "London", "Paris"), scopesAsked.last().second)
        tag("bill-row-Trattoria").performClick()
        assertTrue(calls.any { it.startsWith("open ${held.single().id}") })
    }

    /** A list with a bill, made a trip: the trip's More menu still has Bills (1), which lists the bill. */
    @Test
    fun testMakeThisATripKeepsTheListsBill() {
        val made = TripHarness(TripGallery.emptyTrip(), withWeather = false)
        val root = made.lists.single()
        held = listOf(bill("Dishoom", root.id))
        compose.setContent {
            TripFrame {
                TripScreen(
                    made.state,
                    TripActions(),
                    onBack = {},
                    billsUi =
                        TripBillsUi(
                            TripBillsState(
                                mapOf(root.id to ListBills(count = 1, offersScan = true)),
                                mapOf(root.id to held),
                            ),
                        ),
                    billSlots =
                        TripBillSlots(bills = { _, _, lists, onDismiss ->
                            Column {
                                BasicText("Dishoom", Modifier.testTag("bill-row-Dishoom"))
                                BasicText("${lists.size}", Modifier.testTag("lists-asked"))
                                BasicText("Done", Modifier.clickable(onClick = onDismiss))
                            }
                        }),
                )
            }
        }
        tag("trip-empty").assertExists()
        more()
        assertEquals("Bills (1)", label("list-bills"))
        tag("list-bills").performClick()
        tag("bill-row-Dishoom").assertExists()
        assertEquals("1", label("lists-asked"))
    }

    @Test
    fun `a node with sub-stops asks for every list of its scope, a leaf for its own`() {
        show()
        held = listOf(bill("Trattoria", london.id), bill("Louvre café", paris.id))
        more()
        assertEquals("Bills (2)", label("list-bills"))
        tag("list-bills").performClick()
        compose.waitForIdle()
        tag("section-London").assertExists()
        tag("section-Paris").assertExists()
        // The sections follow the scope's order and have only lists with bills.
        assertEquals(
            listOf("London", "Paris"),
            TripBills
                .sections(TripBills.scope(harness.root, harness.lists)) { id -> held.filter { it.listId == id } }
                .map { it.list.name },
        )
    }

    @Test
    fun `scan bill is left out where nobody can start a bill`() {
        canScan = false
        show()
        more()
        compose.onAllNodesWithTag("list-scan-bill").assertCountEquals(0)
    }

    @Test
    fun `each node's screen pulls its bills when it appears`() {
        show()
        compose.waitForIdle()
        assertEquals(listOf("shown ${harness.root.id}"), calls)
        openLondon()
        compose.waitForIdle()
        assertTrue("shown ${london.id}" in calls)
    }

    @Test
    fun `the pick banner shows over the trip and its stops, and Pick and Dismiss act on the bill`() {
        pick = BillPick(UUID.fromString("00000000-0000-4000-8000-000000000099"), "Dishoom")
        held = listOf(bill("Dishoom", london.id))
        show(shared = true)
        tag("bill-pick-banner").assertIsDisplayed()
        compose.onNode(hasText("Pick what you had at Dishoom")).assertIsDisplayed()
        compose.onNode(hasText("Pick")).performClick()
        compose.waitForIdle()
        assertTrue("$calls", calls.any { it.startsWith("claim ${pick!!.id}") })
        tag("bill-done").performClick()
        compose
            .onNode(
                androidx.compose.ui.test
                    .hasContentDescription("Dismiss"),
            ).performClick()
        assertTrue("dismiss ${pick!!.id}" in calls)
        // A stop's screen has it too.
        openLondon()
        tag("bill-pick-banner").assertExists()
    }

    @Test
    fun `no pick banner on a personal trip or without a bill to pick`() {
        show()
        compose.onAllNodesWithTag("bill-pick-banner").assertCountEquals(0)
    }

    @Test
    fun `mute and unmute alerts are on a shared trip's menu only`() {
        show()
        more()
        compose.onAllNodesWithTag("trip-mute").assertCountEquals(0)
    }

    @Test
    fun `mute alerts asks to mute, and reads unmute once muted`() {
        show(shared = true)
        more()
        assertEquals("Mute Alerts", label("trip-mute"))
        tag("trip-mute").performClick()
        assertEquals(listOf("mute true"), calls.filter { it.startsWith("mute") })
        alertsMuted = true
        compose.waitForIdle()
        more()
        assertEquals("Unmute Alerts", label("trip-mute"))
        tag("trip-mute").performClick()
        assertEquals(listOf("mute true", "mute false"), calls.filter { it.startsWith("mute") })
    }

    @Test
    fun `the mute's answers are toasted for two and a half seconds`() {
        show(shared = true)
        compose.mainClock.autoAdvance = false
        for ((result, words) in listOf(
            TripMuteResult.MUTED to "Alerts muted for this trip",
            TripMuteResult.ALERTS_ON to "Alerts back on for this trip",
            TripMuteResult.FAILED to "Couldn't change alerts. Check your connection.",
        )) {
            compose.runOnUiThread {
                muteResult = result
                androidx.compose.runtime.snapshots.Snapshot
                    .sendApplyNotifications()
            }
            compose.mainClock.advanceTimeBy(100)
            assertEquals(words, label("trip-toast"))
            compose.mainClock.advanceTimeBy(2_300)
            tag("trip-toast").assertExists()
            compose.mainClock.advanceTimeBy(300)
            assertTrue("toast gone", calls.last() == "toast gone")
            compose.onAllNodesWithTag("trip-toast").assertCountEquals(0)
        }
    }

    /** A bill alert for a bill on the trip's own list opens its claim screen here. */
    @Test
    fun `a bill alert on the shown node opens its claim screen`() {
        show(shared = true)
        val saved = bill("Dishoom", harness.root.id)
        held = listOf(saved)
        requested.tryEmit(RequestedBill(harness.root.id, saved.id))
        compose.waitForIdle()
        tag("bill-line-Suppli").assertExists()
        assertTrue("claim ${saved.id} on ${harness.root.id}" in calls)
        tag("trip-overview").assertExists()
    }

    /** A bill alert for a stop's bill, with the trip's overview shown, goes to the stop and opens it there. */
    @Test
    fun `a bill alert on another node goes to that node then opens`() {
        show(shared = true)
        val saved = bill("Trattoria", london.id)
        held = listOf(saved)
        requested.tryEmit(RequestedBill(london.id, saved.id))
        compose.waitForIdle()
        tag("stop-agenda").assertExists()
        tag("bill-line-Suppli").assertExists()
        assertTrue("claim ${saved.id} on ${london.id}" in calls)
    }

    /** From a stop's Day screen, an alert for that stop's bill comes back to the stop and opens there. */
    @Test
    fun `a bill alert from a day screen returns to its stop`() {
        show(shared = true)
        openLondon()
        compose.onNodeWithTag("day-open-${TripGallery.day(0)}").performClick()
        tag("trip-day").assertExists()
        val saved = bill("Trattoria", london.id)
        held = listOf(saved)
        requested.tryEmit(RequestedBill(london.id, saved.id))
        compose.waitForIdle()
        tag("stop-agenda").assertExists()
        tag("bill-line-Suppli").assertExists()
    }

    /** The alert's route is the rules': a stop's is pushed, a list outside the trip is left alone. */
    @Test
    fun `a bill of a list outside the trip is left for another screen`() {
        show(shared = true)
        requested.tryEmit(RequestedBill(UUID.randomUUID(), UUID.randomUUID()))
        compose.waitForIdle()
        tag("trip-overview").assertExists()
        compose.onAllNodesWithTag("bill-line-Suppli").assertCountEquals(0)
        val outside = ClearList(name = "Elsewhere")
        assertEquals(TripBills.AlertRoute.Ignore, TripBills.alertRoute(outside.id, harness.root, harness.lists))
    }
}
