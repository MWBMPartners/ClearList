package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxChoiceModel
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxDetails
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.util.UUID

/** Made-up bookings for the chooser's screen tests and screenshots. */
object DestinationSamples {
    val ACTION = InboxSamples.id(401)
    private val IMPORT = InboxSamples.id(1401)
    val DAYS_OUT = InboxSamples.id(402)
    val HOME = InboxSamples.id(403)
    val GARDEN = InboxSamples.id(404)
    val MADE = InboxSamples.id(407)

    val containers =
        listOf(
            DestinationContainer(DAYS_OUT, "Days Out", "list", shared = true),
            DestinationContainer(HOME, "Home", "group"),
            DestinationContainer(GARDEN, "Garden", "list", groupId = HOME),
            DestinationContainer(InboxSamples.id(405), "Party", "project"),
            DestinationContainer(InboxSamples.id(406), "Leeds", "trip"),
        )

    val details = InboxDetails(type = "event", subtype = "concert", provider = "ticketmaster", providerClaimed = true)

    fun model(
        suggestion: DestinationSuggestion? = DestinationSuggestion(calendar = true, reason = "dated"),
        preselect: Boolean = true,
        level: String? = null,
    ) = InboxChoiceModel(
        details = details,
        dated = true,
        containers = containers,
        level = level,
        calendarAvailable = true,
        newTripName = "Leeds",
        shape = null,
        suggestions = listOfNotNull(suggestion),
        preselect = preselect,
    )

    private val payload =
        obj(
            "new_ids" to obj("plans" to array(text(InboxSamples.id(410)))),
            "plans" to
                array(
                    obj(
                        "kind" to text("event"),
                        "title" to text("The Lanterns"),
                        "starts_at" to text("2027-03-12T19:30:00+00:00"),
                        "place" to text("Town Hall"),
                    ),
                ),
        )

    fun chosen(
        calendar: Boolean,
        kind: String?,
        id: String?,
        outcome: String? = null,
    ): JsonObject =
        obj(
            "calendar" to flag(calendar),
            "kind" to (kind?.let(::text) ?: JsonNull),
            "id" to (id?.let(::text) ?: JsonNull),
            "calendar_outcome" to (outcome?.let(::text) ?: JsonNull),
        )

    fun booking(
        state: String = "proposed",
        destination: JsonElement? = null,
        askedAgain: String? = null,
        undo: JsonElement? = null,
    ) = InboxActionRow(
        id = ACTION,
        importId = IMPORT,
        ordinal = 0,
        kind = "trip.add_plans",
        payload = payload,
        state = state,
        version = 1,
        destination = destination,
        askedAgain =
            askedAgain?.let {
                obj("calendar" to flag(false), "kind" to text("list"), "id" to text(DAYS_OUT), "reason" to text(it))
            },
        undo = undo,
        accountScope = "alice",
    )

    fun state(action: InboxActionRow) =
        InboxStoreState(
            rows =
                listOf(
                    InboxRow(
                        id = IMPORT,
                        importId = IMPORT,
                        kind = "text",
                        channel = "android_share",
                        serverStatus = if (action.state == "applied") "filed" else "needs_review",
                        status = if (action.state == "applied") InboxStatus.FILED else InboxStatus.NEEDS_REVIEW,
                        title = "Your tickets for The Lanterns",
                        capturedAt = "2026-12-18T09:25:00Z",
                        actions = listOf(action),
                    ),
                ),
            unresolvedCount = if (action.state == "applied") 0 else 1,
            canChoose = true,
        )
}

/** A host that offers the made-up places and records what was asked. */
class ChoosingHost(
    private val model: InboxChoiceModel = DestinationSamples.model(),
    var outcome: InboxChoiceOutcome = InboxChoiceOutcome.Done(),
    private val claimedHere: Boolean = true,
    private val claimRanOut: Boolean = false,
    private val drafts: List<CalendarDraft> = emptyList(),
) : InboxHost by FakeInboxHost() {
    val chosen = ArrayList<Pair<Destination, UUID?>>()
    val gaveUp = ArrayList<String>()
    val resumed = ArrayList<String>()

    /** Lists made for an item, by name and whether for shopping. */
    val made = ArrayList<Pair<String, Boolean>>()

    override suspend fun choiceModel(action: InboxActionRow) =
        model.copy(
            containers = model.containers + made.map { DestinationContainer(DestinationSamples.MADE, it.first, "list") },
        )

    override suspend fun makeList(
        name: String,
        grocery: Boolean,
    ): String {
        made += name to grocery
        return DestinationSamples.MADE
    }

    override suspend fun choose(
        action: InboxActionRow,
        destination: Destination,
        inGroup: UUID?,
        payload: JsonElement?,
    ): InboxChoiceOutcome {
        chosen += destination to inGroup
        return outcome
    }

    override suspend fun resume(action: InboxActionRow): InboxChoiceOutcome {
        resumed += action.id
        return outcome
    }

    override suspend fun giveUp(action: InboxActionRow): InboxChoiceOutcome {
        gaveUp += action.id
        return outcome
    }

    override suspend fun placeName(id: String): String? = DestinationSamples.containers.firstOrNull { it.id == id }?.name

    override fun isClaimedHere(action: InboxActionRow): Boolean = claimedHere

    override fun claimRanOut(action: InboxActionRow): Boolean = claimRanOut

    override fun calendarDrafts(action: InboxActionRow): List<CalendarDraft> = drafts
}
