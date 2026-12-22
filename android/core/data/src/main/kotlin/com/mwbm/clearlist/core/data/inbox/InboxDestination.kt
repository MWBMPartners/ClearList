package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.BookingShape
import com.mwbm.clearlist.core.featureslogic.CalendarDraft
import com.mwbm.clearlist.core.featureslogic.CalendarDraftInput
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.featureslogic.ShapeCalendar
import com.mwbm.clearlist.core.featureslogic.ShapeChoice
import com.mwbm.clearlist.core.featureslogic.ShapeInput
import com.mwbm.clearlist.core.featureslogic.ShapeMoment
import com.mwbm.clearlist.core.featureslogic.ShapePlace
import com.mwbm.clearlist.core.featureslogic.ShapeResult
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.time.ZoneId
import java.util.Locale

// Choosing where a Smart Inbox item is saved (ClearList V2 phase 4; docs/API_CONTRACT.md §15, docs/clearlist-v2/ARCHITECTURE.md
// A10), with no views and no stores (iOS UtilitiesInboxDestination.swift): the fields `inbox_state_v2` adds, which one reason
// the review screen shows, and the calendar entries an item would make. Everything is read leniently: an unknown type, kind or
// field is ignored, never an error. The words are the screen's (feature/inbox).

/** An import's `details`. */
public data class InboxDetails(
    val type: String = "notSure",
    val subtype: String? = null,
    val provider: String? = null,
    /** Only a "From:" line says so, which anyone can write. */
    val providerClaimed: Boolean = false,
    val cancelBy: String? = null,
    val cancelByZoneAssumed: Boolean = false,
    val shapeInput: ShapeInput? = null,
    val shapeResult: ShapeResult? = null,
    val facts: List<Fact> = emptyList(),
    /** When the message was sent (seconds since 1970), when it says. */
    val sentAt: Long? = null,
    val cancels: Boolean = false,
    /** The item's printed words behind a suggestion, by action id (lower case) and then field (`date`, `place`, `title`…). */
    val quotes: Map<String, Map<String, String>> = emptyMap(),
) {
    public data class Fact(
        /** The id the plan would be filed under, lower case. */
        val plan: String?,
        val facts: BookingFacts,
    )

    public companion object {
        /** null for an item read before the server kept details. */
        public fun of(json: JsonElement?): InboxDetails? {
            val body = json as? JsonObject ?: return null
            val shape = body["shape"] as? JsonObject
            return InboxDetails(
                type = body.string("type") ?: "notSure",
                subtype = body.string("subtype"),
                provider = body.string("provider"),
                providerClaimed = body.flag("provider_claimed"),
                cancelBy = body.string("cancel_by"),
                cancelByZoneAssumed = body.flag("cancel_by_zone_assumed"),
                shapeInput = (shape?.get("input") as? JsonObject)?.let(::shapeInput),
                shapeResult = (shape?.get("result") as? JsonObject)?.let(::shapeResult),
                facts =
                    (body["facts"] as? JsonArray).orEmpty().mapNotNull { element ->
                        val row = element as? JsonObject ?: return@mapNotNull null
                        Fact(row.string("plan")?.lowercase(Locale.ROOT), bookingFacts(row))
                    },
                sentAt = body.string("sent_at")?.let(InboxPayloads::timestamp)?.epochSecond,
                cancels = body.flag("cancels"),
                quotes = quotes(body["quotes"]),
            )
        }

        private fun quotes(json: JsonElement?): Map<String, Map<String, String>> {
            val found = HashMap<String, HashMap<String, String>>()
            for (element in (json as? JsonArray).orEmpty()) {
                val row = element as? JsonObject ?: continue
                val action = row.string("action")?.lowercase(Locale.ROOT) ?: continue
                val field = row.string("field") ?: continue
                found.getOrPut(action, ::HashMap)[field] = row.string("text") ?: continue
            }
            return found
        }

        private fun moment(json: JsonElement?): ShapeMoment? =
            (json as? JsonObject)?.let { ShapeMoment(it.string("date"), it.string("time"), it.string("zone")) }

        private fun shapePlace(json: JsonElement?): ShapePlace? =
            (json as? JsonObject)?.let { ShapePlace(it.string("name"), it.string("city")) }

        /** Without `trips`: the app gives its own (§15.1). */
        private fun shapeInput(o: JsonObject): ShapeInput? {
            val type = o.string("type") ?: return null
            return ShapeInput(
                type = type,
                title = o.string("title"),
                start = moment(o["start"]),
                end = moment(o["end"]),
                place = shapePlace(o["place"]),
                endPlace = shapePlace(o["endPlace"]),
            )
        }

        private fun shapeResult(o: JsonObject): ShapeResult? {
            val decision = o.string("decision") ?: return null
            val reason = o.string("reason") ?: return null
            val entry = o["calendar"] as? JsonObject
            return ShapeResult(
                decision = decision,
                reason = reason,
                tripId = o.string("tripId"),
                choices =
                    (o["choices"] as? JsonArray)?.mapNotNull { element ->
                        val choice = element as? JsonObject ?: return@mapNotNull null
                        choice.string("kind")?.let { ShapeChoice(it, choice.string("tripId")) }
                    },
                calendar =
                    entry?.string("startDate")?.let { start ->
                        ShapeCalendar(
                            title = entry.string("title"),
                            startDate = start,
                            startTime = entry.string("startTime"),
                            startZone = entry.string("startZone"),
                            endDate = entry.string("endDate"),
                            endTime = entry.string("endTime"),
                            endZone = entry.string("endZone"),
                            place = entry.string("place"),
                            allDay = entry.flag("allDay"),
                            endKnown = entry.flag("endKnown"),
                        )
                    },
            )
        }

        internal fun bookingFacts(o: JsonObject): BookingFacts =
            BookingFacts(
                type = o.string("type"),
                provider = o.string("provider"),
                reference = o.string("reference"),
                number = o.string("number"),
                title = o.string("title"),
                startDate = o.string("startDate"),
                startTime = o.string("startTime"),
                startZone = o.string("startZone"),
                endDate = o.string("endDate"),
                endTime = o.string("endTime"),
                endZone = o.string("endZone"),
                place = o.string("place"),
                costMinor = (o["costMinor"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull,
                currency = o.string("currency"),
                cancelBy = o.string("cancelBy"),
            )
    }
}

/** A choice that was handed back, and why (`gone`, `archived`, `view_only`, `wrong_kind`, `cancelled`, `failed`). */
public data class InboxAskedAgain(
    val destination: Destination,
    val reason: String,
)

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true

private fun destinationOf(json: JsonElement?): Destination? {
    val body = json as? JsonObject ?: return null
    val destination = Destination(body.flag("calendar"), body.string("kind"), body.string("id")?.lowercase(Locale.ROOT))
    return destination.takeIf { it.calendar || it.kind != null }
}

/** What the person chose; null until they have (or once it was handed back). */
public val InboxActionRow.chosen: Destination? get() = destinationOf(destination)

public val InboxActionRow.handedBack: InboxAskedAgain?
    get() {
        val choice = destinationOf(askedAgain) ?: return null
        val reason = (askedAgain as? JsonObject)?.string("reason") ?: return null
        return InboxAskedAgain(choice, reason)
    }

/** A choice of the calendar alone that hasn't reached it: it waits for the person. */
public val InboxActionRow.awaitsCalendar: Boolean
    get() = state == "applying" && chosen?.let { it.calendar && it.kind == null } == true

/** Filed without the person being asked. */
public val InboxActionRow.filedByItself: Boolean
    get() = state == "applied" && (policy as? JsonPrimitive)?.let { it.isString && it.content == "auto" } == true

/** `saved`, `opened`, `cancelled` or null. */
public val InboxActionRow.calendarOutcome: String? get() = (destination as? JsonObject)?.string("calendar_outcome")

/** Whether an entry may be in the phone's calendar, which ClearList can't remove. */
public val InboxActionRow.calendarStays: Boolean
    get() {
        val flag = (undo as? JsonObject)?.get("calendar_stays")
        if (flag != null) return (flag as? JsonPrimitive)?.booleanOrNull == true
        return chosen?.calendar == true && calendarOutcome != "cancelled"
    }

/** What to file: the kind and payload the server says, else the action's own. */
public val InboxActionRow.applyKind: String get() = (apply as? JsonObject)?.string("kind") ?: kind
public val InboxActionRow.applyPayload: JsonElement get() = (apply as? JsonObject)?.get("payload") as? JsonObject ?: payload

/**
 * The kinds a person chooses a destination for. The rest keep their own place (receipts, recipes, bills) or go where the
 * booking already is.
 */
public val InboxActionRow.takesDestination: Boolean
    get() = kind == "trip.add_plans" || kind == "list.add_link" || kind == "list.add_items"

public val InboxActionRow.isDatedItem: Boolean get() = kind == "trip.add_plans"

/** [applyPayload] as `trip.add_plans` reads it: `event.create`'s events are plans. */
public val InboxActionRow.plansPayload: JsonElement get() = InboxChoicePayloads.asPlans(applyPayload)

/** A correction made to the action's own payload, in the shape of [applyPayload] (§15.2). */
public fun InboxActionRow.inApplyShape(corrected: JsonElement): JsonElement {
    if (applyKind != "event.create") return corrected
    val body = LinkedHashMap(corrected as? JsonObject ?: return corrected)
    val plans = body.remove("plans") ?: return corrected
    body["events"] = plans
    body.remove("new_trip")
    (body["new_ids"] as? JsonObject)?.let { ids ->
        val renamed = LinkedHashMap(ids)
        renamed.remove("plans")?.let { renamed["events"] = it }
        renamed.remove("trip")
        body["new_ids"] = JsonObject(renamed)
    }
    return JsonObject(body)
}

public object InboxChoicePayloads {
    public fun asPlans(payload: JsonElement): JsonElement {
        val body = LinkedHashMap(payload as? JsonObject ?: return payload)
        val events = body.remove("events") ?: return payload
        body["plans"] = events
        (body["new_ids"] as? JsonObject)?.let { ids ->
            val renamed = LinkedHashMap(ids)
            renamed.remove("events")?.let { renamed["plans"] = it }
            body["new_ids"] = JsonObject(renamed)
        }
        return JsonObject(body)
    }
}

// MARK: - The one reason

/** The reason the review screen shows. */
public sealed interface InboxReason {
    /** A rule's own note, as the older screen words it. */
    public data class Rule(
        val note: String,
    ) : InboxReason

    public data class Suggestion(
        val suggestion: DestinationSuggestion,
        /** [ShapeResult.reason], for the suggestions that rest on the item's dates. */
        val shapeReason: String?,
    ) : InboxReason
}

public object InboxReasons {
    /**
     * The one reason shown (A10): a rule the person wrote, what they usually choose, a rule the server learned, then whatever
     * the suggestion itself rests on.
     */
    public fun one(
        match: JsonElement?,
        ruleNote: String?,
        suggestion: DestinationSuggestion?,
        shape: ShapeResult?,
    ): InboxReason? {
        val rule = (match as? JsonObject)?.get("rule") as? JsonObject
        val origin = rule?.string("origin")
        val rests = suggestion?.let { InboxReason.Suggestion(it, shape?.reason) }
        if (origin == "explicit" && ruleNote != null) return InboxReason.Rule(ruleNote)
        if (suggestion?.reason == "learned") return rests
        if (origin == "learned" && ruleNote != null) return InboxReason.Rule(ruleNote)
        return rests
    }
}

// MARK: - Providers

/** The server's provider codes as names (brands, the same in every language). */
public object InboxProviders {
    private val NAMES =
        mapOf(
            "easyjet" to "easyJet",
            "british-airways" to "British Airways",
            "ryanair" to "Ryanair",
            "jet2" to "Jet2",
            "trainline" to "Trainline",
            "lner" to "LNER",
            "avanti" to "Avanti West Coast",
            "eurostar" to "Eurostar",
            "national-express" to "National Express",
            "flixbus" to "FlixBus",
            "brittany-ferries" to "Brittany Ferries",
            "po-ferries" to "P&O Ferries",
            "booking-com" to "Booking.com",
            "hotels-com" to "Hotels.com",
            "airbnb" to "Airbnb",
            "premier-inn" to "Premier Inn",
            "travelodge" to "Travelodge",
            "hertz" to "Hertz",
            "europcar" to "Europcar",
            "enterprise" to "Enterprise",
            "ticketmaster" to "Ticketmaster",
            "see-tickets" to "See Tickets",
            "odeon" to "Odeon",
            "vue" to "Vue",
            "opentable" to "OpenTable",
            "royal-mail" to "Royal Mail",
            "evri" to "Evri",
            "dpd" to "DPD",
        )

    public fun name(code: String): String =
        NAMES[code]
            ?: code.split('-').filter { it.isNotEmpty() }.joinToString(" ") { it.take(1).uppercase(Locale.ROOT) + it.drop(1) }
}

// MARK: - Calendar entries

public object InboxCalendarEntries {
    /**
     * One entry per booking the action files, from what the source printed (which keeps its own zone), else from the plan
     * itself. An entry with no date is left out.
     */
    public fun drafts(
        action: InboxActionRow,
        details: InboxDetails?,
        deviceZone: ZoneId,
    ): List<CalendarDraft> {
        val payload = action.plansPayload as? JsonObject ?: return emptyList()
        val ids =
            ((payload["new_ids"] as? JsonObject)?.get("plans") as? JsonArray)
                .orEmpty()
                .map { (it as? JsonPrimitive)?.takeIf { id -> id.isString }?.content?.lowercase(Locale.ROOT) }
        return (payload["plans"] as? JsonArray).orEmpty().mapIndexedNotNull { index, element ->
            val plan = element as? JsonObject ?: return@mapIndexedNotNull null
            val id = ids.getOrNull(index)
            val fact = details?.facts?.firstOrNull { it.plan != null && it.plan == id }?.facts
            val entry = entry(plan, fact, fact?.type ?: details?.subtype, deviceZone) ?: return@mapIndexedNotNull null
            CalendarDraft.make(CalendarDraftInput(entry, deviceZone.id, fallbackTitle = plan.string("title")))
        }
    }

    private fun entry(
        plan: JsonObject,
        fact: BookingFacts?,
        type: String?,
        deviceZone: ZoneId,
    ): ShapeCalendar? {
        // The plan's title and place win over the source's: the person may have corrected them.
        val title = plan.string("title") ?: fact?.title
        val place = plan.string("place") ?: fact?.place
        var start = ShapeMoment(fact?.startDate, fact?.startTime, fact?.startZone)
        var end = ShapeMoment(fact?.endDate, fact?.endTime, fact?.endZone)
        if (start.date == null) {
            start = moment(plan.string("starts_at"), plan.string("start_date"), deviceZone)
            end = moment(plan.string("ends_at"), plan.string("end_date"), deviceZone)
        }
        return BookingShape
            .classify(ShapeInput(type ?: "other", title, start, end, ShapePlace(name = place)))
            .calendar
    }

    /** A plan's time as the device's clock reads that instant; a day alone stays a day, with no time made up. */
    private fun moment(
        stamp: String?,
        day: String?,
        deviceZone: ZoneId,
    ): ShapeMoment {
        val instant = stamp?.let(InboxPayloads::timestamp) ?: return ShapeMoment(date = day)
        val local = instant.atZone(deviceZone)
        return ShapeMoment(
            date = TripTime.localDate(instant.epochSecond, deviceZone),
            time = "%02d:%02d".format(Locale.ROOT, local.hour, local.minute),
            zone = deviceZone.id,
        )
    }
}
