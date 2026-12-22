package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.LocalizedError
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Errors from the backend, worded as iOS words them (`SupabaseError`, `ServicesSupabaseManager.swift:458-489`). */
public sealed class SupabaseError(
    message: String,
) : Exception(message),
    LocalizedError {
    public class NotAuthenticated : SupabaseError("Not signed in to Supabase.")

    public class EncodingFailed : SupabaseError("Failed to encode the request.")

    /** A value that can't be put in a URL safely (an empty or unusable code or id). */
    public class InvalidUrl : SupabaseError("Invalid Supabase URL.")

    /** Too many attempts; [message] is the server's own wording. */
    public class RateLimited(
        message: String,
    ) : SupabaseError(message)

    /** Any non-2xx reply; [serverMessage] is the body's `message` ?? `error` ?? `msg`. */
    public open class Http(
        public val status: Int,
        public val serverMessage: String,
        /** PostgREST's `code` (`PGRST202`, a SQLSTATE), when the body has one as text. */
        public val code: String? = null,
    ) : SupabaseError(
            if (status == 403 &&
                serverMessage == ACCOUNT_UNAVAILABLE
            ) {
                ACCOUNT_UNAVAILABLE_MESSAGE
            } else {
                "Supabase error $status: $serverMessage"
            },
        ) {
        /** The server has no `project_*` columns yet. */
        public val isMissingProjectColumns: Boolean get() = status == 400 && serverMessage == PROJECTS_UNAVAILABLE_MESSAGE
    }

    /**
     * The server refused a tree shape (M5 design §4.9; iOS `isTreeRefusal`, ServicesSupabaseManager.swift:730-747): HTTP 400
     * whose body has `code` 23514 and a message starting [TREE_REFUSAL_PREFIX]. [hint] is the guard's (`has_children`,
     * `parent_missing`, `other_owner`, `not_a_trip`, `too_deep`, `shared`, `too_many`, [TREE_HINT_HAS_BILLS]), kept for logs;
     * only [TREE_HINT_HAS_BILLS] is ever explained to people.
     */
    public class TreeRefused(
        serverMessage: String,
        public val hint: String,
    ) : Http(400, serverMessage)

    /** The app's own account-lifecycle refusal (deletion pending or running), written for people. */
    public class AccountLifecycle(
        message: String,
    ) : SupabaseError(message)

    public class DecodingFailed(
        detail: String,
    ) : SupabaseError("Could not decode Supabase response: $detail")

    /** Input the server would refuse, explained for people (for example a name that's too long). */
    public class InvalidInput(
        message: String,
    ) : SupabaseError(message)

    public companion object {
        /** The server's reply for an account whose deletion is pending or complete. */
        public const val ACCOUNT_UNAVAILABLE: String = "Account unavailable"
        public const val ACCOUNT_UNAVAILABLE_MESSAGE: String =
            "Account deletion is in progress, so this account can't do that. Your personal data remains available."

        /**
         * A server without the projects migration refused a `project_*` column (400 `PGRST204`); [http] gives it this
         * message (iOS `projectsUnavailableMessage`). OWNER REVIEW.
         */
        public const val PROJECTS_UNAVAILABLE_MESSAGE: String =
            "Projects can't be shared or synced yet. Update ClearList and try again later."

        /** The message every tree refusal starts with (`grocery_lists_tree_guard`, 20261107150000). */
        public const val TREE_REFUSAL_PREFIX: String = "clearlist_tree:"

        /**
         * The guard's hint for a stop that holds bills or settlements moving to another tree, or out of its own
         * (migration 20261107160100; seams review S3): its bills would follow it to another trip's people.
         */
        public const val TREE_HINT_HAS_BILLS: String = "has_bills"

        /**
         * A non-2xx reply as an error: the body's message, or `HTTP <status>` when the body isn't one. A tree refusal is
         * [TreeRefused]; any other message that happens to start with [TREE_REFUSAL_PREFIX] is prefixed with its status, so
         * only the guard's 23514 refusals ever read as one ([isTreeRefusal]; iOS `sharingRequest`,
         * ServicesSupabaseManager.swift `sharingRequest`).
         */
        public fun http(
            status: Int,
            body: String,
        ): Http {
            val message = messageIn(body) ?: "HTTP $status"
            treeRefusalHint(status, body)?.let { return TreeRefused(message, it) }
            val code = codeIn(body)
            if (code == "PGRST204" && "'project_" in message) return Http(status, PROJECTS_UNAVAILABLE_MESSAGE, code)
            if (message.startsWith(TREE_REFUSAL_PREFIX)) return Http(status, "HTTP $status: $message", code)
            return Http(status, message, code)
        }

        /**
         * The refusal's hint ("" without one), or null when [body] with [status] isn't a tree refusal: HTTP 400, `code`
         * 23514 and a message starting [TREE_REFUSAL_PREFIX] (a plain CHECK violation, also 23514, names its constraint
         * instead; iOS `treeRefusalHint`, ServicesSupabaseManager.swift:741-747).
         */
        public fun treeRefusalHint(
            status: Int,
            body: String,
        ): String? {
            if (status != 400) return null
            val parsed =
                try {
                    ErrorJson.decodeFromString<ErrorBody>(body)
                } catch (_: IllegalArgumentException) {
                    return null
                }
            val code = (parsed.code as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (code != "23514" || parsed.message?.startsWith(TREE_REFUSAL_PREFIX) != true) return null
            return (parsed.hint as? JsonPrimitive)?.contentOrNull ?: ""
        }

        /** The body's `code` when it is text, else null. */
        private fun codeIn(body: String): String? =
            try {
                (ErrorJson.decodeFromString<ErrorBody>(body).code as? JsonPrimitive)?.takeIf { it.isString }?.content
            } catch (_: IllegalArgumentException) {
                null
            }

        /** The body's `message` ?? `error` ?? `msg` ?? "Unknown Supabase error"; null when the body isn't a JSON object. */
        public fun messageIn(body: String): String? =
            try {
                ErrorJson.decodeFromString<ErrorBody>(body).let { it.message ?: it.error ?: it.msg ?: "Unknown Supabase error" }
            } catch (_: IllegalArgumentException) {
                null
            }

        private val ErrorJson = Json { ignoreUnknownKeys = true }
    }

    @Serializable
    private data class ErrorBody(
        val message: String? = null,
        val error: String? = null,
        val msg: String? = null,
        /**
         * PostgREST's SQLSTATE and hint (a tree refusal: `23514` and `has_children`, `too_deep`, …). Any JSON value: other
         * services send a number (GoTrue's `"code": 400`).
         */
        val code: JsonElement? = null,
        val hint: JsonElement? = null,
    )
}

/**
 * The server refused a tree shape (iOS `SupabaseError.isTreeRefusal`, ServicesSupabaseManager.swift:730-739): HTTP 400 whose
 * message starts with [SupabaseError.TREE_REFUSAL_PREFIX], which [SupabaseError.http] leaves only on the guard's 23514
 * refusals.
 */
public val Throwable.isTreeRefusal: Boolean
    get() = this is SupabaseError.Http && status == 400 && serverMessage.startsWith(SupabaseError.TREE_REFUSAL_PREFIX)

/** A tree refusal for a stop that holds bills ([SupabaseError.TREE_HINT_HAS_BILLS]; seams review S3). */
public val Throwable.isHasBillsRefusal: Boolean
    get() = this is SupabaseError.TreeRefused && hint == SupabaseError.TREE_HINT_HAS_BILLS
