package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/*
 * The Smart Inbox device RPCs (CONTRACT.md section 11) and capture-key registration (iOS `InboxAPI`, ServicesInboxAPI.swift), each a
 * PostgREST call through the signed-in session, so a test's fake answers it. [InboxTransport] is the seam: the app uses
 * [SupabaseInboxTransport]; tests pass a fake server.
 *
 * - The four writers answer `{action, import, unresolved}`; the state poll answers its own shape. A refusal carries `hint`:
 *   [InboxApiError.Refused] names it, and nothing branches on message text.
 * - The capture key's secret is never logged.
 */

/** An import as `inbox_state` shapes it (the fields the device uses; the rest are ignored). */
@Serializable
public data class InboxImportRow(
    val id: String,
    @SerialName("capture_id") val captureId: String? = null,
    @SerialName("item_id") val itemId: String? = null,
    val channel: String? = null,
    val kind: String? = null,
    val status: String,
    val lane: String? = null,
    val domain: String? = null,
    @SerialName("duplicate_of") val duplicateOf: String? = null,
    val source: JsonElement? = null,
    val url: String? = null,
    @SerialName("text_preview") val textPreview: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("captured_at") val capturedAt: String? = null,
    @SerialName("last_error") val lastError: String? = null,
    @SerialName("resolved_at") val resolvedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val original: JsonElement? = null,
    /** From `inbox_state_v2` only (API_CONTRACT §15.1), kept as sent so an unknown field or word can't break a page. */
    val details: JsonElement? = null,
    /** From `inbox_state_v2` only: what the last confirmation the person filed for this booking said (§15.1). */
    val booking: JsonElement? = null,
    /** From `inbox_state_v2` only: where the capture was started (§19.4). Not checked by the server. */
    val origin: JsonElement? = null,
    /** From `inbox_state_v2` only: what the general reading found (§19.4). */
    val understanding: JsonElement? = null,
)

/** An action as `inbox_state` and the writers shape it. */
@Serializable
public data class InboxActionRow(
    val id: String,
    @SerialName("import_id") val importId: String,
    val ordinal: Int? = null,
    val kind: String,
    val payload: JsonElement = JsonNull,
    val match: JsonElement? = null,
    val question: JsonElement? = null,
    val policy: JsonElement? = null,
    val state: String,
    val version: Int,
    @SerialName("claim_device") val claimDevice: String? = null,
    @SerialName("claim_until") val claimUntil: String? = null,
    /** New record id (lower case) to its fingerprint when it was inserted. */
    @SerialName("applied_ids") val appliedIds: Map<String, String?>? = null,
    @SerialName("undo_id") val undoId: String? = null,
    @SerialName("undone_at") val undoneAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    /** From `inbox_state_v2` and the choice writers only (API_CONTRACT §15.1), kept as sent. */
    val apply: JsonElement? = null,
    val destination: JsonElement? = null,
    @SerialName("asked_again") val askedAgain: JsonElement? = null,
    val undo: JsonElement? = null,
    /**
     * The account whose session fetched this row (iOS `InboxActionRow.accountScope`): stamped by the store, never on the wire. The
     * applier acts only on rows of the signed-in account.
     */
    @Transient val accountScope: String = "",
) {
    /** Where the worker's rerun replaced it, it shows nowhere. */
    val isLive: Boolean get() = state != "superseded"
}

@Serializable
public data class InboxStateReply(
    val cursor: String? = null,
    val more: Boolean = false,
    val unresolved: Int = 0,
    val counts: Map<String, Int> = emptyMap(),
    val imports: List<InboxImportRow> = emptyList(),
    val actions: List<InboxActionRow> = emptyList(),
    @SerialName("server_time") val serverTime: String? = null,
    /** `inbox_state_v2` only: whether choosing a destination is available to this person now. */
    val destinations: Boolean = false,
    /** `inbox_state_v2` only: this person's captures get the general reading (§19.4). */
    val universal: Boolean = false,
)

/** What decide, claim, ack and undo answer. */
@Serializable
public data class InboxActionReply(
    val action: InboxActionRow,
    @SerialName("import") val import: InboxImportRow? = null,
    val unresolved: Int? = null,
)

/** How much ClearList does with one type of item (API_CONTRACT §15.5). A level is a limit, not a switch. */
public data class InboxAutonomy(
    val type: String,
    /** null (not set), `ask`, `suggest` or `auto`. */
    val level: String?,
    val canFile: Boolean,
)

