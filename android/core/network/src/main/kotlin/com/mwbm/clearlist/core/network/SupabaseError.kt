package com.mwbm.clearlist.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Errors from the backend, worded as iOS words them (`SupabaseError`, `ServicesSupabaseManager.swift:463-494`). */
public sealed class SupabaseError(
    message: String,
) : Exception(message) {
    public class NotAuthenticated : SupabaseError("Not signed in to Supabase.")

    public class EncodingFailed : SupabaseError("Failed to encode the request.")

    /** A value that can't be put in a URL safely (an empty or unusable code or id). */
    public class InvalidUrl : SupabaseError("Invalid Supabase URL.")

    /** Too many attempts; [message] is the server's own wording. */
    public class RateLimited(
        message: String,
    ) : SupabaseError(message)

    /** Any non-2xx reply; [serverMessage] is the body's `message` ?? `error` ?? `msg`. */
    public class Http(
        public val status: Int,
        public val serverMessage: String,
    ) : SupabaseError(
            if (status == 403 &&
                serverMessage == ACCOUNT_UNAVAILABLE
            ) {
                ACCOUNT_UNAVAILABLE_MESSAGE
            } else {
                "Supabase error $status: $serverMessage"
            },
        )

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

        /** A non-2xx reply as an error: the body's message, or `HTTP <status>` when the body isn't one. */
        public fun http(
            status: Int,
            body: String,
        ): Http = Http(status, messageIn(body) ?: "HTTP $status")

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
    )
}
