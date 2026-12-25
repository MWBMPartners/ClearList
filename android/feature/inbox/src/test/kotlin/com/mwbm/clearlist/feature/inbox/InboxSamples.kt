package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.FilingOffer
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxDecision
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.data.inbox.InboxTripChoice
import com.mwbm.clearlist.core.featureslogic.FilingPattern
import com.mwbm.clearlist.core.featureslogic.FilingPatterns
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.Instant
import java.util.UUID

/** What the screenshots and the sheet's tests show: a few rows of each group, with fixed ids so the identifiers are stable. */
object InboxSamples {
    fun id(n: Int): String = "00000000-0000-4000-8000-%012d".format(n)

    val lisbonWeekend = InboxApplier.TripCandidate(UUID.fromString(id(901)), "Lisbon weekend")
    val lisbonFamily = InboxApplier.TripCandidate(UUID.fromString(id(902)), "Lisbon with family")

    private val hotel =
        obj(
            "new_ids" to obj("plans" to array(text(id(301)), text(id(302)))),
            "plans" to
                array(
                    obj(
                        "kind" to text("flight"),
                        "title" to text("BA 501 to Lisbon"),
                        "starts_at" to text("2026-12-20T09:30:00+00:00"),
                        "ends_at" to text("2026-12-20T12:45:00+00:00"),
                        "place" to text("Heathrow"),
                        "reference" to text("QX7RTZ"),
                    ),
                    obj(
                        "kind" to text("hotel"),
                        "title" to text("Hotel Avenida"),
                        "start_date" to text("2026-12-20"),
                        "end_date" to text("2026-12-23"),
                        "place" to text("Lisbon"),
                    ),
                ),
        )

    private val shopReceipt =
        obj(
            "new_ids" to obj("receipt" to text(id(311)), "items" to array(text(id(312)), text(id(313)))),
            "merchant" to text("Corner Shop"),
            "purchased_on" to text("2026-12-17"),
            "currency" to text("GBP"),
            "total_minor" to number(650),
            "items" to
                array(
                    obj("name" to text("Milk"), "quantity" to number(2), "total_minor" to number(300)),
                    obj(
                        "name" to text("Bread"),
                        "total_minor" to number(350),
                    ),
                ),
        )

    private val mug =
        obj(
            "new_ids" to obj("item" to text(id(321))),
            "url" to text("https://example.com/mug"),
            "title" to text("A mug"),
            "list_hint" to text("Gift Ideas"),
        )

    private fun action(
        n: Int,
        kind: String,
        payload: JsonObject,
        state: String,
        question: JsonObject? = null,
    ) = InboxActionRow(
        id = id(n),
        importId = id(n + 1000),
        ordinal = 0,
        kind = kind,
        payload = payload,
        question = question,
        state = state,
        version = 1,
        accountScope = "alice",
    )

    val asking =
        InboxRow(
            id = id(1001),
            importId = id(1001),
            kind = "file",
            channel = "ios_share",
            serverStatus = "needs_review",
            status = InboxStatus.NEEDS_REVIEW,
            title = "Lisbon booking.pdf",
            capturedAt = "2026-12-18T09:25:00Z",
            original =
                obj(
                    "mime" to text("application/pdf"),
                    "byte_size" to number(1024),
                ),
            actions =
                listOf(
                    action(
                        1,
                        "trip.add_plans",
                        hotel,
                        "proposed",
                        obj(
                            "kind" to text("which_trip"),
                            "prompt" to text("Which trip does this belong to?"),
                            "allow_new" to flag(true),
                        ),
                    ),
                ),
        )

    val needsYou =
        InboxRow(
            id = id(1002),
            importId = id(1002),
            kind = "file",
            channel = "android_share",
            serverStatus = "needs_review",
            status = InboxStatus.NEEDS_REVIEW,
            title = "Corner Shop receipt",
            capturedAt = "2026-12-18T09:10:00Z",
            actions = listOf(action(2, "receipt.create", shopReceipt, "proposed")),
        )

    val held =
        InboxRow(
            id = id(1003),
            importId = id(1003),
            kind = "url",
            channel = "ios_safari",
            serverStatus = "quota_held",
            status = InboxStatus.QUOTA_HELD,
            url = "https://example.com/pancakes",
            capturedAt = "2026-12-18T08:00:00Z",
        )

    val onItsWay =
        InboxRow(
            id = id(1004),
            importId = id(1004),
            kind = "text",
            channel = "ios_app",
            serverStatus = "received",
            status = InboxStatus.RECEIVED,
            textPreview = "Dinner at Nobu on Friday, 8 pm",
            capturedAt = "2026-12-18T09:29:00Z",
        )