/** What dismissing a whole import answers. */
@Serializable
public data class InboxImportReply(
    @SerialName("import") val import: InboxImportRow,
    val unresolved: Int? = null,
)

/** What `inbox_register_capture_key` answers; [token] is the `X-ClearList-Capture` header value. */
@Serializable
public data class InboxCaptureRegistration(
    @SerialName("key_id") val keyId: String,
    val token: String,
    @SerialName("expires_at") val expiresAt: String? = null,
) {
    // The token holds the secret.
    override fun toString(): String = "InboxCaptureRegistration(keyId=$keyId)"
}

/** Why a device RPC didn't succeed (iOS `InboxAPIError`). Compared by value, so a test can expect one. */
public sealed class InboxApiError(
    message: String,
) : Exception(message) {
    /** What a refusal's `hint` says (CONTRACT section 11.6). */
    public enum class Hint(
        public val raw: String,
    ) {
        NOT_FOUND("not_found"),
        STALE_VERSION("stale_version"),
        CLAIMED("claimed"),
        ALREADY_APPLIED("already_applied"),
        INVALID_STATE("invalid_state"),
        INVALID_PAYLOAD("invalid_payload"),
        INVALID_REQUEST("invalid_request"),

        /** Choosing a destination (API_CONTRACT §15.6). */
        UNAVAILABLE("unavailable"),
        DESTINATION_UNAVAILABLE("destination_unavailable"),
        NOT_CHOSEN("not_chosen"),
        STALE_DETAILS("stale_details"),
        ACCOUNT_UNAVAILABLE("account_unavailable"),
        RATE_LIMITED("rate_limited"),
        UNKNOWN("unknown"),
        ;

        public companion object {
            public fun of(raw: String): Hint = entries.firstOrNull { it.raw == raw } ?: UNKNOWN
        }
    }

    /** No session, or the session was refused (401, or a 403 that names no hint). */
    public data object Unauthorized : InboxApiError("unauthorized")

    public data object Offline : InboxApiError("offline")

    /** The account changed while the request was out. */
    public data object Cancelled : InboxApiError("cancelled")

    public data class Server(
        val status: Int,
    ) : InboxApiError("server $status")

    public data class Refused(
        val hint: Hint,
        val details: String? = null,
    ) : InboxApiError("refused ${hint.raw}") {
        /** [details] of a `stale_version` or `claimed` refusal, as the server's JSON. */
        public val detailsObject: JsonObject? get() =
            details?.let {
                runCatching {
                    JSON.parseToJsonElement(
                        it,
                    ) as? JsonObject
                }.getOrNull()
            }
    }

    /** The answer couldn't be read. */
    public data object Malformed : InboxApiError("malformed")

    public companion object {
        private val JSON = Json

        /** What a non-2xx answer means: 401 is [Unauthorized]; a named `hint` is [Refused]; a 403 without one is [Unauthorized]. */
        public fun from(
            status: Int,
            body: String,
        ): InboxApiError {
            val obj = runCatching { JSON.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
            if (status == 401) return Unauthorized
            val hint = (obj["hint"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (!hint.isNullOrEmpty()) {
                return Refused(Hint.of(hint), (obj["details"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull)
            }
            if (status == 403) return Unauthorized
            return if (status >= 500) Server(status) else Refused(Hint.UNKNOWN)
        }

        /** Any failure of making the call. */
        public suspend fun from(thrown: Throwable): InboxApiError =
            when (thrown) {
                is InboxApiError -> thrown
                is CancellationException -> {
                    // A coroutine cancelled for real keeps cancelling; the account lease's own cancellation becomes [Cancelled].
                    currentCoroutineContext().ensureActive()
                    Cancelled
                }
                is SupabaseError.NotAuthenticated -> Unauthorized
                is IOException -> Offline
                else -> Offline
            }
    }
}

/** One POST to `/rest/v1/rpc/<name>` with named arguments; any status comes back, and a lost connection is an [IOException]. */
public fun interface InboxTransport {
    public suspend fun rpc(
        name: String,
        body: JsonObject,
    ): HttpResponse
}

/** The signed-in session's transport: a 401 refreshes the session once, the account lease cancels a stale call. */
public class SupabaseInboxTransport(
    private val rest: SupabaseRest,
) : InboxTransport {
    override suspend fun rpc(
        name: String,
        body: JsonObject,
    ): HttpResponse = rest.billRequest("/rest/v1/rpc/$name", "POST", body, timeout = HttpTransport.DEFAULT_TIMEOUT)
}

/** The device RPCs (iOS `InboxAPI`). */
public class InboxApi(
    private val transport: InboxTransport,
) {
    public enum class Decision(
        public val raw: String,
    ) {
        CONFIRM("confirm"),
        CORRECT("correct"),
        DISMISS("dismiss"),
        NEEDS_REVIEW("needs_review"),
    }

    private suspend fun <T> call(
        name: String,
        body: JsonObject,
        reply: kotlinx.serialization.DeserializationStrategy<T>,
    ): T {
        val answer =
            try {
                transport.rpc(name, body)
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (answer.status !in 200..299) throw InboxApiError.from(answer.status, answer.body)
        return decoded(reply, answer.body)
    }

    private fun <T> decoded(
        reply: kotlinx.serialization.DeserializationStrategy<T>,
        body: String,
    ): T =
        try {
            WIRE.decodeFromString(reply, body)
        } catch (_: kotlinx.serialization.SerializationException) {
            throw InboxApiError.Malformed
        } catch (_: IllegalArgumentException) {
            throw InboxApiError.Malformed
        }

    /** `inbox_state`: the changes after [cursor] (null for all), at most [limit] (1 to 200) imports and actions together. */
    public suspend fun state(
        since: String?,
        limit: Int = 100,
    ): InboxStateReply =
        call(
            "inbox_state",
            buildJsonObject {
                put("p_limit", limit.coerceIn(1, 200))
                if (since != null) put("p_since", since)
            },
            InboxStateReply.serializer(),
        )

    // Choosing where an item is saved (API_CONTRACT §15; iOS ServicesInboxDestinationAPI.swift).

    /** `inbox_state_v2`; null from a server without it (`404 PGRST202`), which means use [state]. */
    public suspend fun stateV2(
        since: String?,
        limit: Int = 100,
    ): InboxStateReply? {
        val body =
            buildJsonObject {
                put("p_limit", limit.coerceIn(1, 200))
                put("p_contract", CHOICE_CONTRACT)
                if (since != null) put("p_since", since)
            }
        val answer =
            try {
                transport.rpc("inbox_state_v2", body)
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (answer.status == 404 && isMissingFunction(answer.body)) return null
        if (answer.status !in 200..299) throw InboxApiError.from(answer.status, answer.body)
        return decoded(InboxStateReply.serializer(), answer.body)
    }

    /** `inbox_choose`: the calendar, one place in ClearList, or both. Never queued. */
    public suspend fun choose(
        action: UUID,
        version: Int,
        device: UUID,
        calendar: Boolean,
        kind: String?,
        id: String?,
        payload: JsonElement? = null,
    ): InboxActionReply =
        call(
            "inbox_choose",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_version", version)
                put("p_device", Ids.wire(device))
                put(
                    "p_destination",
                    buildJsonObject {
                        put("calendar", calendar)
                        put("kind", kind)
                        put("id", id)
                    },
                )
                if (payload != null) put("p_payload", payload)
            },
            InboxActionReply.serializer(),
        )

    public suspend fun resume(
        action: UUID,
        device: UUID,
    ): InboxActionReply =
        call(
            "inbox_resume",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_device", Ids.wire(device))
            },
            InboxActionReply.serializer(),
        )

    public suspend fun release(
        action: UUID,
        device: UUID,
        reason: String,
    ): InboxActionReply =
        call(
            "inbox_release",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_device", Ids.wire(device))
                put("p_reason", reason)
            },
            InboxActionReply.serializer(),
        )

    /** `inbox_ack_choice`: the records filed, and what is known of the calendar (`opened` or `cancelled` on Android). */
    public suspend fun ackChoice(
        action: UUID,
        device: UUID,
        applied: Map<String, String>?,
        calendar: String?,
    ): InboxActionReply =
        call(
            "inbox_ack_choice",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_device", Ids.wire(device))
                if (applied != null) put("p_applied", JsonObject(applied.mapValues { JsonPrimitive(it.value) }))
                if (calendar != null) put("p_calendar", calendar)
            },
            InboxActionReply.serializer(),
        )

    /** `inbox_autonomy`: the level of each item type. */
    public suspend fun autonomy(): List<InboxAutonomy> = levels(call("inbox_autonomy", JsonObject(emptyMap()), JsonElement.serializer()))

    /** `inbox_set_autonomy`; a null [level] resets the type. */
    public suspend fun setAutonomy(
        type: String,
        level: String?,
    ): List<InboxAutonomy> =
        levels(
            call(
                "inbox_set_autonomy",
                buildJsonObject {
                    put("p_type", type)
                    put("p_level", level)
                },
                JsonElement.serializer(),
            ),
        )

    private fun levels(json: JsonElement): List<InboxAutonomy> =
        (json as? JsonArray).orEmpty().mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            val type = (row["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
            InboxAutonomy(
                type,
                (row["level"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                (row["can_file"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }

    private fun isMissingFunction(body: String): Boolean =
        runCatching { (WIRE.parseToJsonElement(body) as? JsonObject)?.get("code") as? JsonPrimitive }
            .getOrNull()
            ?.contentOrNull == "PGRST202"

    public suspend fun decide(
        action: UUID,
        decision: Decision,
        payload: JsonElement? = null,
        version: Int,
    ): InboxActionReply =
        call(
            "inbox_decide",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_decision", decision.raw)
                put("p_version", version)
                if (payload != null) put("p_payload", payload)
            },
            InboxActionReply.serializer(),
        )

    /**
     * `inbox_mark_reviewed` (§15.7): a booking's changes were gone through and the accepted ones made. Null from a server
     * without it (`404 PGRST202`), which means dismiss; every other refusal is thrown.
     */
    public suspend fun markReviewed(
        action: UUID,
        version: Int,
    ): InboxActionReply? {
        val body =
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_version", version)
            }
        val answer =
            try {
                transport.rpc("inbox_mark_reviewed", body)
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (answer.status == 404 && isMissingFunction(answer.body)) return null
        if (answer.status !in 200..299) throw InboxApiError.from(answer.status, answer.body)
        return decoded(InboxActionReply.serializer(), answer.body)
    }

    public suspend fun claim(
        action: UUID,
        device: UUID,
    ): InboxActionReply =
        call(
            "inbox_claim_apply",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_device", Ids.wire(device))
            },
            InboxActionReply.serializer(),
        )

    /** [applied] maps each record the device inserted to its fingerprint; an empty map says the records were already there. */
    public suspend fun ack(
        action: UUID,
        device: UUID,
        applied: Map<String, String>?,
    ): InboxActionReply =
        call(
            "inbox_ack_applied",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_device", Ids.wire(device))
                if (applied != null) put("p_applied", JsonObject(applied.mapValues { JsonPrimitive(it.value) }))
            },
            InboxActionReply.serializer(),
        )

    public suspend fun undo(
        action: UUID,
        version: Int,
    ): InboxActionReply =
        call(
            "inbox_undo",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_version", version)
            },
            InboxActionReply.serializer(),
        )

    /** Dismisses an import that has no action to dismiss (CONTRACT section 11.8). */
    public suspend fun dismissImport(import: UUID): InboxImportReply =
        call("inbox_dismiss_import", buildJsonObject { put("p_import", Ids.wire(import)) }, InboxImportReply.serializer())

    /** `inbox_register_capture_key`: a new key for this device (an older one of it is revoked by the server). */
    public suspend fun registerCaptureKey(
        deviceId: UUID,
        label: String?,
    ): InboxCaptureRegistration =
        call(
            "inbox_register_capture_key",
            buildJsonObject {
                put("p_platform", PLATFORM)
                put("p_device_id", Ids.wire(deviceId))
                if (label != null) put("p_label", label)
            },
            InboxCaptureRegistration.serializer(),
        )

    public suspend fun revokeCaptureKey(key: UUID) {
        call("inbox_revoke_capture_key", buildJsonObject { put("p_key", Ids.wire(key)) }, JsonElement.serializer())
    }

    public companion object {
        /** The `p_platform` of Android's keys (CONTRACT section 7). */
        public const val PLATFORM: String = "android"

        /** The highest `inbox_state_v2` contract the app reads. */
        public const val CHOICE_CONTRACT: Int = 2

        private val WIRE = Json { ignoreUnknownKeys = true }
    }
}
