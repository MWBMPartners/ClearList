package com.mwbm.clearlist.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The wire of on-device photo redaction (GDPR sweep DV-02; docs/gdpr/IMAGE_REDACTION.md §2, API_CONTRACT §3.10): the plan
// call, and the `ocrText` and `redaction` a scan then carries. The drawing is in `:core:features-logic`.

/** One run to paint (section 2.1): UTF-16 units of `lines[line]`, end exclusive. */
@Serializable
public data class RedactSpan(
    val line: Int,
    val start: Int,
    val end: Int,
    val kind: String,
    val label: String,
    /** "label" on the first run of a value, "fill" on the rest. */
    val draw: String,
)

/** The plan call's reply. */
@Serializable
public data class RedactPlan(
    val version: Int,
    val spans: List<RedactSpan>,
    val digest: String,
)

/** The scan's `ocrText` and `redaction: {version, digest}` (section 2.2). */
public data class RedactionAttachment(
    val ocrText: String,
    val digest: String,
) {
    /** Adds both fields to a scan body. */
    public fun addTo(body: JsonObject): JsonObject =
        JsonObject(
            body +
                mapOf(
                    "ocrText" to JsonPrimitive(ocrText),
                    "redaction" to
                        buildJsonObject {
                            put("version", PhotoRedactionWire.VERSION)
                            put("digest", digest)
                        },
                ),
        )
}

/** 409 `REDACTION_STALE`: the plan no longer matches the text (section 2.3). The device plans again once. */
public class RedactionStaleError(
    message: String,
) : SupabaseError.Http(409, message, PhotoRedactionWire.STALE_CODE)

public object PhotoRedactionWire {
    public const val VERSION: Int = 1
    public const val STALE_CODE: String = "REDACTION_STALE"
    public const val MAX_LINES: Int = 1000
    public const val MAX_TEXT_UNITS: Int = 20_000

    private val json = Json { ignoreUnknownKeys = true }

    /** `{"mode":"redact-plan","version":1,"lines":[…]}`. */
    public fun planBody(lines: List<String>): JsonObject =
        buildJsonObject {
            put("mode", "redact-plan")
            put("version", VERSION)
            put("lines", JsonArray(lines.map(::JsonPrimitive)))
        }

    /** The plan in a 200 reply; any other status, or a body that isn't a plan, throws (a plan failure for the device). */
    public fun plan(
        status: Int,
        body: String,
    ): RedactPlan {
        if (status != 200) throw SupabaseError.Http(status, SupabaseError.messageIn(body) ?: "HTTP $status")
        return try {
            json.decodeFromString(RedactPlan.serializer(), body)
        } catch (e: IllegalArgumentException) {
            throw SupabaseError.DecodingFailed(e.message ?: "redact-plan")
        }
    }

    /** [RedactionStaleError] when [status] and [body] are a 409 `REDACTION_STALE`, else null. */
    public fun stale(
        status: Int,
        body: String,
    ): RedactionStaleError? {
        if (status != 409) return null
        val code = (runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject)?.get("code") as? JsonPrimitive
        if (code == null || !code.isString || code.content != STALE_CODE) return null
        return RedactionStaleError(SupabaseError.messageIn(body) ?: "The photo's redaction is out of date.")
    }
}
