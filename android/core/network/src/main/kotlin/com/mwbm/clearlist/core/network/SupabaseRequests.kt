package com.mwbm.clearlist.core.network

import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Builds requests with exactly the headers iOS sends (API_CONTRACT §0.1–0.2, §1.1). */
public object SupabaseRequests {
    private val JSON = "application/json".toMediaType()

    /** `POST /auth/v1/token?grant_type=…`: anon key only. */
    public fun auth(
        config: SupabaseConfig,
        grantType: String,
        body: JsonElement,
    ): Request =
        Request
            .Builder()
            .url("${config.authUrl}/token?grant_type=$grantType")
            .header("apikey", config.anonKey)
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON))
            .build()

    /**
     * A PostgREST or RPC call. `Content-Type` goes even on GET and DELETE,
     * and no `Accept`, so table reads come back as JSON arrays.
     */
    public fun rest(
        config: SupabaseConfig,
        path: String,
        method: String,
        accessToken: String,
        body: JsonElement? = null,
        prefer: String? = null,
    ): Request =
        Request
            .Builder()
            .url("${config.url}$path")
            .header("apikey", config.anonKey)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $accessToken")
            .apply { if (prefer != null) header("Prefer", prefer) }
            .method(
                method,
                body?.toString()?.toRequestBody(JSON) ?: if (method == "GET" || method == "DELETE") null else "".toRequestBody(JSON),
            ).build()
}
