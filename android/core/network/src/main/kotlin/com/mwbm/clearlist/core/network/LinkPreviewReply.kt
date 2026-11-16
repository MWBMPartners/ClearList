package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.LinkUrl
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.util.Base64

/**
 * What link-preview found on a page (iOS `LinkPreview`, ServicesLinkPreviewService.swift:21-101). Its JSON is the wire
 * reply's and the cache file's `preview`, identical on iOS: absent fields are left out.
 */
@Serializable
public data class LinkPreview(
    val title: String,
    @SerialName("imageURL") val imageUrl: String? = null,
    val price: Price? = null,
    val icon: Icon? = null,
) {
    @Serializable
    public data class Price(
        /** The amount in the currency's minor unit (`MinorUnits`). */
        val amountMinor: Long,
        /** ISO 4217 code. */
        val currency: String,
    )

    /** The site's favicon, fetched by the server (so rows never contact the site). */
    @Serializable
    public data class Icon(
        val mimeType: String,
        val base64: String,
    ) {
        /** The icon's bytes: standard, padded base64 as Foundation's `Data(base64Encoded:)` reads it; null when it isn't. */
        public fun bytes(): ByteArray? {
            if (base64.length % 4 != 0) return null
            return try {
                Base64.getDecoder().decode(base64)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    /**
     * The preview with each field that breaks the rules dropped, or null when it has no title: the title non-empty once
     * trimmed, the picture a valid link, the price 1…[MAX_AMOUNT_MINOR] in a three-letter code, the icon a known type
     * of at most 32 KiB (ServicesLinkPreviewService.swift:55-77).
     */
    public fun validated(): LinkPreview? {
        val title = LinkUrl.trimmed(title)
        if (title.isEmpty()) return null
        val price = price?.takeIf { it.amountMinor in 1..MAX_AMOUNT_MINOR && isCurrencyCode(it.currency) }
        val icon = icon?.takeIf { it.mimeType in ICON_TYPES && it.bytes()?.let { bytes -> bytes.size in 1..MAX_ICON_BYTES } == true }
        return LinkPreview(title, imageUrl?.let { LinkUrl.normalized(it, allowSchemeless = false) }, price, icon)
    }

    public companion object {
        /** `ServerBounds.MAX_AMOUNT` in pence. */
        public const val MAX_AMOUNT_MINOR: Long = 9_999_999_999L

        /** The magic-byte-sniffed types the server sends (design §3.3); never SVG. */
        public val ICON_TYPES: Set<String> = setOf("image/png", "image/x-icon", "image/gif", "image/jpeg", "image/webp")
        public const val MAX_ICON_BYTES: Int = 32 * 1024

        /** `^[A-Z]{3}$`, by code point. */
        private fun isCurrencyCode(code: String): Boolean = code.length == 3 && code.all { it in 'A'..'Z' }
    }
}

/** How one request for a preview ended (iOS `LinkPreviewOutcome`, ServicesLinkPreviewService.swift:103-112). */
public sealed interface LinkPreviewOutcome {
    public data class Preview(
        val preview: LinkPreview,
    ) : LinkPreviewOutcome

    /** Rate limited: try again after this many seconds. */
    public data class RetryAfter(
        val seconds: Double,
    ) : LinkPreviewOutcome

    /** The page has no preview, or the server refused it. */
    public data object Unavailable : LinkPreviewOutcome

    /** The request never got an answer. */
    public data object Offline : LinkPreviewOutcome
}

/** Reads `link-preview`'s replies (iOS `LinkPreviews.outcome`, ServicesLinkPreviewService.swift:467-478). */
public object LinkPreviewReply {
    /** [response] read by [outcome]. */
    public fun outcome(response: HttpResponse): LinkPreviewOutcome = outcome(response.status, response.body)

    /** A 200 is validated ([LinkPreview.validated]), a 429 with `retryAfter` asks to wait, anything else is unavailable. */
    public fun outcome(
        status: Int,
        body: String,
    ): LinkPreviewOutcome {
        val json =
            try {
                SyncJson.parseToJsonElement(body) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
        if (status == 429) {
            val seconds = number(json?.get("retryAfter"))?.takeIf { it.isFinite() && it >= 0 } ?: return LinkPreviewOutcome.Unavailable
            return LinkPreviewOutcome.RetryAfter(seconds)
        }
        if (status != 200 || json == null) return LinkPreviewOutcome.Unavailable
        val preview = fromReply(json)?.validated() ?: return LinkPreviewOutcome.Unavailable
        return LinkPreviewOutcome.Preview(preview)
    }

    /**
     * A reply's fields read leniently, one by one, so a bad field is dropped rather than losing the whole preview. Null
     * without a string title (ServicesLinkPreviewService.swift:79-92).
     */
    private fun fromReply(reply: JsonObject): LinkPreview? {
        val title = reply.string("title") ?: return null
        val price =
            (reply["price"] as? JsonObject)?.let { price ->
                val amount = integer(price["amountMinor"])
                val currency = price.string("currency")
                if (amount != null && currency != null) LinkPreview.Price(amount, currency) else null
            }
        val icon =
            (reply["icon"] as? JsonObject)?.let { icon ->
                val mimeType = icon.string("mimeType")
                val base64 = icon.string("base64")
                if (mimeType != null && base64 != null) LinkPreview.Icon(mimeType, base64) else null
            }
        return LinkPreview(title, reply.string("imageURL"), price, icon)
    }

    /** A JSON number (not a string, a boolean or null), as iOS reads an `NSNumber` that isn't a boolean. */
    private fun number(element: JsonElement?): Double? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive.isString || primitive.booleanOrNull != null) return null
        return primitive.doubleOrNull
    }

    /** A JSON number with no fraction that fits a Long (ServicesLinkPreviewService.swift:94-100). */
    private fun integer(element: JsonElement?): Long? {
        val value = number(element) ?: return null
        if (!value.isFinite() || value % 1.0 != 0.0 || value < -LONG_LIMIT || value >= LONG_LIMIT) return null
        return value.toLong()
    }

    /** 2^63, the first double past Long's range. */
    private const val LONG_LIMIT = 9.223372036854775807E18
}
