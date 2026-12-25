package com.mwbm.clearlist.core.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Ask ClearList's server calls (ClearList V2 P5-1; API_CONTRACT §17; iOS ServicesAskClient.swift): `POST
// /functions/v1/assistant` through [SupabaseRest.billRequest], so every call carries the person's session. Nothing here logs:
// questions and answers are never written anywhere. A proposal is kept as the JSON the server sent, because approving sends it
// back unchanged.

/** The one call; a test's fake answers it. */
public fun interface AskTransport {
    public suspend fun post(
        body: JsonObject,
        timeout: Duration,
    ): HttpResponse
}

public class SupabaseAskTransport(
    private val rest: SupabaseRest,
) : AskTransport {
    override suspend fun post(
        body: JsonObject,
        timeout: Duration,
    ): HttpResponse = rest.billRequest("/functions/v1/assistant", "POST", body, timeout = timeout)
}

// Reading JSON

private fun JsonElement?.child(key: String): JsonElement? = (this as? JsonObject)?.get(key)

private val JsonElement?.string: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private val JsonElement?.bool: Boolean? get() = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private val JsonElement?.int: Int? get() = (this as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

private val JsonElement?.strings: List<String> get() = (this as? JsonArray)?.mapNotNull { it.string }.orEmpty()

// Wire types

public data class AskStatus(
    val available: Boolean,
    val consent: Boolean,
    val consentVersion: Int,
)

/** A record as a proposal names it. */
public data class AskBound(
    val type: String,
    val id: String,
    val revision: String,
    val shared: Boolean,
) {
    public val json: JsonObject
        get() =
            buildJsonObject {
                put("type", type)
                put("id", id)
                put("revision", revision)
                put("shared", shared)
            }

    public companion object {
        public fun from(json: JsonElement?): AskBound? =
            AskBound(
                type = json.child("type").string ?: return null,
                id = json.child("id").string ?: return null,
                revision = json.child("revision").string ?: return null,
                shared = json.child("shared").bool ?: return null,
            )
    }
}

/** One proposed change, held as it came. */
public data class AskProposal(
    val raw: JsonObject,
) {
    public val action: String get() = raw["action"].string.orEmpty()
    public val target: AskBound? get() = AskBound.from(raw["target"])
    public val risk: String? get() = raw["risk"].string
    public val needsApproval: Boolean get() = raw["needsApproval"].bool != false

    public fun text(name: String): String? = raw["params"].child(name).string

    public fun lines(name: String): List<String> = raw["params"].child(name).strings

    public fun ref(name: String): AskBound? = AskBound.from(raw["params"].child(name))

    /** The same proposal with these fields. An empty optional field goes back as the server sent it: null or []. */
    public fun withParams(changes: Map<String, JsonElement>): AskProposal =
        AskProposal(JsonObject(raw + ("params" to JsonObject((raw["params"] as? JsonObject).orEmpty() + changes))))

    /** The same proposal for the target as it stands now. */
    public fun withTargetRevision(revision: String): AskProposal {
        val current = target ?: return this
        return AskProposal(JsonObject(raw + ("target" to current.copy(revision = revision).json)))
    }
}

public data class AskFact(
    val name: String,
    val value: String,
    val source: String,
    val quote: String,
)

public data class AskResult(
    val requestId: String,
    val kind: String,
    val text: String,
    val facts: List<AskFact> = emptyList(),
    val proposals: List<AskProposal> = emptyList(),
    val missing: List<String> = emptyList(),
    val contradictions: List<String> = emptyList(),
    val sources: List<String> = emptyList(),
    /** One for each proposal, null for one that only reads. */
    val approvals: List<String?> = emptyList(),
)

public data class AskApproval(
    val state: String,
    val undo: String?,
    val key: String,
)

public data class AskUndone(
    val state: String,
    val kept: Int,
)

/** A record as the request sends it. */
public data class AskWireRecord(
    val ref: String,
    val type: String,
    val id: String,
    val revision: String,
    val shared: Boolean,
    val title: String,
    val lines: List<String>,
)

/** A list as `lists` sends it (§17.9). [own]: null for a shared one, which the server reads itself. */
public data class ListToRead(
    val id: String,
    val name: String,
    val own: Own? = null,
) {
    public data class Own(
        val kind: String,
        val items: List<String>,
    )

    internal val json: JsonObject
        get() =
            buildJsonObject {
                put("id", id)
                if (own == null) {
                    put("own", JsonNull)
                } else {
                    put(
                        "own",
                        buildJsonObject {
                            put("name", cut(name))
                            put("kind", own.kind)
                            putJsonArray("items") { own.items.forEach { add(cut(it)) } }
                        },
                    )
                }
            }

    public companion object {
        public const val MAX_ITEMS: Int = 12
        private const val MAX_LENGTH = 120

        /** At most [MAX_LENGTH] UTF-16 units, as the server counts them, never half a pair. */
        internal fun cut(text: String): String =
            if (text.length <= MAX_LENGTH) {
                text
            } else {
                text.take(if (text[MAX_LENGTH - 1].isHighSurrogate()) MAX_LENGTH - 1 else MAX_LENGTH)
            }
    }
}

/** What the server said of one list. [words] null: it wasn't read. [isMissing]: the server has no such list. */
public data class ListAnswer(
    val words: List<String>?,
    val isMissing: Boolean = false,
)

/**
 * `lists_status` (§20). [agreed]: the version of the live agreement; the switch is on at 2 or more. [menu]: the server reads
 * captures with a menu of lists. [locks]: "private" or "open" by list id; null when the server didn't say.
 */
public data class ListsStatus(
    val available: Boolean,
    val consent: Boolean,
    val consentVersion: Int,
    val agreed: Int? = null,
    val menu: Boolean = false,
    val locks: Map<String, String>? = null,
)

/** A list in the menu the reading is given (§20): never a private one, and never an item name. */
public data class MenuList(
    val id: String,
    val name: String,
    val kind: String,
    val words: List<String>,
    val shared: Boolean,
) {
    internal val json: JsonObject
        get() =
            buildJsonObject {
                put("id", id)
                put("name", ListToRead.cut(name))
                put("kind", kind)
                putJsonArray("words") { words.forEach { add(it) } }
                put("shared", shared)
            }

    public companion object {
        public const val MAX_LISTS: Int = 60
        public const val RESEND_AFTER_DAYS: Int = 30
        public val KINDS: Set<String> = setOf("grocery", "todo", "packing", "gift", "general")
    }
}

// Failures (§17.6)

public sealed class AskFailure : Exception() {
    /** No network, no such function, or an answer that can't be read. */
    public data object Unreachable : AskFailure()

    public data object SignedOut : AskFailure()

    public data object Unavailable : AskFailure()

    public data class ConsentRequired(
        val version: Int?,
    ) : AskFailure()

    public data object AccountUnavailable : AskFailure()

    public data object NotFound : AskFailure()

    public data object ApprovalExpired : AskFailure()

    public data object UndoExpired : AskFailure()

    public data object InProgress : AskFailure()

    public data object AlreadyAnswered : AskFailure()

    public data object TooLarge : AskFailure()

    public data object ListNotPicked : AskFailure()

    public data object CannotSend : AskFailure()

    public data object NoAnswer : AskFailure()

    public data object LimitReached : AskFailure()

    public data class RateLimited(
        val seconds: Int?,
    ) : AskFailure()

    public data object Paused : AskFailure()

    public data object TryAgain : AskFailure()

    /** `invalid_body`, `invalid_request` and anything unknown: a mistake of ours. */
    public data object Rejected : AskFailure()

    /** Ask goes from the screen until `status` says it is there again. */
    public val hidesAsk: Boolean get() = this == Unavailable || this == AccountUnavailable

    public enum class Retry { SAME_QUESTION, NEW_QUESTION, NONE }

    /** What "try again" means for a question that failed. `commandId` stays for one that may still be answered. */
    public val retry: Retry
        get() =
            when (this) {
                Unreachable, TryAgain, InProgress, is RateLimited, Paused, SignedOut -> Retry.SAME_QUESTION
                AlreadyAnswered -> Retry.NEW_QUESTION
                else -> Retry.NONE
            }

    public companion object {
        public fun from(
            status: Int,
            body: String,
        ): AskFailure {
            if (status == 401) return SignedOut
            val json = AskClient.parse(body)
            return when (json.child("code").string) {
                "ask_unavailable" -> Unavailable
                "consent_required" -> ConsentRequired(json.child("consent_version").int)
                "account_unavailable" -> AccountUnavailable
                "not_found" -> NotFound
                "approval_expired", "approval_invalid" -> ApprovalExpired
                "undo_expired", "undo_invalid" -> UndoExpired
                "in_progress" -> InProgress
                "already_answered" -> AlreadyAnswered
                "body_too_large", "too_large" -> TooLarge
                "list_not_picked" -> ListNotPicked
                "cannot_send" -> CannotSend
                "no_answer" -> NoAnswer
                "limit_reached" -> LimitReached
                "rate_limited" -> RateLimited(json.child("retryAfter").int)
                "paused" -> Paused
                "try_again" -> TryAgain
                "invalid_body", "invalid_request" -> Rejected
                // A 404 with no code is a function that isn't deployed.
                else ->
                    if (status == 404) {
                        Unreachable
                    } else if (status >= 500) {
                        TryAgain
                    } else {
                        Rejected
                    }
            }
        }
    }
}

/** A recipe read from its pictures (§21). [titlePrinted] false: no picture showed the name, and [title] is a suggestion. */
public data class ReadRecipe(
    val title: String,
    val titlePrinted: Boolean,
    val servings: Int?,
    val prepMinutes: Int?,
    val cookMinutes: Int?,
    val ingredients: List<String>,
    val steps: List<String>,
    val unclear: Boolean,
)

// The client

public class AskClient(
    private val transport: AskTransport,
) {
    /**
     * Throws an [AskFailure]; a [CancellationException] when the caller was cancelled, or the account changed under the call
     * ([SupabaseRest.billRequest]), so nothing of one account's is read by another.
     */
    private suspend fun call(
        body: JsonObject,
        timeout: Duration = TIMEOUT,
    ): JsonObject {
        val reply =
            try {
                transport.post(body, timeout)
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                throw e
            } catch (_: Exception) {
                throw AskFailure.Unreachable
            }
        if (reply.status !in 200..299) throw AskFailure.from(reply.status, reply.body)
        val json = parse(reply.body) as? JsonObject
        if (json?.get("v").int != 1) throw AskFailure.Unreachable
        return checkNotNull(json)
    }

    private fun readStatus(json: JsonObject): AskStatus =
        AskStatus(
            available = json["available"].bool ?: throw AskFailure.Unreachable,
            consent = json["consent"].bool ?: throw AskFailure.Unreachable,
            consentVersion = json["consent_version"].int ?: throw AskFailure.Unreachable,
        )

    public suspend fun status(): AskStatus = readStatus(call(buildJsonObject { put("op", "status") }))

    /** [version]: the wording's, or null to withdraw. */
    public suspend fun consent(version: Int?): AskStatus =
        readStatus(
            call(
                buildJsonObject {
                    put("op", "consent")
                    put("version", version?.let(::JsonPrimitive) ?: JsonNull)
                },
            ),
        )

    public suspend fun ask(
        request: JsonObject,
        picked: List<String>,
    ): AskResult {
        val json =
            call(
                buildJsonObject {
                    put("op", "ask")
                    put("request", request)
                    putJsonArray("picked") { picked.forEach { add(it) } }
                },
                ASK_TIMEOUT,
            )
        return AskResult(
            requestId = json["requestId"].string ?: throw AskFailure.Unreachable,
            kind = json["kind"].string ?: throw AskFailure.Unreachable,
            text = json["text"].string ?: throw AskFailure.Unreachable,
            facts =
                (json["fields"] as? JsonArray).orEmpty().mapNotNull { field ->
                    AskFact(
                        name = field.child("name").string ?: return@mapNotNull null,
                        value = field.child("value").string ?: return@mapNotNull null,
                        source = field.child("source").string.orEmpty(),
                        quote = field.child("quote").string.orEmpty(),
                    )
                },
            proposals = (json["proposals"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::AskProposal) },
            missing = json["missing"].strings,
            contradictions = json["contradictions"].strings,
            sources = json["sources"].strings,
            approvals = (json["approvals"] as? JsonArray).orEmpty().map { it.string },
        )
    }

    public suspend fun revise(
        requestId: String,
        index: Int,
        proposal: AskProposal,
        timeZone: String,
    ): Pair<AskProposal, String> {
        val json =
            call(
                buildJsonObject {
                    put("op", "revise")
                    put("requestId", requestId)
                    put("index", index)
                    put("proposal", proposal.raw)
                    put("timeZone", timeZone)
                },
            )
        val raw = json["proposal"] as? JsonObject ?: throw AskFailure.Unreachable
        return AskProposal(raw) to (json["approval"].string ?: throw AskFailure.Unreachable)
    }

    public suspend fun approve(
        requestId: String,
        index: Int,
        proposal: AskProposal,
        token: String,
        timeZone: String,
    ): AskApproval {
        val json =
            call(
                buildJsonObject {
                    put("op", "approve")
                    put("requestId", requestId)
                    put("index", index)
                    put("proposal", proposal.raw)
                    put("token", token)
                    put("timeZone", timeZone)
                },
            )
        return AskApproval(
            state = json["state"].string ?: throw AskFailure.Unreachable,
            undo = json["undo"].string,
            key = json["key"].string ?: throw AskFailure.Unreachable,
        )
    }

    public suspend fun undo(token: String): AskUndone {
        val json =
            call(
                buildJsonObject {
                    put("op", "undo")
                    put("undo", token)
                },
            )
        return AskUndone(json["state"].string ?: throw AskFailure.Unreachable, json["kept"].int ?: 0)
    }

    // What the lists are for (§17.9)

    public suspend fun listsStatus(): ListsStatus = readListsStatus(call(buildJsonObject { put("op", "lists_status") }))

    private fun readListsStatus(json: JsonObject): ListsStatus {
        val status = readStatus(json)
        return ListsStatus(
            status.available,
            status.consent,
            status.consentVersion,
            json["agreed"].int,
            json["menu"].bool == true,
            locks(json),
        )
    }

    /** Sets locks, each "private", "open" or "auto" (§20). Answers every lock the server has. */
    public suspend fun listsPrivate(set: Map<String, String>): Map<String, String> {
        val json =
            call(
                buildJsonObject {
                    put("op", "lists_private")
                    putJsonArray("set") {
                        for ((id, state) in set) {
                            add(
                                buildJsonObject {
                                    put("id", id)
                                    put("state", state)
                                },
                            )
                        }
                    }
                },
            )
        return locks(json) ?: throw AskFailure.Unreachable
    }

    /** The open lists the reading may choose from (§20); an empty one clears it. Answers why each list left out was, by id. */
    public suspend fun listsMenu(lists: List<MenuList>): Map<String, String> {
        val json =
            call(
                buildJsonObject {
                    put("op", "lists_menu")
                    putJsonArray("lists") { lists.forEach { add(it.json) } }
                },
            )
        return (json["left_out"] as? JsonArray)
            .orEmpty()
            .mapNotNull { row ->
                val id = row.child("id").string ?: return@mapNotNull null
                val why = row.child("why").string ?: return@mapNotNull null
                id.lowercase() to why
            }.toMap()
    }

    private fun locks(json: JsonObject): Map<String, String>? =
        (json["private"] as? JsonArray)
            ?.mapNotNull { row ->
                val id = row.child("id").string ?: return@mapNotNull null
                val state = row.child("state").string ?: return@mapNotNull null
                id.lowercase() to state
            }?.toMap()

    /** [version]: the notice's, or null to withdraw. */
    public suspend fun listsConsent(version: Int?): ListsStatus =
        readListsStatus(
            call(
                buildJsonObject {
                    put("op", "lists_consent")
                    put("version", version?.let(::JsonPrimitive) ?: JsonNull)
                },
            ),
        )

    /** By list id. One request, never repeated here: `unit` is new each time. */
    public suspend fun lists(
        lists: List<ListToRead>,
        locale: String,
    ): Map<String, ListAnswer> {
        val json =
            call(
                buildJsonObject {
                    put("op", "lists")
                    put("unit", UUID.randomUUID().toString())
                    put("locale", locale)
                    putJsonArray("lists") { lists.forEach { add(it.json) } }
                },
                ASK_TIMEOUT,
            )
        val rows = json["lists"] as? JsonArray ?: throw AskFailure.Unreachable
        return rows
            .mapNotNull { row ->
                val id = row.child("id").string ?: return@mapNotNull null
                id to ListAnswer((row.child("words") as? JsonArray)?.strings, row.child("skipped").string == "not_found")
            }.toMap()
    }

    // A recipe from its pictures (§21)

    public suspend fun recipeStatus(): AskStatus = readStatus(call(buildJsonObject { put("op", "recipe_status") }))

    /** [version]: the notice's, or null to withdraw. */
    public suspend fun recipeConsent(version: Int?): AskStatus =
        readStatus(
            call(
                buildJsonObject {
                    put("op", "recipe_consent")
                    put("version", version?.let(::JsonPrimitive) ?: JsonNull)
                },
            ),
        )

    /** [pictures]: the pages in order, each a painted JPEG in base64. One request, never repeated here: `unit` is new each time. */
    public suspend fun recipe(pictures: List<String>): ReadRecipe {
        val json =
            call(
                buildJsonObject {
                    put("op", "recipe")
                    put("unit", UUID.randomUUID().toString())
                    putJsonArray("pictures") { pictures.forEach { add(it) } }
                },
                RECIPE_TIMEOUT,
            )
        val recipe = json["recipe"] as? JsonObject ?: throw AskFailure.Rejected
        return ReadRecipe(
            title = recipe["title"].string ?: throw AskFailure.Rejected,
            titlePrinted = recipe["title_printed"].bool ?: throw AskFailure.Rejected,
            servings = recipe["servings"].int,
            prepMinutes = recipe["prep_minutes"].int,
            cookMinutes = recipe["cook_minutes"].int,
            ingredients = (recipe["ingredients"] as? JsonArray ?: throw AskFailure.Rejected).strings,
            steps = (recipe["steps"] as? JsonArray ?: throw AskFailure.Rejected).strings,
            unclear = recipe["unclear"].bool ?: false,
        )
    }

    public companion object {
        public val RECIPE_TIMEOUT: Duration = 120.seconds

        /** A model's answer takes longer than the rest. */
        public val ASK_TIMEOUT: Duration = 75.seconds
        public val TIMEOUT: Duration = 30.seconds

        internal fun parse(body: String): JsonElement? =
            runCatching {
                kotlinx.serialization.json.Json
                    .parseToJsonElement(body)
            }.getOrNull()

        public fun request(
            requestId: UUID,
            commandId: UUID,
            command: String,
            records: List<AskWireRecord>,
            day: String,
            timeZone: String,
            locale: String,
        ): JsonObject =
            buildJsonObject {
                put("schemaVersion", 1)
                put("requestId", requestId.toString().lowercase())
                put("commandId", commandId.toString().lowercase())
                put("purpose", "assistant.command")
                put("command", command)
                putJsonArray("context") {
                    for (record in records) {
                        add(
                            buildJsonObject {
                                put("ref", record.ref)
                                put("type", record.type)
                                put("id", record.id)
                                put("revision", record.revision)
                                put("shared", record.shared)
                                put("title", record.title)
                                putJsonArray("lines") { record.lines.forEach { add(it) } }
                            },
                        )
                    }
                }
                putJsonArray("evidence") {}
                put("day", day)
                put("timeZone", timeZone)
                put("locale", locale)
            }
    }
}

/** The client for whoever is signed in now; none while nobody is, so there is no Ask. */
public class AskClients(
    private val make: () -> AskClient?,
) {
    public fun current(): AskClient? = make()
}
