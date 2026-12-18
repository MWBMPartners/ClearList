package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

// AI trip itineraries, the wire (AI trips A1; iOS ServicesTripAIWire.swift; API_CONTRACT §3.22-§3.28 and §3.30): the state
// object every AI trip RPC and every `trip-ai` Edge op answers with (exactly 13 keys, its Suggestion exactly 27), the bodies
// of the seven RPCs and the Edge ops, and the typed errors their refusals map to. Plain values, so tests and the store pass them
// around freely.
//
// • TIMESTAMPS are whole-second UTC `Z` both ways. A reply is read with [TripAiStamp.parse] (a fraction is tolerated and
//   dropped, never rounded up), and every request or cache write goes through [TripAiStamp.string].
// • IDS are lowercase in every request and every re-encoding.
// • UNKNOWN KEYS are ignored; a status the app doesn't know is kept as text and [TripAiSuggestion.isShown] hides the draft. One
//   undecodable suggestion is dropped from the state, never the whole state.

/** The fixed taxonomy (§3.3): the apps hold every label. */
public object TripAiTaxonomy {
    public val interests: List<String> = listOf("food", "culture", "history", "nature", "shopping", "nightlife", "relaxation")
    public val avoids: List<String> = listOf("crowds", "nightlife", "strenuous", "expensive", "long_walks")
    public val transports: List<String> = listOf("walk", "car", "taxi", "transit")
    public val paces: List<String> = listOf("relaxed", "balanced", "busy")
    public val budgets: List<String> = listOf("low", "medium", "high")
    public val travelModes: List<String> = listOf("walk", "drive", "transit")

    /** A run reads at most this many stops and days (§2.6 `MAX_RUN_NODES`, `MAX_RUN_DAYS`). */
    public const val MAX_SCOPE_STOPS: Int = 10
    public const val MAX_SCOPE_DAYS: Int = 7
    public const val MAX_ACCEPT_BATCH: Int = 24
    public const val MAX_DISCARD_BATCH: Int = 50
    public const val MAX_REPLACE_IDS: Int = 50
}

public enum class TripAiMode(
    public val raw: String,
) {
    SHARED("shared"),
    LOCAL("local"),
    ;

    public companion object {
        public fun from(raw: String?): TripAiMode? = entries.firstOrNull { it.raw == raw }
    }
}

