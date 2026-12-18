package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.InboxReconcileReport
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import kotlinx.serialization.json.JsonElement
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * The Stage 2 rows of the Smart Inbox sheet, light, dark and right to left (src/test/screenshots/inbox/<state>-<mode>.png): an
 * update with a kept edit, a cancellation and a refund (each asks its question), an expense and a split of one bill as one choice,
 * and the which-list question for shopping items. There is no iOS capture to lay beside them (B1), so these are the Android
 * reference; `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxReconcileScreenshotTest(
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val dark get() = mode == "dark"
    private val rtl get() = mode == "rtl"

    private fun id(n: Int) = InboxSamples.id(n)

    private fun action(
        n: Int,
        kind: String,
        payload: JsonElement,
        state: String,
    ) = InboxActionRow(
        id = id(n),
        importId = id(n + 1000),
        ordinal = 0,
        kind = kind,
        payload = payload,
        state = state,
        version = 1,
        accountScope = "alice",
    )

    private fun row(
        n: Int,
        title: String,
        status: InboxStatus,
        vararg actions: InboxActionRow,
    ) = InboxRow(
        id = id(1000 + n),
        importId = id(1000 + n),
        kind = "text",
        channel = "ios_share",
        serverStatus = "needs_review",
        status = status,
        title = title,
        capturedAt = "2026-12-18T09:25:00Z",
        actions = actions.toList(),
    )

    private val flightId = id(301)
    private val hotelId = id(302)
    private val names = mapOf(flightId to "BA 501 to Lisbon", hotelId to "Hotel Avenida")

    private fun shoot(
        name: String,
        vararg rows: InboxRow,
        host: InboxHost,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
                CompositionLocalProvider(
                    LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp),
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        val sheet = rememberClearlistSheetState(InboxDetents, SheetDetent.Large)
                        InboxSheet(InboxSamples.state(*rows), host, InboxOpeners(), onDismiss = {}, sheetState = sheet)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/inbox/$name-$mode.png")
    }

    private class Host(
        private val base: FakeInboxHost = FakeInboxHost(),
        private val names: Map<String, String> = emptyMap(),
        private val reports: Map<String, InboxReconcileReport> = emptyMap(),
        private val lists: Map<String, List<InboxListOption>> = emptyMap(),
    ) : InboxHost by base {
        override suspend fun planNames(action: InboxActionRow): Map<String, String> = names

        override suspend fun reconcileReport(action: InboxActionRow): InboxReconcileReport? = reports[action.id]

        override suspend fun listOptions(action: InboxActionRow): List<InboxListOption>? = lists[action.id]
    }

    private fun change(
        field: String,
        from: JsonElement,
        to: JsonElement,
    ) = obj("field" to text(field), "from" to from, "to" to to)

    /** An applied update: the title moved, and the person's own place was kept. */
    @Test
    fun update() {
        val update =
            action(
                11,
                "trip.update_plans",
                obj(
                    "new_ids" to obj(),
                    "target" to obj("action" to text(id(1))),
                    "plans" to
                        array(
                            obj(
                                "id" to text(flightId),
                                "changes" to
                                    array(
                                        change("title", text("BA 501 to Lisbon"), text("BA 501 (gate B7)")),
                                        change("starts_at", text("2026-12-20T09:30:00Z"), text("2026-12-20T11:00:00Z")),
                                        change("place", text("Heathrow"), text("Heathrow T5")),
                                    ),
                            ),
                        ),
                ),
                "applied",
            )
        shoot(
            "reconcile-update",
            row(11, "BA 501 changed", InboxStatus.FILED, update),
            host = Host(names = names, reports = mapOf(update.id to InboxReconcileReport(kept = mapOf(flightId to listOf("place"))))),
        )
    }

    /** A cancellation: it never files on its own, so it asks, and a ticked plan is kept. */
    @Test
    fun cancel() {
        val cancel =
            action(
                12,
                "trip.cancel_plans",
                obj(
                    "new_ids" to obj(),
                    "target" to obj("action" to text(id(1))),
                    "plans" to array(obj("id" to text(flightId)), obj("id" to text(hotelId))),
                    "refund" to obj("amount_minor" to number(12000), "currency" to text("GBP")),
                ),
                "proposed",
            )
        shoot("reconcile-cancel", row(12, "Lisbon trip cancelled", InboxStatus.NEEDS_REVIEW, cancel), host = Host(names = names))
    }

    /** A refund to add to a receipt, with its total before and after. */
    @Test
    fun refund() {
        val refund =
            action(
                13,
                "receipt.refund",
                obj(
                    "new_ids" to obj("line" to text(id(321))),
                    "target" to obj("action" to text(id(2)), "receipt" to text(id(311))),
                    "currency" to text("GBP"),
                    "amount_minor" to number(1250),
                    "refunded_on" to text("2026-12-10"),
                    "changes" to array(change("total_minor", number(5000), number(3750))),
                ),
                "proposed",
            )
        shoot("reconcile-refund", row(13, "Corner Shop refund", InboxStatus.NEEDS_REVIEW, refund), host = Host())
    }

    /** An expense and a split of one bill, one choice: Just Me, Split It or Dismiss. */
    @Test
    fun expenseOrSplit() {
        val bill = id(331)
        val expense =
            action(
                14,
                "expense.create",
                obj(
                    "new_ids" to obj("bill" to text(bill), "line" to text(id(332))),
                    "title" to text("Dishoom"),
                    "spent_on" to text("2026-12-10"),
                    "currency" to text("GBP"),
                    "amount_minor" to number(4250),
                ),
                "proposed",
            )
        val split =
            action(
                15,
                "bill.draft_split",
                obj(
                    "new_ids" to obj("bill" to text(bill), "lines" to array(text(id(333)), text(id(334)))),
                    "merchant" to text("Dishoom"),
                    "billed_on" to text("2026-12-10"),
                    "currency" to text("GBP"),
                    "lines" to
                        array(
                            obj("name" to text("House black daal"), "quantity" to number(2), "total_minor" to number(2400)),
                            obj("name" to text("Chai"), "total_minor" to number(650)),
                        ),
                    "service_minor" to number(305),
                    "tip_minor" to number(100),
                    "total_minor" to number(3305),
                ),
                "proposed",
            )
        shoot("expense-or-split", row(14, "Dishoom receipt", InboxStatus.NEEDS_REVIEW, expense, split), host = Host())
    }

    /** Shopping items with no list named: the person picks one, and nothing is added until they do. */
    @Test
    fun whichList() {
        val items =
            action(
                16,
                "list.add_items",
                obj(
                    "new_ids" to obj("items" to array(text(id(341)), text(id(342)))),
                    "items" to array(obj("name" to text("Eggs")), obj("name" to text("Bread"), "quantity" to number(2))),
                ),
                "proposed",
            )
        shoot(
            "which-list",
            row(16, "Shopping note", InboxStatus.NEEDS_REVIEW, items),
            host =
                Host(
                    lists =
                        mapOf(
                            items.id to
                                listOf(
                                    InboxListOption(UUID.fromString(id(351)), "Hardware"),
                                    InboxListOption(UUID.fromString(id(352)), "Weekly Shop"),
                                ),
                        ),
                ),
        )
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf("light"), arrayOf("dark"), arrayOf("rtl"))
    }
}
