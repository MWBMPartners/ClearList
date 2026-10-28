package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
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
) : Exception("$serverMessage ${ScanBalanceText.resets(balance, now, locale)}.") {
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