    val saved =
        InboxRow(
            id = id(1005),
            kind = "text",
            channel = "android_share",
            status = InboxStatus.LOCAL_PENDING,
            title = "Parking ticket",
            capturedAt = "2026-12-18T09:29:30Z",
        )

    /** Read, and nothing came of it: no action, so the capture itself is dismissed. */
    val nothingFound =
        InboxRow(
            id = id(1007),
            importId = id(1007),
            kind = "file",
            channel = "ios_share",
            serverStatus = "needs_review",
            status = InboxStatus.NEEDS_REVIEW,
            title = "Page.png",
            capturedAt = "2026-12-18T09:28:00Z",
        )

    val organised =
        InboxRow(
            id = id(1006),
            importId = id(1006),
            kind = "url",
            channel = "ios_share",
            serverStatus = "filed",
            status = InboxStatus.FILED,
            title = "A mug",
            url = "https://example.com/mug",
            capturedAt = "2026-12-17T12:00:00Z",
            actions = listOf(action(6, "list.add_link", mug, "applied")),
        )

    /** "File These by Itself?", for a list others see. */
    val offer =
        FilingOffer(
            FilingPatterns.Found(FilingPattern(kind = "T-Shirt", by = "Abercrombie & Fitch"), "list:summer", 5),
            "T-Shirt from Abercrombie & Fitch",
            "Summer",
            shared = false,
        )

    fun state(
        vararg rows: InboxRow,
        kept: Map<String, List<UUID>> = emptyMap(),
    ): InboxStoreState =
        InboxStoreState(rows = rows.toList(), unresolvedCount = rows.count { it.isUnresolved || it.hasProposal }, keptByUndo = kept)
}

/** A host that answers from fixed data and records what was asked. */
class FakeInboxHost(
    private val candidates: Map<String, List<InboxApplier.TripCandidate>> = emptyMap(),
    private val destinations: Map<String, InboxApplier.Destination> = emptyMap(),
    private val outcome: InboxDecisionOutcome = InboxDecisionOutcome.Done(action("receipt.create", receiptPayload)),
    /** Whether this host makes rules (the app's does; the screenshots' doesn't, so "Always Do This" stays out of them). */
    override val supportsRules: Boolean = false,
    var always: InboxAlwaysOutcome = InboxAlwaysOutcome.Saved("You said to always file links from example.com."),
    /** The in-app capture (the Add button and its status line); none in the older screenshots. */
    override val capture: InboxCaptureModel? = null,
) : InboxHost {
    val alwaysAsked = ArrayList<String>()

    override suspend fun alwaysDo(action: InboxActionRow): InboxAlwaysOutcome {
        alwaysAsked += action.id
        return always
    }

    val decided = ArrayList<Pair<String, InboxDecision>>()
    val answered = ArrayList<Pair<String, InboxTripChoice>>()
    val undone = ArrayList<String>()
    val dismissed = ArrayList<String>()
    var refreshes = 0

    override suspend fun refresh() {
        refreshes++
    }

    override suspend fun decide(
        action: InboxActionRow,
        decision: InboxDecision,
    ): InboxDecisionOutcome {
        decided += action.id to decision
        return outcome
    }

    override suspend fun answer(
        action: InboxActionRow,
        choice: InboxTripChoice,
    ): InboxDecisionOutcome {
        answered += action.id to choice
        return outcome
    }

    override suspend fun undo(action: InboxActionRow): InboxDecisionOutcome {
        undone += action.id
        return outcome
    }

    override suspend fun dismiss(row: InboxRow): InboxDecisionOutcome {
        dismissed += row.id
        return outcome
    }

    override suspend fun tripCandidates(action: InboxActionRow): List<InboxApplier.TripCandidate> = candidates[action.id].orEmpty()

    override suspend fun destination(action: InboxActionRow): InboxApplier.Destination? = destinations[action.id]

    override suspend fun original(importId: String): File = error("no original in a screenshot")

    override fun release(file: File) = Unit

    override fun relative(time: Instant): String =
        when (val minutes = (Instant.parse("2026-12-18T09:30:00Z").epochSecond - time.epochSecond) / 60) {
            in 0..59 -> if (minutes == 1L) "1 minute ago" else "$minutes minutes ago"
            in 60..119 -> "1 hour ago"
            in 120..1439 -> "${minutes / 60} hours ago"
            else -> "yesterday"
        }
}
