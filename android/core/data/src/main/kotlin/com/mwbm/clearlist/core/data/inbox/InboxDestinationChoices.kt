package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.BookingShape
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationInput
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import com.mwbm.clearlist.core.featureslogic.DestinationSuggest
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.featureslogic.InboxLearnedSeen
import com.mwbm.clearlist.core.featureslogic.ShapeResult
import com.mwbm.clearlist.core.featureslogic.ShapeTrip
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

// The places on this device an item can be saved to, what the review screen offers for one proposed item, and what this device
// keeps about choices, per account (iOS ServicesInboxDestinationFiling.swift `InboxPlaces`, UtilitiesInboxChoiceModel.swift,
// ServicesInboxDestinationAPI.swift `InboxChoiceJournal`, `InboxLearningStore`).

/** The lists, groups, projects and trips this account can save to. */
public class InboxPlaces(
    public val lists: List<ClearList>,
    public val scope: String,
    private val canAdd: (ClearList) -> Boolean,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    /** Where the records of a destination go. */
    public sealed interface Target {
        public data class Into(
            val list: ClearList,
        ) : Target

        /** [reason] is one of `inbox_release`'s. */
        public data class Unavailable(
            val reason: String,
        ) : Target
    }

    /** This account's to see: not another account's copy or backup. */
    private fun isHere(list: ClearList): Boolean =
        list.isVisible(scope) &&
            (
                list.isSharedRemotely ||
                    list.backupAccountScope == null ||
                    list.backupAccountScope == ClearList.UNASSIGNED_SCOPE ||
                    list.backupAccountScope == scope
            )

    private val folders: Map<UUID, ClearList> by lazy { GroupLogic.folders(lists.filter(::isHere)) }

    private fun folderOf(list: ClearList): UUID? = GroupLogic.folderOf(list, folders)

    private fun find(id: String): ClearList? {
        val wanted = id.lowercase(Locale.ROOT)
        return lists.firstOrNull { it.id.toString() == wanted && isHere(it) }
    }

    /** Why this can't be saved to; null when it can. */
    private fun problem(
        list: ClearList,
        kind: String,
    ): String? {
        if (list.parentListId != null || list.isTemplate || kindOf(list) != kind) return "wrong_kind"
        if (list.isArchived) return "archived"
        if (folders[folderOf(list)]?.isArchived == true) return "archived"
        return if (canAdd(list)) null else "view_only"
    }

    /** The lists in a group that can take an item, the most recently used first (the first is the group's default). */
    public fun listsIn(group: UUID): List<ClearList> =
        lists
            .filter { folderOf(it) == group && isHere(it) && problem(it, kindOf(it)) == null }
            .sortedByDescending { it.updatedAt }

    /** [inGroup]: the list picked inside a chosen group. */
    public fun target(
        destination: Destination,
        inGroup: UUID? = null,
    ): Target {
        val kind = destination.kind
        val list = destination.id?.let(::find)
        if (kind == null || list == null) return Target.Unavailable("gone")
        problem(list, kind)?.let { return Target.Unavailable(it) }
        if (kind != "group") return Target.Into(list)
        val inside = listsIn(list.id)
        val picked = if (inGroup == null) inside.firstOrNull() else inside.firstOrNull { it.id == inGroup }
        return picked?.let(Target::Into) ?: Target.Unavailable("gone")
    }

    /**
     * Every place a person can choose, as [DestinationSuggest] reads them. A group with no list to take the item reads as not
     * editable.
     */
    public val containers: List<DestinationContainer> by lazy {
        lists
            .filter { isHere(it) && it.parentListId == null && !it.isTemplate }
            .map { list ->
                val kind = kindOf(list)
                DestinationContainer(
                    id = list.id.toString(),
                    name = list.name,
                    kind = kind,
                    groupId = folderOf(list)?.toString(),
                    editable = canAdd(list) && (kind != "group" || listsIn(list.id).isNotEmpty()),
                    archived = list.isArchived,
                    shared = list.isSharedRemotely,
                    lastUsed = list.updatedAt.epochSecond,
                    lastDay = if (kind == "trip") TripTree.tripDays(list.id, lists, zone).lastOrNull() else null,
                )
            }
    }

    /** The trips with days, for [BookingShape]: the server sees shared ones only. */
    public val shapeTrips: List<ShapeTrip> by lazy {
        containers.filter { it.kind == "trip" && !it.archived }.mapNotNull { container ->
            val trip = find(container.id) ?: return@mapNotNull null
            val days = TripTree.tripDays(trip.id, lists, zone)
            val first = days.firstOrNull() ?: return@mapNotNull null
            val stops = TripTree.tree(trip.id, lists).filter { it.id != trip.id }.map { it.name }
            val places = listOfNotNull(trip.eventPlace, trip.place?.name, trip.name) + stops
            ShapeTrip(container.id, first, days.last(), places)
        }
    }

    public companion object {
        public fun kindOf(list: ClearList): String =
            when {
                list.isGroup -> "group"
                list.isProject -> "project"
                list.isItinerary -> "trip"
                else -> "list"
            }
    }
}

