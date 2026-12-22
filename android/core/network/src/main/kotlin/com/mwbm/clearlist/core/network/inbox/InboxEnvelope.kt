package com.mwbm.clearlist.core.network.inbox

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The v1 envelope of docs/universal-inbox/CONTRACT.md section 2 (iOS `InboxEnvelope`, UtilitiesInboxMultipart.swift). Optional
 * fields are left out of the JSON, never sent as `null`: v1 rejects shapes it doesn't know.
 */
@Serializable
public data class InboxEnvelope(
    val v: Int = 1,
    @SerialName("capture_id") val captureId: String,
    val channel: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("captured_at") val capturedAt: String,
    @SerialName("time_zone") val timeZone: String,
    val locale: String,
    val source: Source? = null,
    val items: List<Item>,
    /** Where the capture was started (API_CONTRACT §19.8): left out unless it was, and the server reads the general way. */
    val origin: Origin? = null,
) {
    @Serializable
    public data class Origin(
        val kind: String,
        val id: String,
    )

    @Serializable
    public data class Source(
        val title: String? = null,
        val url: String? = null,
    )

    @Serializable
    public data class Item(
        @SerialName("item_id") val itemId: String,
        /** `file`, `url` or `text`. */
        val kind: String,
        val part: String? = null,
        val name: String? = null,
        @SerialName("declared_mime") val declaredMime: String? = null,
        @SerialName("byte_size") val byteSize: Long? = null,
        val sha256: String? = null,
        val pages: Int? = null,
        val text: String? = null,
        val url: String? = null,
        val title: String? = null,
    )

    /** The JSON the server parses, as UTF-8. */
    public fun encoded(): ByteArray = WIRE.encodeToString(serializer(), this).encodeToByteArray()

    public companion object {
        private val WIRE =
            Json {
                explicitNulls = false
                encodeDefaults = true
            }

        /** Reads an envelope from its JSON (the shared vectors). */
        public fun decode(json: String): InboxEnvelope = WIRE.decodeFromString(serializer(), json)

        /** The channel the Android share target and app write (CONTRACT section 4). */
        public const val CHANNEL_SHARE: String = "android_share"

        /** The channel for items added inside the app (CONTRACT section 4). */
        public const val CHANNEL_APP: String = "android_app"
    }
}

/** The limits of CONTRACT.md section 5 (iOS `InboxLimits`). */
public object InboxLimits {
    public const val MAX_ITEMS: Int = 10
    public const val MAX_FILE_BYTES: Long = 10_000_000
    public const val MAX_REQUEST_FILE_BYTES: Long = 30_000_000
    public const val MAX_ENVELOPE_BYTES: Int = 64 * 1024

    /** Kept under the cap so a request never lands on it. */
    public const val ENVELOPE_BUDGET_BYTES: Int = 56 * 1024
    public const val MAX_TEXT_CHARACTERS: Int = 100_000

    /** Text longer than this goes as a `text/plain` file part, so the envelope stays small. */
    public const val MAX_INLINE_TEXT_BYTES: Int = 2_000

    public val allowedMimes: Set<String> =
        setOf("application/pdf", "image/jpeg", "image/png", "image/heic", "image/heif", "text/plain")

    /** Lower case, without parameters such as `; charset=utf-8`. */
    public fun normalizeMime(mime: String?): String {
        if (mime == null) return ""
        return mime.substringBefore(';').trim { it == ' ' || it == '\t' }.lowercase(java.util.Locale.ROOT)
    }
}
