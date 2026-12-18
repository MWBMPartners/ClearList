package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.featureslogic.ReceiptParser
import com.mwbm.clearlist.core.featureslogic.ReceiptQuantity
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.BillResponse
import com.mwbm.clearlist.core.network.RedactionAttachment
import com.mwbm.clearlist.core.network.ScanLimitError
import com.mwbm.clearlist.core.network.SupabaseBill
import com.mwbm.clearlist.core.network.SupabaseError
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import kotlin.math.abs

/** What a scan produced: the draft for the editor, and why the AI didn't read it (shown above the review), if it didn't. */
public data class BillScanOutcome(
    val draft: BillDraft,
    val aiFallbackMessage: String?,
)

/**
 * Reading a restaurant bill (holiday plan M7 §5.3; iOS `BillScanService`, ServicesBillScanService.swift): signed in, the
 * photo goes to `parse-receipt` in bill mode ([parseBill], `SupabaseRpc.parseBill`), which spends one of the month's AI
 * scans (shared with receipts; the server gives it back on any failure); then, or signed out, the text recognised on the
 * device is parsed ([ReceiptParser]). Never the personal Anthropic key (decision D12). The result is a [BillDraft] for the
 * editor, bounded.
 */
public class BillScanner(
    private val auth: AuthClient,
    private val parseBill: suspend (base64: String, currencyHint: String?, redaction: RedactionAttachment?) -> BillResponse,
    private val allowance: ScanAllowance,
    private val redaction: PhotoRedaction,
    /** The device's currency (Settings ▸ Currency): the hint, and OCR's currency. */
    private val currency: () -> String,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** Whether a scan goes to the AI first: signed in (iOS `usingClaudeVision = SupabaseManager.shared.isAuthenticated`). */
    public val usesAi: Boolean get() = auth.isAuthenticated

    /** An empty draft in the device's currency, for "Enter Bill Manually" (iOS `BillDraft(currency: CurrencyFormat.currencyCode)`). */
    public fun emptyDraft(): BillDraft = BillDraft(currency = currency())

    /**
     * Reads [photo] as a bill (iOS `scan(image:)`, :90-117): signed in, through parse-receipt's bill mode (recording the
     * allowance it reports), then on-device OCR when that fails; signed out, OCR only.
     */
    public suspend fun scan(
        photo: ReceiptPhoto,
        onDeviceOnly: Boolean = false,
    ): BillScanOutcome {
        val code = currency()
        return outcome(
            signedIn = auth.isAuthenticated && !onDeviceOnly,
            ai = {
                // Painted over on the device first (GDPR sweep DV-02): the unpainted bitmap is never encoded or sent, and a
                // photo that can't be painted ends the AI read, so the device's own text reads the bill.
                redaction.scan(photo::redactable) { upload ->
                    val lease = auth.accountLease
                    val response =
                        try {
                            parseBill(Base64.getEncoder().encodeToString(upload.jpeg), code, upload.attachment)
                        } catch (limit: ScanLimitError) {
                            allowance.record(limit.balance, lease)
                            throw limit
                        }
                    if (response.balance != null) allowance.record(response.balance, lease) else allowance.refreshLater()
                    draft(response.bill, code)
                }
            },
            ocr = {
                val lines = photo.recognisedLines()
                currentCoroutineContext().ensureActive()
                draft(ReceiptParser.parse(lines, clock(), zone()), code)
            },
        )
    }

    public companion object {
        /**
         * The server's bill as a draft, bounded (iOS `draft(from:hint:)`, :31-51): its currency when it's valid, else
         * [hint], else GBP (`currencyFromReceipt` false then); quantities 1…999 (missing → 1); a negative unit price dropped;
         * the discount as its absolute value; amounts 0…10⁹; names and the merchant cut; a real date or none; at most 300
         * lines. A line without a name is dropped.
         */
        public fun draft(
            bill: SupabaseBill,
            hint: String?,
        ): BillDraft {
            val printed = BillDraft.validCurrency(bill.currency)
            return BillDraft(
                currency = printed ?: BillDraft.validCurrency(hint) ?: "GBP",
                source = BillSource.SCAN,
                currencyFromReceipt = printed != null && bill.currencyFromReceipt == true,
                merchant = bill.merchant,
                billDate = bill.date,
                lines =
                    bill.lines.map {
                        BillDraft.Line(
                            name = it.name,
                            quantity = it.quantity ?: 1,
                            unitPriceMinor = it.unitPriceMinor?.takeIf { unit -> unit >= 0 },
                            totalMinor = it.totalMinor,
                        )
                    },
                service = BillMath.Extra(bill.serviceMinor ?: 0, BillSplit.PRO_RATA),
                tip = BillMath.Extra(bill.tipMinor ?: 0, BillSplit.PRO_RATA),
                tax = BillMath.Extra(bill.taxMinor ?: 0, BillSplit.PRO_RATA),
                discount = BillMath.Extra(bill.discountMinor?.let(::abs) ?: 0, BillSplit.PRO_RATA),
                taxIncludedMinor = bill.taxIncludedMinor,
                receiptTotalMinor = bill.totalMinor,
            ).bounded()
        }

        /**
         * The line shown when the AI path failed and OCR read the bill instead (iOS `fallbackMessage(for:)`,
         * ServicesBillScanService.swift:53-65): a refusal of the bill reader (too large, no lines, declined) as the server
         * wrote it, since it is already written for people, not "Supabase error 422: …"; else the error's own words (a scan
         * limit's with its reset date, an account being deleted, an older server's `BillScanError.Unavailable`), or one
         * plain sentence for anything that wasn't written for people ([ReceiptScanErrorText]).
         */
        public fun fallbackMessage(error: Throwable): String =
            if (error is SupabaseError.Http &&
                error.serverMessage != SupabaseError.ACCOUNT_UNAVAILABLE &&
                SwiftText.trimmed(error.serverMessage).isNotEmpty()
            ) {
                error.serverMessage
            } else {
                ReceiptScanErrorText.of(error)
            }

        /**
         * The scan with its two readers: [ai] when signed in, and when it fails (or signed out) [ocr]. A failure becomes
         * `aiFallbackMessage`; signed out there's none (iOS `outcome(signedIn:ai:ocr:)`, :63-73). Only the scan itself being
         * cancelled stops it: an account change mid-request falls back to OCR, as iOS does.
         */
        public suspend fun outcome(
            signedIn: Boolean,
            ai: suspend () -> BillDraft,
            ocr: suspend () -> BillDraft,
        ): BillScanOutcome {
            if (!signedIn) return BillScanOutcome(ocr(), null)
            return try {
                BillScanOutcome(ai(), null)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                BillScanOutcome(ocr(), fallbackMessage(e))
            }
        }

        /**
         * An amount the OCR read as minor units of [code]: rounded half up at the ISO 4217 exponent; null when it isn't a
         * finite number within 10⁹ (iOS `ocrMinor`, :75-84, `NSDecimalNumber` `.plain`: half away from zero).
         */
        public fun ocrMinor(
            value: Double,
            code: String,
        ): Long? {
            if (!value.isFinite() || abs(value) > ServerBounds.BILL_MAX_MINOR.toDouble()) return null
            val exponent = MinorUnits.exponent(code)
            return BigDecimal(value.toString()).setScale(exponent, RoundingMode.HALF_UP).movePointRight(exponent).toLong()
        }

        /**
         * On-device OCR's receipt as a draft (iOS `draft(fromOCR:currency:)`, :119-137): each item a line (quantity 1…999,
         * its total in minor units, a negative one taken off as discount), the store's name as the merchant unless it's
         * unknown, and the printed total. The currency is the device's, so `currencyFromReceipt` is false.
         */
        public fun draft(
            receipt: ParsedReceipt,
            currency: String,
        ): BillDraft {
            val code = BillDraft.validCurrency(currency) ?: "GBP"
            var discount = 0L
            val lines = mutableListOf<BillDraft.Line>()
            for (item in receipt.items) {
                val total = ocrMinor(item.totalPrice, code) ?: continue
                if (total < 0) {
                    discount += -total
                    continue
                }
                val quantity = ReceiptQuantity.clamped(item.quantity).toLong()
                val unit = ocrMinor(item.unitPrice, code)?.takeIf { it >= 0 && quantity > 1 }
                lines += BillDraft.Line(name = item.name, quantity = quantity, unitPriceMinor = unit, totalMinor = total)
            }
            return BillDraft(
                currency = code,
                source = BillSource.SCAN,
                currencyFromReceipt = false,
                merchant = receipt.storeName.takeIf { it != "Unknown Store" },
                lines = lines,
                discount = BillMath.Extra(discount, BillSplit.PRO_RATA),
                receiptTotalMinor = receipt.total?.let { ocrMinor(it, code) }?.takeIf { it >= 0 },
            ).bounded()
        }
    }
}