/**
 * What the review screen offers for one proposed item (§15.1, A10): the places on this device, the suggestion and whether it
 * may be preselected. Built on the device from [BookingShape] (with every trip the person has), [DestinationSuggest] and what
 * they usually choose. A suggestion files nothing.
 */
public data class InboxChoiceModel(
    val details: InboxDetails?,
    /** A booking, which alone can go in the calendar or on a trip. */
    val dated: Boolean,
    val containers: List<DestinationContainer>,
    /** The level set for this type (§15.5). */
    val level: String?,
    /** The calendar can be chosen: a dated item with a date to put in it. */
    val calendarAvailable: Boolean,
    val newTripName: String?,
    val shape: ShapeResult?,
    val suggestions: List<DestinationSuggestion>,
    val preselect: Boolean,
    /** Who it is from, as the learner remembers it: what a suggestion may quote. */
    val sender: String? = null,
) {
    /** Nothing is preselected, or even shown, when the person asked to be asked. */
    val suggestion: DestinationSuggestion? get() = if (level == "ask") null else suggestions.firstOrNull()

    /** A place's name, after its group's. */
    public fun name(id: String?): String? {
        val container = containers.firstOrNull { it.id == id } ?: return null
        val parent = container.groupId?.let { group -> containers.firstOrNull { it.id == group }?.name }
        return if (parent != null) "$parent › ${container.name}" else container.name
    }

    public companion object {
        public fun make(
            action: InboxActionRow,
            details: JsonElement?,
            places: InboxPlaces,
            type: String,
            sender: String?,
            learning: DestinationLearningState,
            level: String?,
            calendarAvailable: Boolean,
            /** "YYYY-MM-DD". */
            today: String,
        ): InboxChoiceModel {
            val read = InboxDetails.of(details)
            val dated = action.isDatedItem
            val calendar = dated && calendarAvailable
            val containers = places.containers
            val plans = ((action.plansPayload as? JsonObject)?.get("plans") as? JsonArray).orEmpty()
            val first = plans.firstOrNull() as? JsonObject
            val payload = action.payload as? JsonObject
            val newTripName = (payload?.get("new_trip") as? JsonObject).text("title") ?: first.text("title")
            // The app's own engine with all the person's trips; the server's answer only if it can't run.
            val shape =
                if (!dated) {
                    null
                } else {
                    read?.shapeInput?.let { BookingShape.classify(it.copy(trips = places.shapeTrips)) } ?: read?.shapeResult
                }
            val result =
                DestinationSuggest.suggest(
                    DestinationInput(
                        type = type,
                        title = first.text("title") ?: payload.text("title"),
                        place = first.text("place"),
                        sender = sender,
                        startDate = (first.text("starts_at") ?: first.text("start_date"))?.take(10),
                        shape = shape,
                        containers = containers,
                        learning = learning,
                        today = today,
                    ),
                )
            var found = result.suggestions
            var preselect = result.preselect
            // The server reuses an earlier import's trip for a related booking.
            val trip = (payload?.get("new_ids") as? JsonObject).text("trip")?.lowercase(Locale.ROOT)
            if (dated && found.firstOrNull()?.reason != "learned" && trip != null) {
                val container = DestinationSuggest.eligible(containers).firstOrNull { it.id == trip && it.kind == "trip" }
                if (container != null) {
                    val earlier = DestinationSuggestion(calendar, "trip", trip, "earlierBooking")
                    found = listOf(earlier) + found.filterNot { it.kind == "trip" && it.id == trip }
                    preselect = !container.shared
                }
            }
            val best = found.firstOrNull()?.let { if (calendar) it else it.copy(calendar = false) }
            val suggestions =
                found
                    .map { if (calendar) it else it.copy(calendar = false) }
                    // Only bookings go on a trip; a link or a shopping item goes on a list, group or project.
                    .filterNot { !dated && (it.kind == "trip" || it.kind == "newTrip") }
                    .filter { it.calendar || it.kind != null }
                    .distinctBy { it.destination }
            return InboxChoiceModel(
                details = read,
                dated = dated,
                containers = containers,
                level = level,
                calendarAvailable = calendar,
                newTripName = newTripName,
                shape = shape,
                suggestions = suggestions,
                preselect = preselect && level != "ask" && suggestions.firstOrNull() == best,
                sender = sender,
            )
        }

        private fun JsonObject?.text(key: String): String? = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/** One entry per choice this device is filing, per account, until the server has heard all of it. */
public class InboxChoiceJournal(
    private val prefs: PreferenceStore,
    public val scope: String,
) {
    @Serializable
    public data class Entry(
        /** The list inside a chosen group. */
        val list: String? = null,
        /** The records filed, once saved. */
        val applied: Map<String, String>? = null,
        /** What is known of the calendar, once something is. */
        val calendar: String? = null,
        /** Still to be sent with `inbox_ack_choice`. */
        val unsent: Boolean = false,
        /** Counted by the learner. */
        val learned: Boolean = false,
    )

    private fun load(): Map<String, Entry> =
        prefs.getString(key(scope))?.let { runCatching { Json.decodeFromString(ENTRIES, it) }.getOrNull() } ?: emptyMap()

    private fun save(all: Map<String, Entry>) {
        if (all.isEmpty()) prefs.remove(key(scope)) else prefs.putString(key(scope), Json.encodeToString(ENTRIES, all))
    }

    public val actionIds: Set<String> get() = load().keys

    public fun entry(action: UUID): Entry? = load()[action.toString()]

    public fun update(
        action: UUID,
        change: (Entry) -> Entry,
    ) {
        val all = load()
        save(all + (action.toString() to change(all[action.toString()] ?: Entry())))
    }

    public fun clear(action: UUID): Unit = save(load() - action.toString())

    public companion object {
        private val ENTRIES = MapSerializer(String.serializer(), Entry.serializer())

        private fun key(scope: String) = "clearlist.inbox.choices.$scope"

        public fun removeAll(
            scope: String,
            prefs: PreferenceStore,
        ): Unit = prefs.remove(key(scope))
    }
}

/**
 * The parts of each action this person has answered, on this device, until the action is closed (iOS
 * `InboxBookingAnswers`): true for a part accepted.
 */
public class InboxBookingAnswers(
    private val prefs: PreferenceStore,
    public val scope: String,
) {
    private fun load(): Map<String, Map<String, Boolean>> =
        prefs.getString(key(scope))?.let { runCatching { Json.decodeFromString(ANSWERS, it) }.getOrNull() } ?: emptyMap()

    private fun save(all: Map<String, Map<String, Boolean>>) {
        if (all.isEmpty()) prefs.remove(key(scope)) else prefs.putString(key(scope), Json.encodeToString(ANSWERS, all))
    }

    public fun answers(action: String): Map<String, Boolean> = load()[action.lowercase()].orEmpty()

    /** The first answer to a part stands. */
    public fun record(
        action: String,
        part: String,
        accepted: Boolean,
    ) {
        val answers = answers(action)
        if (part in answers) return
        save(load() + (action.lowercase() to answers + (part to accepted)))
    }

    public fun clear(action: String): Unit = save(load() - action.lowercase())

    public companion object {
        private val ANSWERS = MapSerializer(String.serializer(), MapSerializer(String.serializer(), Boolean.serializer()))

        private fun key(scope: String) = "clearlist.inbox.bookingAnswers.$scope"

        public fun removeAll(
            scope: String,
            prefs: PreferenceStore,
        ): Unit = prefs.remove(key(scope))
    }
}

/** What the person usually chooses, for one account. On this device only: it holds senders and list ids. */
public class InboxLearningStore(
    private val prefs: PreferenceStore,
    public val scope: String,
) {
    public val state: DestinationLearningState
        get() = prefs.getString(key(scope))?.let(DestinationLearningState::decode) ?: DestinationLearningState()

    public fun save(state: DestinationLearningState): Unit = prefs.putString(key(scope), state.encode())

    /** What the "What I learned" card has said. */
    public var seen: InboxLearnedSeen
        get() {
            val root =
                prefs.getString(seenKey(scope))?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject
                    ?: return InboxLearnedSeen()
            val told = (root["told"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            return InboxLearnedSeen((root["dismissed"] as? JsonPrimitive)?.intOrNull, told)
        }
        set(value) {
            val fields = LinkedHashMap<String, JsonElement>()
            value.dismissed?.let { fields["dismissed"] = JsonPrimitive(it) }
            fields["told"] = JsonArray(value.told.map(::JsonPrimitive))
            prefs.putString(seenKey(scope), JsonObject(fields).toString())
        }

    public companion object {
        private fun key(scope: String) = "clearlist.inbox.learning.$scope"

        private fun seenKey(scope: String) = "clearlist.inbox.learnedCard.$scope"

        public fun removeAll(
            scope: String,
            prefs: PreferenceStore,
        ) {
            prefs.remove(key(scope))
            prefs.remove(seenKey(scope))
        }
    }
}
