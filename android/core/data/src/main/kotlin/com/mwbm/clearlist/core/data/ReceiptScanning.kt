package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AiReceipt
import com.mwbm.clearlist.core.featureslogic.OcrLine
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.featureslogic.ReceiptParser
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.AnthropicReceiptClient
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ClaudeReceiptError
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.ReceiptResponse
import com.mwbm.clearlist.core.network.RedactionAttachment
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.ScanLimitError
import com.mwbm.clearlist.core.network.SupabaseError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException

/**
 * The signed-in account's AI receipt-scan allowance (iOS `ScanAllowance`, ServicesScanAllowance.swift:114-154): what
 * the server last reported for this account, never another account's. Confine it to one dispatcher (the main one),
 * as iOS keeps it on the main actor. Refreshes run in [scope], so one goes on even if the screen that asked closes.
 */
public class ScanAllowance(
    private val auth: AuthClient,
    private val fetch: suspend () -> ScanBalance,
    private val scope: CoroutineScope,
) {
    private data class Recorded(
        val scope: String,
        val balance: ScanBalance,
    )

    private val recorded = MutableStateFlow<Recorded?>(null)
    private var refreshing: Pair<AccountLease, Deferred<Unit>>? = null

    /** The signed-in account's allowance, null until the server has reported one (and whenever signed out). */
    public val current: ScanBalance?
        get() = recorded.value?.takeIf { auth.isAuthenticated && it.scope == auth.accountScope }?.balance

    /** [current] now, then each change: a reported allowance, signing in or out, another account. */
    public val balance: Flow<ScanBalance?> =
        combine(recorded, auth.account) { reported, account ->
            reported?.takeIf { account.isAuthenticated && it.scope == account.lease.scope }?.balance
        }.distinctUntilChanged()

    /** Records an allowance the server reported for the account that [lease] belonged to; another account's is dropped. */
    public fun record(
        balance: ScanBalance?,
        lease: AccountLease,
    ) {
        if (balance == null || lease != auth.accountLease) return
        recorded.value = Recorded(lease.scope, balance)
    }

    /**
     * Asks the server (`clearlist_scan_balance`), one request at a time per account; a failure leaves what was known.
     * Returns once the request has finished, unless the caller is cancelled first.
     */
    public suspend fun refresh() {
        if (!auth.isAuthenticated) return
        val lease = auth.accountLease
        refreshing?.takeIf { it.first == lease && !it.second.isCompleted }?.let { return it.second.await() }
        val task =
            scope.async {
                val balance =
                    try {
                        fetch()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                record(balance, lease)
            }
        refreshing = lease to task
        task.await()
        if (refreshing?.second === task) refreshing = null
    }

    /** iOS `Task { await ScanAllowance.shared.refresh() }`: a refresh nobody waits for. */
    public fun refreshLater() {
        scope.launch { refresh() }
    }
}

/**
 * Reads a receipt photo with Claude (iOS `ClaudeReceiptService`, ServicesClaudeReceiptService.swift:22-197): signed in,
 * through the `parse-receipt` Edge Function, whose Anthropic key lives on the server and which counts the month's free
 * scans ([ScanAllowance]); with the person's own key ([AnthropicKeyStore]) straight from the device, when signed out or
 * when the Edge Function has used up the allowance, is rate limited or is failing. Every amount is sanitised and every
 * product key re-derived on the device ([AiReceipt]).
 */
public class ClaudeReceiptService(
    private val auth: AuthClient,
    private val parseReceipt: suspend (base64: String, redaction: RedactionAttachment?) -> ReceiptResponse,
    private val keys: AnthropicKeyStore,
    private val anthropic: AnthropicReceiptClient,
    private val allowance: ScanAllowance,
    private val redaction: PhotoRedaction,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** Whether any AI path is open: signed in (the Edge Function), or a personal key saved. */
    public val isConfigured: Boolean get() = auth.isAuthenticated || keys.apiKey != null

    /**
     * Reads [photo]. Signed in, it is painted over on the device first ([PhotoRedaction], GDPR sweep DV-02), and the unpainted
     * bitmap is never encoded or sent; a fallback to the personal key sends the same painted upload. Throws
     * `PhotoRedactionRefused` (nothing was sent), [ClaudeReceiptError], [SupabaseError] or [ScanLimitError] (the month's scans
     * are used up and there's no personal key), or the transport's `IOException`; the scanner then reads the receipt on the device.
     */
    public suspend fun parse(photo: ReceiptPhoto): ParsedReceipt = parseReporting(photo).receipt

    /** A receipt read, and whether the person's own Anthropic key read it (GDPR sweep DEV-04). */
    public data class AiRead(
        val receipt: ParsedReceipt,
        val usedPersonalKey: Boolean,
    )

    /**
     * [parse], also saying whether the personal key read it: the direct route, or the fallback from the Edge Function.
     * Routing is unchanged, except that signed in the photo is painted over first. Signed out with a key there is no plan
     * to ask for, so that photo goes as it is (the person's own account; IMAGE_REDACTION §5, owner question 2).
     */
    public suspend fun parseReporting(photo: ReceiptPhoto): AiRead {
        val viaSupabase = auth.isAuthenticated
        if (!viaSupabase && keys.apiKey == null) throw ClaudeReceiptError.NoApiKey()
        if (viaSupabase) {
            var sent: ByteArray? = null
            try {
                val receipt =
                    redaction.scan(photo::redactable) { upload ->
                        sent = upload.jpeg
                        parseViaSupabase(Base64.getEncoder().encodeToString(upload.jpeg), upload.attachment)
                    }
                return AiRead(receipt, false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val key = keys.apiKey
                val painted = sent
                if (key == null || painted == null || !shouldRetryWithPersonalKey(e)) throw e
                return AiRead(parseDirect(Base64.getEncoder().encodeToString(painted), key), true)
            }
        }
        val key = keys.apiKey ?: throw ClaudeReceiptError.NoApiKey()
        val jpeg = photo.uploadJpeg() ?: throw ClaudeReceiptError.ImageEncodingFailed()
        return AiRead(parseDirect(Base64.getEncoder().encodeToString(jpeg), key), true)
    }

    private suspend fun parseDirect(
        base64: String,
        key: String,
    ): ParsedReceipt = AiReceipt.parseJson(anthropic.read(base64, key), clock(), zone()) ?: throw ClaudeReceiptError.JsonParseFailed()

    /** The Edge Function's receipt; the allowance it reports is recorded for the account that asked. */
    private suspend fun parseViaSupabase(
        base64: String,
        attachment: RedactionAttachment,
    ): ParsedReceipt {
        val lease = auth.accountLease
        val response =
            try {
                parseReceipt(base64, attachment)
            } catch (limit: ScanLimitError) {
                allowance.record(limit.balance, lease)
                throw limit
            }
        if (response.balance != null) allowance.record(response.balance, lease) else allowance.refreshLater()
        val receipt = response.receipt
        val parsed =
            AiReceipt.parsed(
                storeName = receipt.storeName,
                date = receipt.date,
                // iOS keeps the Edge Function's missing method as "unknown" (the personal-key path keeps nil).
                paymentMethod = receipt.paymentMethod ?: "unknown",
                subtotal = receipt.subtotal,
                tax = receipt.tax,
                total = receipt.total,
                lines =
                    receipt.items.map {
                        AiReceipt.Line(it.name, it.normalizedName, it.quantity.toLong(), it.unitPrice, it.totalPrice, it.confidence)
                    },
                now = clock(),
                zone = zone(),
            )
        // iOS sums the kept lines when the total is missing, which is 0 with none kept.
        return if (parsed.total == null) parsed.copy(total = 0.0) else parsed
    }

    public companion object {
        /**
         * The account's AI scans are used up (402), too many attempts failed (429) or the Edge Function is failing
         * (5xx): a personal key, which the scan allowance doesn't cover, can still read the receipt. Auth, decoding,
         * client and connection errors can't be helped by retrying elsewhere.
         */
        public fun shouldRetryWithPersonalKey(error: Throwable): Boolean =
            when (error) {
                is ScanLimitError, is SupabaseError.RateLimited -> true
                is SupabaseError.Http -> error.status == 429 || error.status in 500..599
                else -> false
            }
    }
}

/** What the scanner shows when the AI read fails (iOS `ErrorText.message(for: error)`, ViewsReceiptScannerView.swift). */
public object ReceiptScanErrorText {
    public fun of(error: Throwable): String = ErrorText.message(error)
}

/** One receipt photo as the scanner reads it. */
public interface ReceiptPhoto {
    /**
     * The JPEG as it is ([com.mwbm.clearlist.core.featureslogic.ReceiptUpload]); null when it can't be encoded. Only a personal
     * key signed out reads it so: every scan through the server sends [redactable]'s painted photo instead.
     */
    public suspend fun uploadJpeg(): ByteArray?

    /** The photo's text, read on the device and ready to be painted over (GDPR sweep DV-02); null when none was found. */
    public suspend fun redactable(): RedactablePhoto?

    /** The text recognised on the device, line by line from the top, with the recogniser's confidence in each. */
    public suspend fun recognisedLines(): List<OcrLine>
}

/**
 * The scanner's read of a photo (iOS `ReceiptScannerView.process`, ViewsReceiptScannerView.swift:319-384): with AI when
 * any AI path is open ([ClaudeReceiptService]), far more accurate on busy receipts; when that fails, [read] reports why
 * (the scanner shows it while it goes on) and the text recognised on the device is parsed instead ([ReceiptParser]).
 */
public class ReceiptScanner(
    private val ai: ClaudeReceiptService,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** Whether a scan starts with AI ("Analysing with AI…"). */
    public val usesAi: Boolean get() = ai.isConfigured

    public suspend fun read(
        photo: ReceiptPhoto,
        onDeviceOnly: Boolean = false,
        onPersonalKey: () -> Unit = {},
        onAiFailed: (message: String) -> Unit,
    ): ParsedReceipt {
        if (!onDeviceOnly && ai.isConfigured) {
            try {
                val read = ai.parseReporting(photo)
                if (read.usedPersonalKey) onPersonalKey()
                return read.receipt
            } catch (e: Exception) {
                // Only a scan that was itself cancelled stops here: the account changing mid-request also throws a
                // CancellationException (AccountRequestGate), and iOS reads that receipt on the device instead.
                currentCoroutineContext().ensureActive()
                onAiFailed(ReceiptScanErrorText.of(e))
            }
        }
        val lines = photo.recognisedLines()
        currentCoroutineContext().ensureActive()
        return ReceiptParser.parse(lines, clock(), zone())
    }
}
