package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.sync.string
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The account's AI receipt-scan allowance as the server reports it (iOS `ScanBalance`). Counts never go below zero. */
public data class ScanBalance(
    val remaining: Int,
    val perMonth: Int = DEFAULT_PER_MONTH,
    /** The first instant of next month (UTC), when the allowance resets. */
    val resetsAt: Instant? = null,
) {
    /** When the allowance next resets: the server's date, or the first of next month (UTC) from older servers. */
    public fun resetDate(now: Instant = Instant.now()): Instant = resetsAt ?: startOfNextMonthUtc(now)

    public companion object {
        public const val DEFAULT_PER_MONTH: Int = 4

        public fun of(
            remaining: Int,
            perMonth: Int = DEFAULT_PER_MONTH,
            resetsAt: Instant? = null,
        ): ScanBalance = ScanBalance(maxOf(0, remaining), maxOf(0, perMonth), resetsAt)

        /** `{"freeScansRemaining", "freeScansPerMonth"?, "resetsAt"?}`; null without a remaining count. */
        public fun from(json: JsonObject): ScanBalance? {
            val remaining = json["freeScansRemaining"]?.jsonPrimitive?.intOrNull ?: return null
            val perMonth = json["freeScansPerMonth"]?.let { it.jsonPrimitive.intOrNull } ?: DEFAULT_PER_MONTH
            val resetsAt = json["resetsAt"]?.let { SupabaseTimestamp.parse(runCatching { it.jsonPrimitive.content }.getOrNull()) }
            return of(remaining, perMonth, resetsAt)
        }

        /** `clearlist_scan_balance` answers with one object; a set-returning version would answer with a one-row array. */
        public fun decodeRpc(body: String): ScanBalance {
            val element =
                try {
                    Json.parseToJsonElement(body)
                } catch (e: IllegalArgumentException) {
                    throw SupabaseError.DecodingFailed(e.message ?: "clearlist_scan_balance")
                }
            val row = (element as? JsonObject) ?: ((element as? JsonArray)?.firstOrNull() as? JsonObject)
            return row?.let(::from) ?: throw SupabaseError.DecodingFailed("clearlist_scan_balance returned no row")
        }

        public fun startOfNextMonthUtc(after: Instant): Instant {
            val date = after.atZone(ZoneOffset.UTC).toLocalDate()
            return date
                .withDayOfMonth(1)
                .plusMonths(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
        }
    }
}

/** The server refused an AI scan because this month's allowance is used up (HTTP 402 `scan_limit`). */
public class ScanLimitError(
    public val balance: ScanBalance,
    public val serverMessage: String,
    now: Instant = Instant.now(),
    locale: Locale = Locale.getDefault(),
) : Exception("$serverMessage ${ScanBalanceText.resets(balance, now, locale)}."),
    LocalizedError {
    public companion object {
        /** The typed refusal for a 402 `scan_limit` body; null for anything else. */
        public fun from(
            status: Int,
            body: String,
        ): ScanLimitError? {
            if (status != 402) return null
            val json = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            if (json["code"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } != "scan_limit") return null
            val balance = ScanBalance.from(json) ?: ScanBalance.of(0)
            val message =
                json["error"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }?.takeIf { it.isNotEmpty() }
                    ?: "You've used your ${balance.perMonth} free AI scans this month."
            return ScanLimitError(balance, message)
        }
    }
}

/** The allowance's wording (iOS `ScanBalanceText`). */
public object ScanBalanceText {
    /** "3 of 4 left this month". */
    public fun summary(balance: ScanBalance): String = "${balance.remaining} of ${balance.perMonth} left this month"

    /** "AI scans: 3 of 4 left this month", or "No AI scans left · Resets 1 Nov". */
    public fun scannerLine(
        balance: ScanBalance,
        now: Instant = Instant.now(),
        locale: Locale = Locale.getDefault(),
    ): String = if (balance.remaining > 0) "AI scans: ${summary(balance)}" else "No AI scans left · ${resets(balance, now, locale)}"

    /** "Resets 1 Nov": the UTC date, since the allowance follows the UTC calendar month. */
    public fun resets(
        balance: ScanBalance,
        now: Instant = Instant.now(),
        locale: Locale = Locale.getDefault(),
    ): String = "Resets " + DateTimeFormatter.ofPattern("d MMM", locale).withZone(ZoneOffset.UTC).format(balance.resetDate(now))
}

/** A `parse-receipt` success (API_CONTRACT §3.10). Older servers send no allowance, so [balance] is null. */
public data class ReceiptResponse(
    val receipt: SupabaseReceipt,
    val balance: ScanBalance?,
)

@Serializable
public data class SupabaseReceipt(
    val storeName: String,
    val date: String? = null,
    val paymentMethod: String? = null,
    val subtotal: Double? = null,
    val tax: Double? = null,
    val total: Double? = null,
    val items: List<SupabaseReceiptItem>,
)

@Serializable
public data class SupabaseReceiptItem(
    val name: String,
    val normalizedName: String,
    val quantity: Int,
    val unitPrice: Double,
    val totalPrice: Double,
    val confidence: Double,
)

/**
 * `parse-receipt`'s `mode: "bill"` success (M7 §3.4; iOS `SupabaseBillResponse`, ServicesSupabaseManager.swift:161-168).
 * The allowance fields read exactly as a receipt's ([balance] is null from a server that sends none).
 */
public data class BillResponse(
    val bill: SupabaseBill,
    val balance: ScanBalance?,
)

/** The bill reader isn't on this server yet: it answered a bill scan with a grocery receipt (iOS `BillScanError`, ServicesBillScanService.swift:14-22). */
public sealed class BillScanError(
    message: String,
) : Exception(message),
    LocalizedError {
    public class Unavailable : BillScanError("Bill reading isn't available yet.")
}

/**
 * A scanned bill in integer minor units of [currency] (the server's `parseBillJson`; iOS `SupabaseBill`,
 * ServicesSupabaseManager.swift:210-252). Read leniently, as iOS decodes it: a field of the wrong type reads as missing,
 * and a line that doesn't decode (no name, a total that isn't a whole number) is skipped rather than failing the scan.
 * `BillScanner.draft` bounds the rest.
 */
public data class SupabaseBill(
    val merchant: String? = null,
    val date: String? = null,
    val currency: String? = null,
    val currencyFromReceipt: Boolean? = null,
    val lines: List<SupabaseBillLine> = emptyList(),
    val subtotalMinor: Long? = null,
    val serviceMinor: Long? = null,
    val tipMinor: Long? = null,
    val taxMinor: Long? = null,
    val taxIncludedMinor: Long? = null,
    val discountMinor: Long? = null,
    val totalMinor: Long? = null,
) {
    public companion object {
        /** [json] as a bill; a bill without a `lines` array doesn't decode ([SupabaseError.DecodingFailed]). */
        public fun from(json: JsonObject): SupabaseBill {
            val lines = json["lines"] as? JsonArray ?: throw SupabaseError.DecodingFailed("parse-receipt's bill has no lines")
            return SupabaseBill(
                merchant = json.string("merchant"),
                date = json.string("date"),
                currency = json.string("currency"),
                currencyFromReceipt = json.bool("currencyFromReceipt"),
                lines = lines.mapNotNull { (it as? JsonObject)?.let(SupabaseBillLine::from) },
                subtotalMinor = json.whole("subtotalMinor"),
                serviceMinor = json.whole("serviceMinor"),
                tipMinor = json.whole("tipMinor"),
                taxMinor = json.whole("taxMinor"),
                taxIncludedMinor = json.whole("taxIncludedMinor"),
                discountMinor = json.whole("discountMinor"),
                totalMinor = json.whole("totalMinor"),
            )
        }
    }
}

/** One line of a scanned bill (iOS `SupabaseBillLine`, ServicesSupabaseManager.swift:254-259). */
public data class SupabaseBillLine(
    val name: String,
    val quantity: Long? = null,
    val unitPriceMinor: Long? = null,
    val totalMinor: Long,
) {
    public companion object {
        /** Null when it has no name or no whole total (iOS skips it: `Lossy`). */
        public fun from(json: JsonObject): SupabaseBillLine? {
            val name = json.string("name") ?: return null
            val total = json.whole("totalMinor") ?: return null
            return SupabaseBillLine(name, json.whole("quantity"), json.whole("unitPriceMinor"), total)
        }
    }
}

/** A whole JSON number (never a boolean or a string), as Swift's `decodeIfPresent(Int64.self)` reads one. */
private fun JsonObject.whole(key: String): Long? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

/**
 * `parse-receipt`'s `mode: "booking"` success (M9b design §1.6, §1.8; iOS `SupabaseBookingResponse`,
 * ServicesSupabaseManager.swift). [entries] are the reply's `booking.entries` as they came: `BookingEntry.listFromJson`
 * (`:core:features-logic`) reads them leniently, so one that doesn't decode is skipped, never failing the scan. The
 * allowance fields read exactly as a receipt's ([balance] is null from a server that sends none).
 */
public data class BookingResponse(
    val entries: JsonElement?,
    val truncated: Boolean,
    val balance: ScanBalance?,
)

/** The server has no booking mode yet (422 `Unsupported mode`, or a 200 without a `booking`; iOS `BookingImportError`). */
public sealed class BookingImportError(
    message: String,
) : Exception(message),
    LocalizedError {
    public class Unavailable : BookingImportError(UNAVAILABLE_MESSAGE)

    public companion object {
        /** The 422 an older server answers a booking scan with. */
        public const val UNSUPPORTED_MODE: String = "Unsupported mode"
        public const val UNAVAILABLE_MESSAGE: String = "Booking import isn't available yet."
    }
}

/** What a booking scan sends (exactly one source is sent; iOS `BookingScanSource`). */
public sealed interface BookingScanSource {
    public data class Text(
        val text: String,
    ) : BookingScanSource

    /** A JPEG, standard base64. */
    public data class Image(
        val base64: String,
    ) : BookingScanSource

    /** A PDF, standard base64. */
    public data class Pdf(
        val base64: String,
    ) : BookingScanSource
}
