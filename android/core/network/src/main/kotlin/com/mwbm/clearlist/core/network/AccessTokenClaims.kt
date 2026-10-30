package com.mwbm.clearlist.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Base64

/**
 * What the app reads from a Supabase access token without checking it: which identity providers the account is linked
 * to. Supabase Auth puts them in every token it issues, `app_metadata.providers` (and the first one in
 * `app_metadata.provider`), so a session stored before this was read still answers. Nothing is trusted on the strength
 * of it: it only chooses how Delete Account asks for a fresh proof, and the server checks that proof against the
 * account's own identities (API_CONTRACT §3.11).
 */
public object AccessTokenClaims {
    /** The providers the account signs in with, lowercased ("apple", "google"); empty when the token can't be read. */
    public fun providers(accessToken: String): Set<String> {
        val claims = payload(accessToken) ?: return emptySet()
        val metadata = claims["app_metadata"] as? JsonObject ?: return emptySet()
        val listed = (metadata["providers"] as? JsonArray).orEmpty().mapNotNull { it.text() }
        val first = metadata["provider"]?.text()
        return (listed + listOfNotNull(first)).map { it.lowercase() }.toSet()
    }

    /** The token's middle part as JSON: unpadded base64url (RFC 7515), or null when it isn't one. */
    private fun payload(token: String): JsonObject? {
        val parts = token.split('.')
        if (parts.size != 3) return null
        return try {
            val bytes = Base64.getUrlDecoder().decode(parts[1].trimEnd('='))
            Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun JsonElement.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
}