public enum class TripAiRunStatus(
    public val raw: String,
) {
    QUESTIONS("questions"),
    GENERATING("generating"),
    READY("ready"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    EXPIRED("expired"),
    ;

    public companion object {
        public fun from(raw: String?): TripAiRunStatus? = entries.firstOrNull { it.raw == raw }
    }
}

public enum class TripAiStage(
    public val raw: String,
) {
    MODEL("model"),
    PLACES("places"),
    SCHEDULE("schedule"),
    PUBLISH("publish"),
    ;

    public companion object {
        public fun from(raw: String?): TripAiStage? = entries.firstOrNull { it.raw == raw }
    }
}

public enum class TripAiSuggestionStatus(
    public val raw: String,
) {
    SUGGESTED("suggested"),
    ACCEPTED("accepted"),
    DISCARDED("discarded"),
    SUPERSEDED("superseded"),
    ;

    public companion object {
        public fun from(raw: String?): TripAiSuggestionStatus? = entries.firstOrNull { it.raw == raw }
    }
}

public enum class TripAiValidation(
    public val raw: String,
) {
    CURRENT("current"),
    NEEDS_CHECKING("needs_checking"),
    STALE("stale"),
    ;

    public companion object {
        public fun from(raw: String?): TripAiValidation? = entries.firstOrNull { it.raw == raw }
    }
}

public enum class TripAiVote(
    public val raw: String,
) {
    YES("yes"),
    NO("no"),
    ;

    public companion object {
        public fun from(raw: String?): TripAiVote? = entries.firstOrNull { it.raw == raw }
    }
}

public enum class TripAiConsentMode(
    public val raw: String,
) {
    ONCE("once"),
    ALWAYS("always"),
}

/** A reply that doesn't have the shape of the contract. */
internal class TripAiDecodeException(
    message: String,
) : Exception(message)

/** Reads one JSON object as iOS's `Decodable`s read it: a key the type requires must be there, with its type. */
private class Fields(
    private val json: JsonObject,
) {
    private fun fail(key: String): Nothing = throw TripAiDecodeException("$key is missing or has the wrong type")

    private fun absent(key: String): Boolean = json[key].let { it == null || it is JsonNull }

    private fun primitive(
        key: String,
        string: Boolean,
    ): JsonPrimitive? = (json[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString == string }

    fun string(key: String): String = primitive(key, true)?.content ?: fail(key)

    fun stringOrNull(key: String): String? = if (absent(key)) null else string(key)

    fun bool(key: String): Boolean = primitive(key, false)?.booleanOrNull ?: fail(key)

    fun int(key: String): Int = primitive(key, false)?.intOrNull ?: fail(key)

    fun intOrNull(key: String): Int? = if (absent(key)) null else int(key)

    fun double(key: String): Double = primitive(key, false)?.doubleOrNull ?: fail(key)

    fun stamp(key: String): Instant = TripAiStamp.parse(string(key)) ?: fail(key)

    fun stampOrNull(key: String): Instant? = if (absent(key)) null else stamp(key)

    fun id(key: String): UUID = Ids.parse(string(key)) ?: fail(key)

    fun idOrNull(key: String): UUID? = if (absent(key)) null else id(key)

    fun obj(key: String): JsonObject = json[key] as? JsonObject ?: fail(key)

    fun objOrNull(key: String): JsonObject? = if (absent(key)) null else obj(key)

    fun array(key: String): JsonArray = json[key] as? JsonArray ?: fail(key)

    fun strings(key: String): List<String> = array(key).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: fail(key) }

    fun ids(key: String): List<UUID> = strings(key).map { Ids.parse(it) ?: fail(key) }
}

private fun stampJson(instant: Instant?): JsonElement = instant?.let { JsonPrimitive(TripAiStamp.string(it)) } ?: JsonNull

private fun idJson(id: UUID?): JsonElement = id?.let { JsonPrimitive(TripAiStamp.lower(it)) } ?: JsonNull

private fun stringJson(text: String?): JsonElement = text?.let(::JsonPrimitive) ?: JsonNull

// The state object (§3.22)

public data class TripAiPlace(
    val name: String,
    val address: String?,
    val lat: Double,
    val lng: Double,
    val tz: String?,
    val mapsId: String?,
) {
    public fun toJson(): JsonObject =
        JsonObject(
            mapOf(
                "name" to JsonPrimitive(name),
                "address" to stringJson(address),
                "lat" to JsonPrimitive(lat),
                "lng" to JsonPrimitive(lng),
                "tz" to stringJson(tz),
                "mapsId" to stringJson(mapsId),
            ),
        )

    /** The app's [Place] (the plan's place fields), as local apply stores it. */
    public val value: Place get() =
        Place(
            name = name,
            address = address,
            latitude = lat,
            longitude = lng,
            appleMapsId = mapsId,
            timeZoneId = tz,
        )

    internal companion object {
        fun from(json: JsonObject): TripAiPlace {
            val f = Fields(json)
            return TripAiPlace(
                f.string("name"),
                f.stringOrNull("address"),
                f.double("lat"),
                f.double("lng"),
                f.stringOrNull("tz"),
                f.stringOrNull("mapsId"),
            )
        }
    }
}

/** `{"listIds": […], "days": […]}`: what a run covers (a request's scope and `run.scope`). */
public data class TripAiScope(
    val listIds: List<UUID>,
    val days: List<String>,
) {
    public fun toJson(): JsonObject =
        JsonObject(
            mapOf(
                "listIds" to JsonArray(listIds.map { JsonPrimitive(TripAiStamp.lower(it)) }),
                "days" to JsonArray(days.map(::JsonPrimitive)),
            ),
        )

    /** The request's form: lowercase ids and each id or day once, in the order given. */
    public val body: JsonObject
        get() =
            JsonObject(
                mapOf(
                    "listIds" to JsonArray(listIds.distinct().map { JsonPrimitive(TripAiStamp.lower(it)) }),
                    "days" to JsonArray(days.distinct().map(::JsonPrimitive)),
                ),
            )

    internal companion object {
        fun from(json: JsonObject): TripAiScope = Fields(json).let { TripAiScope(it.ids("listIds"), it.strings("days")) }
    }
}

public data class TripAiConsent(
    val always: Boolean,
    val grantedAt: Instant?,
) {
    public fun toJson(): JsonObject = JsonObject(mapOf("always" to JsonPrimitive(always), "grantedAt" to stampJson(grantedAt)))

    internal companion object {
        fun from(json: JsonObject): TripAiConsent = Fields(json).let { TripAiConsent(it.bool("always"), it.stampOrNull("grantedAt")) }
    }
}

public data class TripAiRun(
    val id: UUID,
    /** A word of [TripAiRunStatus], or one this build doesn't know (shown as a run in progress of unknown kind). */
    val status: String,
    val stage: String? = null,
    val mine: Boolean,
    val requestedBy: UUID,
    val scope: TripAiScope? = null,
    val error: String? = null,
    /** Only the requester's own run carries it (the key is absent or null otherwise). */
    val consentExpiresAt: Instant? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    public val statusValue: TripAiRunStatus? get() = TripAiRunStatus.from(status)
    public val stageValue: TripAiStage? get() = TripAiStage.from(stage)
    public val isGenerating: Boolean get() = statusValue == TripAiRunStatus.GENERATING

    public fun toJson(): JsonObject {
        val fields =
            mutableMapOf(
                "id" to idJson(id),
                "status" to JsonPrimitive(status),
                "stage" to stringJson(stage),
                "mine" to JsonPrimitive(mine),
                "requestedBy" to idJson(requestedBy),
                "scope" to (scope?.toJson() ?: JsonNull),
                "error" to stringJson(error),
                "createdAt" to stampJson(createdAt),
                "updatedAt" to stampJson(updatedAt),
            )
        // Encoded only when set: someone else's run has none.
        if (consentExpiresAt != null) fields["consentExpiresAt"] = stampJson(consentExpiresAt)
        return JsonObject(fields)
    }

    internal companion object {
        fun from(json: JsonObject): TripAiRun {
            val f = Fields(json)
            return TripAiRun(
                id = f.id("id"),
                status = f.string("status"),
                stage = f.stringOrNull("stage"),
                mine = f.bool("mine"),
                requestedBy = f.id("requestedBy"),
                scope = f.objOrNull("scope")?.let(TripAiScope::from),
                error = f.stringOrNull("error"),
                consentExpiresAt = f.stampOrNull("consentExpiresAt"),
                createdAt = f.stamp("createdAt"),
                updatedAt = f.stamp("updatedAt"),
            )
        }
    }
}

public data class TripAiSuggestion(
    val id: UUID,
    val revision: Int = 1,
    /** The stop it sits on. */
    val listId: UUID,
    val name: String,
    val category: String = "culture",
    val dayDate: String? = null,
    val startAt: Instant? = null,
    val endAt: Instant? = null,
    val zone: String = "UTC",
    val place: TripAiPlace? = null,
    val reason: String = "",
    val travelMinutes: Int? = null,
    val travelMode: String = "walk",
    val transport: String = "walk",
    val routeSource: String? = null,
    val routeCheckedAt: Instant? = null,
    val validation: String = "current",
    val status: String = "suggested",
    val pollOpen: Boolean = false,
    val pollRevisedAt: Instant? = null,
    val interested: Int = 0,
    val notInterested: Int = 0,
    val myVote: String? = null,
    val acceptedItemId: UUID? = null,
    val decidedBy: UUID? = null,
    val decidedAt: Instant? = null,
    val createdAt: Instant,
) {
    public val statusValue: TripAiSuggestionStatus? get() = TripAiSuggestionStatus.from(status)
    public val validationValue: TripAiValidation? get() = TripAiValidation.from(validation)
    public val myVoteValue: TripAiVote? get() = TripAiVote.from(myVote)

    /** A build hides a draft whose status it doesn't know (§3.1), and `superseded` ones never come. */
    public val isShown: Boolean get() = statusValue != null && statusValue != TripAiSuggestionStatus.SUPERSEDED
    public val isTimed: Boolean get() = startAt != null

    public fun toJson(): JsonObject =
        JsonObject(
            mapOf(
                "id" to idJson(id),
                "revision" to JsonPrimitive(revision),
                "listId" to idJson(listId),
                "name" to JsonPrimitive(name),
                "category" to JsonPrimitive(category),
                "dayDate" to stringJson(dayDate),
                "startAt" to stampJson(startAt),
                "endAt" to stampJson(endAt),
                "zone" to JsonPrimitive(zone),
                "place" to (place?.toJson() ?: JsonNull),
                "reason" to JsonPrimitive(reason),
                "travelMinutes" to (travelMinutes?.let(::JsonPrimitive) ?: JsonNull),
                "travelMode" to JsonPrimitive(travelMode),
                "transport" to JsonPrimitive(transport),
                "routeSource" to stringJson(routeSource),
                "routeCheckedAt" to stampJson(routeCheckedAt),
                "validation" to JsonPrimitive(validation),
                "status" to JsonPrimitive(status),
                "pollOpen" to JsonPrimitive(pollOpen),
                "pollRevisedAt" to stampJson(pollRevisedAt),
                "interested" to JsonPrimitive(interested),
                "notInterested" to JsonPrimitive(notInterested),
                "myVote" to stringJson(myVote),
                "acceptedItemId" to idJson(acceptedItemId),
                "decidedBy" to idJson(decidedBy),
                "decidedAt" to stampJson(decidedAt),
                "createdAt" to stampJson(createdAt),
            ),
        )

    public companion object {
        /** The contract's 27 keys, in its order. */
        public val KEYS: List<String> =
            listOf(
                "id",
                "revision",
                "listId",
                "name",
                "category",
                "dayDate",
                "startAt",
                "endAt",
                "zone",
                "place",
                "reason",
                "travelMinutes",
                "travelMode",
                "transport",
                "routeSource",
                "routeCheckedAt",
                "validation",
                "status",
                "pollOpen",
                "pollRevisedAt",
                "interested",
                "notInterested",
                "myVote",
                "acceptedItemId",
                "decidedBy",
                "decidedAt",
                "createdAt",
            )

        internal fun from(json: JsonObject): TripAiSuggestion {
            val f = Fields(json)
            return TripAiSuggestion(
                id = f.id("id"),
                revision = f.int("revision"),
                listId = f.id("listId"),
                name = f.string("name"),
                category = f.string("category"),
                dayDate = f.stringOrNull("dayDate"),
                startAt = f.stampOrNull("startAt"),
                endAt = f.stampOrNull("endAt"),
                zone = f.string("zone"),
                place = f.objOrNull("place")?.let(TripAiPlace::from),
                reason = f.string("reason"),
                travelMinutes = f.intOrNull("travelMinutes"),
                travelMode = f.string("travelMode"),
                transport = f.string("transport"),
                routeSource = f.stringOrNull("routeSource"),
                routeCheckedAt = f.stampOrNull("routeCheckedAt"),
                validation = f.string("validation"),
                status = f.string("status"),
                pollOpen = f.bool("pollOpen"),
                pollRevisedAt = f.stampOrNull("pollRevisedAt"),
                interested = f.int("interested"),
                notInterested = f.int("notInterested"),
                myVote = f.stringOrNull("myVote"),
                acceptedItemId = f.idOrNull("acceptedItemId"),
                decidedBy = f.idOrNull("decidedBy"),
                decidedAt = f.stampOrNull("decidedAt"),
                createdAt = f.stamp("createdAt"),
            )
        }
    }
}

public data class TripAiState(
    val tripId: UUID,
    val mode: TripAiMode,
    val available: Boolean = true,
    val policyVersion: Int = 1,
    val isOwner: Boolean = true,
    val canManage: Boolean = true,
    val ownerId: UUID,
    val adminIds: List<UUID> = emptyList(),
    val memberCount: Int = 1,
    val consent: TripAiConsent = TripAiConsent(always = false, grantedAt = null),
    val run: TripAiRun? = null,
    val suggestions: List<TripAiSuggestion> = emptyList(),
    val serverTime: Instant,
) {
    /** "Haven't voted" (§3.22): the members who haven't voted on this draft's current revision. */
    public fun notVoted(draft: TripAiSuggestion): Int = maxOf(0, memberCount - draft.interested - draft.notInterested)

    /** The drafts a screen shows: known statuses, never `superseded`. */
    public val shownSuggestions: List<TripAiSuggestion> get() = suggestions.filter { it.isShown }

    /** Whether a poll is open on a suggested draft. */
    public val polling: Boolean get() = suggestions.any { it.pollOpen && it.statusValue == TripAiSuggestionStatus.SUGGESTED }

    /** This state with [draft] in place of the one with its id (a vote's or a poll's reply is one Suggestion). */
    public fun replacing(draft: TripAiSuggestion): TripAiState =
        copy(suggestions = suggestions.map { if (it.id == draft.id) draft else it })

    public fun toJson(): JsonObject =
        JsonObject(
            mapOf(
                "tripId" to idJson(tripId),
                "mode" to JsonPrimitive(mode.raw),
                "available" to JsonPrimitive(available),
                "policyVersion" to JsonPrimitive(policyVersion),
                "isOwner" to JsonPrimitive(isOwner),
                "canManage" to JsonPrimitive(canManage),
                "ownerId" to idJson(ownerId),
                "adminIds" to JsonArray(adminIds.map(::idJson)),
                "memberCount" to JsonPrimitive(memberCount),
                "consent" to consent.toJson(),
                "run" to (run?.toJson() ?: JsonNull),
                "suggestions" to JsonArray(suggestions.map { it.toJson() }),
                "serverTime" to stampJson(serverTime),
            ),
        )

    public companion object {
        /** The contract's 13 keys, in its order. */
        public val KEYS: List<String> =
            listOf(
                "tripId",
                "mode",
                "available",
                "policyVersion",
                "isOwner",
                "canManage",
                "ownerId",
                "adminIds",
                "memberCount",
                "consent",
                "run",
                "suggestions",
                "serverTime",
            )

        /** The state of one JSON object; throws [TripAiError.MalformedReply] when a required key is missing or mistyped. */
        public fun from(json: JsonObject): TripAiState =
            try {
                decode(json)
            } catch (_: TripAiDecodeException) {
                throw TripAiError.MalformedReply
            }

        internal fun decode(json: JsonObject): TripAiState {
            val f = Fields(json)
            val modeWord = f.string("mode")
            val mode = TripAiMode.from(modeWord) ?: throw TripAiDecodeException("mode is $modeWord")
            return TripAiState(
                tripId = f.id("tripId"),
                mode = mode,
                available = f.bool("available"),
                policyVersion = f.int("policyVersion"),
                isOwner = f.bool("isOwner"),
                canManage = f.bool("canManage"),
                ownerId = f.id("ownerId"),
                adminIds = f.ids("adminIds"),
                memberCount = f.int("memberCount"),
                consent = TripAiConsent.from(f.obj("consent")),
                run = f.objOrNull("run")?.let(TripAiRun::from),
                // A draft this build can't read is dropped, never the whole state (a newer server may add shapes).
                suggestions =
                    f.array("suggestions").mapNotNull { element ->
                        try {
                            (element as? JsonObject)?.let(TripAiSuggestion::from)
                        } catch (_: TripAiDecodeException) {
                            null
                        }
                    },
                serverTime = f.stamp("serverTime"),
            )
        }
    }
}

// Other replies

/** `{"questions": {"interests": […], "avoid": […]}}`: the server's ordered ids (§3.30). */
public data class TripAiQuestions(
    val interests: List<String>,
    val avoid: List<String>,
)

public data class TripAiConflict(
    val suggestionId: UUID,
    /** `overlap`, `travel`, `outside_stop`, `stop_gone`, `revision_changed` or `not_suggested`. */
    val reason: String,
)

/** `clearlist_set_trip_admin`'s reply. */
public data class TripAiAdmins(
    val tripId: UUID,
    val adminIds: List<UUID>,
    val memberRole: String,
)

/** A decision's item: a draft and the revision the person saw. */
public data class TripAiItem(
    val suggestionId: UUID,
    val revision: Int,
) {
    public val json: JsonObject
        get() = JsonObject(mapOf("suggestionId" to JsonPrimitive(TripAiStamp.lower(suggestionId)), "revision" to JsonPrimitive(revision)))
}

/** The nine keys of §3.3, every one required by the server. */
public data class TripAiPreferences(
    val interests: List<String>,
    val transport: List<String>,
    val pace: String,
    val budget: String,
    val startHour: Int,
    val endHour: Int,
    val maxWalkMinutes: Int,
    val avoid: List<String>,
    val children: Boolean = false,
    val stepFree: Boolean = false,
    val meals: Boolean = false,
) {
    public val body: JsonObject
        get() =
            JsonObject(
                mapOf(
                    "interests" to JsonArray(interests.map(::JsonPrimitive)),
                    "transport" to JsonArray(transport.map(::JsonPrimitive)),
                    "pace" to JsonPrimitive(pace),
                    "budget" to JsonPrimitive(budget),
                    "startHour" to JsonPrimitive(startHour),
                    "endHour" to JsonPrimitive(endHour),
                    "maxWalkMinutes" to JsonPrimitive(maxWalkMinutes),
                    "avoid" to JsonArray(avoid.map(::JsonPrimitive)),
                    "needs" to
                        JsonObject(
                            mapOf(
                                "children" to JsonPrimitive(children),
                                "stepFree" to JsonPrimitive(stepFree),
                                "meals" to JsonPrimitive(meals),
                            ),
                        ),
                ),
            )

    /** Whether the server would take it (`invalid_preferences` otherwise): the bounds of §3.3. */
    public val isValid: Boolean
        get() {
            fun distinct(
                list: List<String>,
                allowed: List<String>,
                count: IntRange,
            ): Boolean = list.size in count && list.toSet().size == list.size && list.all(allowed::contains)
            return distinct(interests, TripAiTaxonomy.interests, 1..7) &&
                distinct(transport, TripAiTaxonomy.transports, 1..4) &&
                pace in TripAiTaxonomy.paces &&
                budget in TripAiTaxonomy.budgets &&
                startHour in 6..20 &&
                endHour in (startHour + 2)..23 &&
                maxWalkMinutes in 0..240 &&
                maxWalkMinutes % 15 == 0 &&
                distinct(avoid, TripAiTaxonomy.avoids, 0..5)
        }
}

/**
 * `edit`'s `changes`: only what the person changed. The time group goes all together (`dayDate`, `startAt`, `endAt`, each
 * possibly null: all null makes an Idea, a day alone an untimed plan on that day).
 */
public data class TripAiChanges(
    val name: String? = null,
    val listId: UUID? = null,
    val travelMode: String? = null,
    val time: Time? = null,
) {
    public data class Time(
        val dayDate: String?,
        val startAt: Instant?,
        val endAt: Instant?,
    )

    public val isEmpty: Boolean get() = name == null && listId == null && travelMode == null && time == null

    public val body: JsonObject
        get() {
            val out = linkedMapOf<String, JsonElement>()
            name?.let { out["name"] = JsonPrimitive(it) }
            listId?.let { out["listId"] = JsonPrimitive(TripAiStamp.lower(it)) }
            travelMode?.let { out["travelMode"] = JsonPrimitive(it) }
            if (time != null) {
                out["dayDate"] = stringJson(time.dayDate)
                out["startAt"] = stampJson(time.startAt)
                out["endAt"] = stampJson(time.endAt)
            }
            return JsonObject(out)
        }
}

// Errors (§3.2, §3.30)

/** Why a call didn't give its answer: a refusal's code and hint, or trouble reaching the server. */
public sealed class TripAiError : Exception() {
    // PostgREST (§3.2)

    /** `PGRST202`: the server lacks the feature; hide every AI control. */
    public data object Unavailable : TripAiError()

    public data object Forbidden : TripAiError()

    public data object AccountUnavailable : TripAiError()

    public data object AdminsOnly : TripAiError()

    /** `42501 owner_only` (`20261217120000`): a delegated admin may only step down; the owner appoints and removes admins. */
    public data object OwnerOnly : TripAiError()

    public data object InvalidRequest : TripAiError()

    public data object RevisionChanged : TripAiError()

    public data object NotSuggested : TripAiError()

    public data object PollClosed : TripAiError()

    public data object LocalDraft : TripAiError()

    public data object NotRestorable : TripAiError()

    public data object Owner : TripAiError()

    public data object NotMember : TripAiError()

    public data object NotTrip : TripAiError()

    public data object TooMany : TripAiError()

    // Edge (§3.30)

    public data object InvalidBody : TripAiError()

    public data object BodyTooLarge : TripAiError()

    public data object ConsentRequired : TripAiError()

    /** Another admin's run is live; [state] is theirs (null when the reply's was unreadable). */
    public data class RunActive(
        val state: TripAiState?,
    ) : TripAiError()

    public data class Conflict(
        val conflicts: List<TripAiConflict>,
    ) : TripAiError()

    public data object TripChanged : TripAiError()

    public data object InvalidSnapshot : TripAiError()

    public data object SnapshotRequired : TripAiError()

    public data object SnapshotNotAllowed : TripAiError()

    public data object InvalidPreferences : TripAiError()

    public data object RunNotFound : TripAiError()

    public data class ScopeInvalid(
        val reason: String?,
    ) : TripAiError()

    public data class TripIncomplete(
        val listIds: List<UUID>,
    ) : TripAiError()

    public data class ChecksRequired(
        val suggestionIds: List<UUID>,
    ) : TripAiError()

    public data class RateLimited(
        val retryAfter: Int?,
    ) : TripAiError()

    public data class GenerationUnavailable(
        val retryAfter: Int?,
    ) : TripAiError()

    public data class BudgetExhausted(
        val retryAfter: Int?,
    ) : TripAiError()

    // Transport and anything else

    public data object Unauthorized : TripAiError()

    public data object Offline : TripAiError()

    public data object Cancelled : TripAiError()

    public data class Server(
        val status: Int,
    ) : TripAiError()

    public data object MalformedReply : TripAiError()

    public data class Unknown(
        val status: Int,
        val code: String?,
    ) : TripAiError()

    /** What the person reads. */
    override val message: String get() = TripAiText.message(this)

    /** The apps refresh the state after a refusal instead of retrying (§3.2); not after trouble reaching the server. */
    public val refreshesState: Boolean
        get() =
            when (this) {
                Unavailable, Unauthorized, Offline, Cancelled, is Server, MalformedReply, is Unknown, AccountUnavailable,
                InvalidBody, BodyTooLarge, is RateLimited, is GenerationUnavailable, is BudgetExhausted, InvalidPreferences,
                InvalidSnapshot, SnapshotRequired, SnapshotNotAllowed,
                -> false
                else -> true
            }

    public companion object {
        /** A refusal's reply, PostgREST (`{code, message, details, hint}`) or the Edge function (`{error, code, …}`). */
        public fun from(
            status: Int,
            body: String,
        ): TripAiError {
            val obj = parseObject(body)
            val code = (obj["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (status == 401) return Unauthorized
            if (code != null && isPostgrest(code)) {
                return fromPostgrest(status, code, string(obj, "message").orEmpty(), string(obj, "hint"))
            }
            if (code != null) return fromEdge(status, code, obj)
            return if (status >= SERVER_ERROR) Server(status) else Unknown(status, null)
        }

        /** A request that never got an answer. */
        public fun from(thrown: Throwable): TripAiError =
            when (thrown) {
                is TripAiError -> thrown
                is CancellationException -> Cancelled
                is IOException -> Offline
                is SupabaseError.NotAuthenticated -> Unauthorized
                else -> Offline
            }

        private const val SERVER_ERROR = 500

        private fun parseObject(body: String): JsonObject =
            try {
                SyncJson.parseToJsonElement(body) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            } ?: JsonObject(emptyMap())

        private fun string(
            obj: JsonObject,
            key: String,
        ): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** SQLSTATEs are five characters of capitals and digits; PostgREST's own codes start `PGRST`. */
        private fun isPostgrest(code: String): Boolean =
            code.startsWith("PGRST") || (code.length == 5 && code.all { it in 'A'..'Z' || it in '0'..'9' })

        private fun fromPostgrest(
            status: Int,
            code: String,
            message: String,
            hint: String?,
        ): TripAiError =
            when {
                code == "PGRST202" -> Unavailable
                code == "42501" ->
                    when {
                        hint == "account_unavailable" -> AccountUnavailable
                        message.startsWith("Only trip admins") -> AdminsOnly
                        hint == "owner_only" -> OwnerOnly
                        else -> Forbidden
                    }
                code == "22023" -> InvalidRequest
                code == "23514" && message.startsWith("clearlist_trip_ai: ") ->
                    when (hint) {
                        "revision_changed" -> RevisionChanged
                        "not_suggested" -> NotSuggested
                        "poll_closed" -> PollClosed
                        "local_draft" -> LocalDraft
                        "not_restorable" -> NotRestorable
                        "owner" -> Owner
                        "not_member" -> NotMember
                        "not_trip" -> NotTrip
                        "too_many" -> TooMany
                        else -> Unknown(status, hint ?: code)
                    }
                else -> if (status >= SERVER_ERROR) Server(status) else Unknown(status, code)
            }

        private fun fromEdge(
            status: Int,
            code: String,
            obj: JsonObject,
        ): TripAiError {
            fun ids(key: String): List<UUID> =
                (obj[key] as? JsonArray)
                    ?.mapNotNull {
                        (it as? JsonPrimitive)
                            ?.takeIf { p ->
                                p.isString
                            }?.content
                            ?.let(Ids::parse)
                    }.orEmpty()

            fun retry(): Int? = (obj["retryAfter"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.toInt()
            return when (code) {
                "invalid_body" -> InvalidBody
                "body_too_large" -> BodyTooLarge
                "account_unavailable" -> AccountUnavailable
                "forbidden" -> Forbidden
                "consent_required" -> ConsentRequired
                "run_active" ->
                    RunActive(
                        (obj["state"] as? JsonObject)?.let {
                            try {
                                TripAiState.decode(it)
                            } catch (_: TripAiDecodeException) {
                                null
                            }
                        },
                    )
                "conflict" ->
                    Conflict(
                        (obj["conflicts"] as? JsonArray).orEmpty().mapNotNull { row ->
                            val fields = row as? JsonObject ?: return@mapNotNull null
                            val id = string(fields, "suggestionId")?.let(Ids::parse) ?: return@mapNotNull null
                            val reason = string(fields, "reason") ?: return@mapNotNull null
                            TripAiConflict(id, reason)
                        },
                    )
                "trip_changed" -> TripChanged
                "invalid_request" -> InvalidRequest
                "invalid_snapshot" -> InvalidSnapshot
                "snapshot_required" -> SnapshotRequired
                "snapshot_not_allowed" -> SnapshotNotAllowed
                "invalid_preferences" -> InvalidPreferences
                "run_not_found" -> RunNotFound
                "scope_invalid" -> ScopeInvalid(string(obj, "reason"))
                "trip_incomplete" -> TripIncomplete(ids("listIds"))
                "checks_required" -> ChecksRequired(ids("suggestionIds"))
                "rate_limited" -> RateLimited(retry())
                "generation_unavailable" -> GenerationUnavailable(retry())
                "budget_exhausted" -> BudgetExhausted(retry())
                else -> if (status >= SERVER_ERROR) Server(status) else Unknown(status, code)
            }
        }
    }
}

// Paths and bodies

public object TripAiWire {
    public const val STATE_PATH: String = "/rest/v1/rpc/clearlist_trip_ai_state"
    public const val VOTE_PATH: String = "/rest/v1/rpc/clearlist_trip_ai_vote"
    public const val POLL_PATH: String = "/rest/v1/rpc/clearlist_trip_ai_poll"
    public const val DISCARD_PATH: String = "/rest/v1/rpc/clearlist_trip_ai_discard"
    public const val RESTORE_PATH: String = "/rest/v1/rpc/clearlist_trip_ai_restore"
    public const val REVOKE_PATH: String = "/rest/v1/rpc/clearlist_trip_ai_revoke_consent"
    public const val ADMIN_PATH: String = "/rest/v1/rpc/clearlist_set_trip_admin"
    public const val EDGE_PATH: String = "/functions/v1/trip-ai"
    public const val ZERO_ID: String = "00000000-0000-0000-0000-000000000000"

    public fun lower(id: UUID): String = TripAiStamp.lower(id)

    // RPC bodies (§3.22-§3.28): exactly the contract's parameters, no caller id.

    public fun stateBody(trip: UUID): JsonObject = buildJsonObject { put("p_trip", lower(trip)) }

    public val probeBody: JsonObject = buildJsonObject { put("p_trip", ZERO_ID) }

    public fun voteBody(
        suggestion: UUID,
        revision: Int,
        value: TripAiVote?,
    ): JsonObject =
        buildJsonObject {
            put("p_suggestion", lower(suggestion))
            put("p_revision", revision)
            put("p_value", value?.let { JsonPrimitive(it.raw) } ?: JsonNull)
        }

    public fun pollBody(
        suggestion: UUID,
        revision: Int,
        open: Boolean,
    ): JsonObject =
        buildJsonObject {
            put("p_suggestion", lower(suggestion))
            put("p_revision", revision)
            put("p_open", open)
        }

    public fun discardBody(items: List<TripAiItem>): JsonObject = buildJsonObject { put("p_items", JsonArray(items.map { it.json })) }

    public fun restoreBody(
        suggestion: UUID,
        revision: Int,
    ): JsonObject =
        buildJsonObject {
            put("p_suggestion", lower(suggestion))
            put("p_revision", revision)
        }

    public fun revokeBody(trip: UUID): JsonObject = buildJsonObject { put("p_trip", lower(trip)) }

    public fun adminBody(
        trip: UUID,
        member: UUID,
        enabled: Boolean,
    ): JsonObject =
        buildJsonObject {
            put("p_trip", lower(trip))
            put("p_member", lower(member))
            put("p_enabled", enabled)
        }

    // Edge bodies (§3.30): every body has `op` and `tripId`; unknown keys are refused, so only what an op takes.

    /**
     * `localSnapshot` joins only when given: `consent` and `cancel` have no parameter for it, and a shared trip sends none (the
     * store decides from `state.mode`).
     */
    public fun edgeBody(
        op: String,
        trip: UUID,
        fields: Map<String, JsonElement> = emptyMap(),
        localSnapshot: JsonObject? = null,
    ): JsonObject {
        val body = LinkedHashMap(fields)
        body["op"] = JsonPrimitive(op)
        body["tripId"] = JsonPrimitive(lower(trip))
        if (localSnapshot != null) body["localSnapshot"] = localSnapshot
        return JsonObject(body)
    }

    public fun consentBody(
        trip: UUID,
        mode: TripAiConsentMode,
    ): JsonObject = edgeBody("consent", trip, mapOf("mode" to JsonPrimitive(mode.raw)))

    public fun questionsBody(
        trip: UUID,
        run: UUID,
        scope: TripAiScope,
        localSnapshot: JsonObject?,
    ): JsonObject = edgeBody("questions", trip, mapOf("runId" to JsonPrimitive(lower(run)), "scope" to scope.body), localSnapshot)

    public fun generateBody(
        trip: UUID,
        run: UUID,
        preferences: TripAiPreferences,
        replaceIds: List<UUID>,
        localSnapshot: JsonObject?,
    ): JsonObject {
        val fields = linkedMapOf<String, JsonElement>("runId" to JsonPrimitive(lower(run)), "preferences" to preferences.body)
        if (replaceIds.isNotEmpty()) fields["replaceIds"] = JsonArray(replaceIds.distinct().map { JsonPrimitive(lower(it)) })
        return edgeBody("generate", trip, fields, localSnapshot)
    }

    public fun cancelBody(
        trip: UUID,
        run: UUID,
    ): JsonObject = edgeBody("cancel", trip, mapOf("runId" to JsonPrimitive(lower(run))))

    public fun acceptBody(
        trip: UUID,
        items: List<TripAiItem>,
        acknowledgeChecks: Boolean,
        localSnapshot: JsonObject?,
    ): JsonObject {
        val fields = linkedMapOf<String, JsonElement>("items" to JsonArray(items.map { it.json }))
        if (acknowledgeChecks) fields["acknowledgeChecks"] = JsonPrimitive(true)
        return edgeBody("accept", trip, fields, localSnapshot)
    }

    public fun editBody(
        trip: UUID,
        suggestion: UUID,
        revision: Int,
        changes: TripAiChanges,
        acknowledgeChecks: Boolean,
        localSnapshot: JsonObject?,
    ): JsonObject {
        val fields =
            linkedMapOf<String, JsonElement>(
                "suggestionId" to JsonPrimitive(lower(suggestion)),
                "revision" to JsonPrimitive(revision),
                "changes" to changes.body,
            )
        if (acknowledgeChecks) fields["acknowledgeChecks"] = JsonPrimitive(true)
        return edgeBody("edit", trip, fields, localSnapshot)
    }

    // Replies

    private fun element(body: String): JsonElement =
        try {
            SyncJson.parseToJsonElement(body)
        } catch (_: IllegalArgumentException) {
            throw TripAiError.MalformedReply
        }

    private fun objectOf(body: String): JsonObject = element(body) as? JsonObject ?: throw TripAiError.MalformedReply

    public fun state(body: String): TripAiState = TripAiState.from(objectOf(body))

    public fun suggestion(body: String): TripAiSuggestion =
        try {
            TripAiSuggestion.from(objectOf(body))
        } catch (_: TripAiDecodeException) {
            throw TripAiError.MalformedReply
        }

    public fun questions(body: String): TripAiQuestions {
        val questions = objectOf(body)["questions"] as? JsonObject ?: throw TripAiError.MalformedReply
        return try {
            val fields = Fields(questions)
            TripAiQuestions(fields.strings("interests"), fields.strings("avoid"))
        } catch (_: TripAiDecodeException) {
            throw TripAiError.MalformedReply
        }
    }

    /** `acceptedItemIds`: suggestion id → the new plan's id. */
    public fun acceptedItemIds(body: String): Map<UUID, UUID> {
        val map = objectOf(body)["acceptedItemIds"] as? JsonObject ?: throw TripAiError.MalformedReply
        val out = LinkedHashMap<UUID, UUID>()
        for ((key, value) in map) {
            val suggestion = Ids.parse(key)
            val item = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(Ids::parse)
            if (suggestion == null || item == null) throw TripAiError.MalformedReply
            out[suggestion] = item
        }
        return out
    }

    public fun revoked(body: String): Boolean =
        (objectOf(body)["revoked"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: throw TripAiError.MalformedReply

    public fun admins(body: String): TripAiAdmins =
        try {
            val fields = Fields(objectOf(body))
            TripAiAdmins(fields.id("tripId"), fields.ids("adminIds"), fields.string("memberRole"))
        } catch (_: TripAiDecodeException) {
            throw TripAiError.MalformedReply
        }

    /**
     * The availability probe's answer (§3.22): 200, or 403 `42501` (a refusal means the function exists), is present; 404
     * `PGRST202` is absent; anything else is inconclusive (null).
     */
    public fun availability(
        status: Int,
        body: String,
    ): Boolean? {
        if (status in 200..299) return true
        return when (TripAiError.from(status, body)) {
            TripAiError.Unavailable -> false
            TripAiError.Forbidden, TripAiError.AdminsOnly, TripAiError.OwnerOnly, TripAiError.AccountUnavailable,
            TripAiError.InvalidRequest,
            -> true
            else -> null
        }
    }
}
