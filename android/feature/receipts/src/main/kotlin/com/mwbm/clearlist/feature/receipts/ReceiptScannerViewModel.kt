package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AiScanNotice
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import com.mwbm.clearlist.core.data.BillScanner
import com.mwbm.clearlist.core.data.ReceiptScanner
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ScanBalance
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where the scanner is (iOS `ReceiptScannerView.ScanPhase`). */
public enum class ScanPhase {
    /** "Add Receipt": the camera, the photo library or Files. */
    PICK_SOURCE,

    /** Reading the photo: with AI, or on the device. */
    PROCESSING,

    /** "No Items Found": try another photo, or enter the items by hand. */
    NO_ITEMS,

    /** The receipt read, for review (M11c draws it). */
    REVIEW,
}

/** What the camera is for: a grocery receipt (the default), or a restaurant bill to split (holiday plan M7; iOS `ScanPurpose`). */
public enum class ScanPurpose {
    GROCERIES,
    BILL,
}

/** What the scanner shows. */
@Immutable
public data class ReceiptScannerState(
    val phase: ScanPhase = ScanPhase.PICK_SOURCE,
    /** The photo being read (iOS `capturedImage`): shown while parsing, then released. */
    val photo: Bitmap? = null,
    /** "Analysing with AI…" (iOS `usingClaudeVision`): an AI path is open and hasn't failed. */
    val usingAi: Boolean = false,
    /** Why the AI read failed, while the device reads the receipt instead (iOS `claudeError`). */
    val aiFallbackMessage: String? = null,
    /** The receipt read, once reading has finished (iOS `parsedReceipt`). */
    val parsed: ParsedReceipt? = null,
    /** The bill read, or an empty one to fill in by hand, for the editor (iOS `billDraft`; [ScanPurpose.BILL] only). */
    val billDraft: BillDraft? = null,
    /** The account's AI scans this month, once the server has said (iOS `scanAllowance.current`). */
    val allowance: ScanBalance? = null,
    /** The scan was read with the person's own Anthropic key (GDPR sweep DEV-04; iOS `usedPersonalKey`). */
    val usedPersonalKey: Boolean = false,
    /** A photo is waiting on the one-time AI notice (GDPR sweep DEV-01; iOS `noticeImage`). */
    val noticePending: Boolean = false,
)

/**
 * The receipt scanner (iOS `ReceiptScannerView`, ViewsReceiptScannerView.swift:17-392): a photo from the camera, the
 * library or Files is read with AI when an AI path is open ([ReceiptScanner]), else, or when that fails, on the device;
 * then to review, or "No Items Found" when nothing was read. A new photo replaces the read under way, and [close]
 * (the sheet going) stops it. The allowance is asked for when the scanner opens ([shown]).
 */
@HiltViewModel
public class ReceiptScannerViewModel
    @Inject
    constructor(
        private val scanner: ReceiptScanner,
        private val allowance: ScanAllowance,
        private val images: ReceiptImages,
        private val activities: ShoppingActivityService,
        private val bills: BillScanner,
        private val auth: AuthClient,
        private val notice: AiScanNoticeStore,
    ) : ViewModel() {
        /** What the camera is for; the scanner's sheet sets it when it shows. */
        public var purpose: ScanPurpose = ScanPurpose.GROCERIES
        private val scan = MutableStateFlow(ReceiptScannerState())
        private var processing: Job? = null

        /** The read under way's token for its ongoing notification (iOS `scanID`). */
        private var scanId: String? = null

        public val state: StateFlow<ReceiptScannerState> =
            combine(scan, allowance.balance) { current, balance -> current.copy(allowance = balance) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, ReceiptScannerState(allowance = allowance.current))

        /** The scanner opened (iOS `.task { await scanAllowance.refresh() }`). */
        public fun shown() {
            viewModelScope.launch { allowance.refresh() }
        }

        /** The photo or picked file held until the person has answered the AI notice. */
        private var held: Any? = null

        /** First AI scan on this account: the notice comes first, and the photo waits for the answer (iOS `process`). */
        private fun holdForNotice(source: Any): Boolean {
            if (!AiScanNotice.needed(if (auth.isAuthenticated) auth.accountScope else null, notice)) return false
            processing?.cancel()
            held = source
            scan.value = ReceiptScannerState(noticePending = true)
            return true
        }

        /** "Continue": remembered for this account, then the held photo is read with AI. */
        public fun continueNotice() {
            val source = held ?: return
            held = null
            if (auth.isAuthenticated) AiScanNotice.accept(auth.accountScope, notice)
            scan.update { it.copy(noticePending = false) }
            start(source, onDeviceOnly = false)
        }

        /** "Use On-Device": the held photo is read by the on-device OCR only, and nothing is remembered. */
        public fun useOnDevice() {
            val source = held ?: return
            held = null
            scan.update { it.copy(noticePending = false) }
            start(source, onDeviceOnly = true)
        }

        /** The notice was dismissed: the photo is dropped and the sources show again. */
        public fun dismissNotice() {
            held = null
            scan.update { it.copy(noticePending = false) }
        }

        private fun start(
            source: Any,
            onDeviceOnly: Boolean,
        ) {
            when (source) {
                is Bitmap -> process(source, onDeviceOnly)
                is Uri -> process(source, onDeviceOnly)
            }
        }

        /** A photo from the camera (iOS `process(_:)`). */
        public fun process(photo: Bitmap): Unit = process(photo, onDeviceOnly = false)

        private fun process(
            photo: Bitmap,
            onDeviceOnly: Boolean,
        ) {
            if (!onDeviceOnly && holdForNotice(photo)) return
            processing?.cancel()
            processing = viewModelScope.launch { read(photo, onDeviceOnly) }
        }

        /** A photo or document picked from the library or Files: read once it's open; one that won't open goes back. */
        public fun process(uri: Uri): Unit = process(uri, onDeviceOnly = false)

        private fun process(
            uri: Uri,
            onDeviceOnly: Boolean,
        ) {
            if (!onDeviceOnly && holdForNotice(uri)) return
            processing?.cancel()
            scan.value = ReceiptScannerState(phase = ScanPhase.PROCESSING, usingAi = usesAi && !onDeviceOnly)
            processing =
                viewModelScope.launch {
                    val photo = images.load(uri)
                    if (photo == null) scan.value = ReceiptScannerState() else read(photo, onDeviceOnly)
                }
        }

        private suspend fun read(
            photo: Bitmap,
            onDeviceOnly: Boolean = false,
        ) {
            scan.value = ReceiptScannerState(phase = ScanPhase.PROCESSING, photo = photo, usingAi = usesAi && !onDeviceOnly)
            // "Scanning Receipt" shows as an ongoing notification while it reads (iOS `startReceiptScan`).
            endScanActivity()
            val token = activities.startReceiptScan().also { scanId = it }
            if (purpose == ScanPurpose.BILL) {
                val outcome = bills.scan(images.photo(photo), onDeviceOnly)
                activities.updateReceiptScan(outcome.draft.lines.size, outcome.draft.merchant ?: "Bill", token)
                endScanActivity()
                scan.update {
                    it.copy(
                        phase = if (outcome.draft.lines.isEmpty()) ScanPhase.NO_ITEMS else ScanPhase.REVIEW,
                        photo = null,
                        aiFallbackMessage = outcome.aiFallbackMessage,
                        billDraft = outcome.draft,
                    )
                }
                return
            }
            // A newer photo ends it before starting its own, and closing ends it ([close]).
            val parsed =
                scanner.read(
                    images.photo(photo),
                    onDeviceOnly = onDeviceOnly,
                    onPersonalKey = { scan.update { it.copy(usedPersonalKey = true) } },
                ) { message ->
                    // A non-blocking note while the on-device read runs.
                    scan.update { it.copy(aiFallbackMessage = message, usingAi = false) }
                }
            activities.updateReceiptScan(parsed.items.size, parsed.storeName, token)
            endScanActivity()
            scan.update {
                it.copy(
                    phase = if (parsed.items.isEmpty()) ScanPhase.NO_ITEMS else ScanPhase.REVIEW,
                    photo = null,
                    parsed = parsed,
                )
            }
        }

        /** "Try Another Photo": back to the sources, the read dropped. */
        public fun tryAnotherPhoto() {
            scan.update { it.copy(phase = ScanPhase.PICK_SOURCE, photo = null, parsed = null, billDraft = null) }
        }

        /** "Enter Bill Manually": an empty bill in the device's currency, to fill in by hand (iOS `enterBillManually`). */
        public fun enterBillManually() {
            scan.update { it.copy(phase = ScanPhase.REVIEW, aiFallbackMessage = null, billDraft = bills.emptyDraft()) }
        }

        private val usesAi: Boolean get() = if (purpose == ScanPurpose.BILL) bills.usesAi else scanner.usesAi

        /** "Enter Items Manually": review the receipt as read, with no items. */
        public fun enterManually() {
            scan.update { it.copy(phase = ScanPhase.REVIEW) }
        }

        /** The scanner closed mid-read (iOS `onDisappear`): stop reading, and touch nothing. */
        public fun close() {
            processing?.cancel()
            processing = null
            endScanActivity()
        }

        /** Ends this scanner's receipt-scan notification, never a shopping trip's (iOS `endScanActivity`). */
        private fun endScanActivity() {
            val token = scanId ?: return
            scanId = null
            activities.endReceiptScan(token)
        }

        override fun onCleared() {
            endScanActivity()
        }
    }

/**
 * The scanner's photos and its on-device text recognition (public so the app's tests can swap them: Robolectric has
 * no ML Kit and no photo library).
 */
@Module
@InstallIn(SingletonComponent::class)
public interface ReceiptsModule {
    @Binds
    public fun receiptImages(images: AndroidReceiptImages): ReceiptImages

    @Binds
    public fun receiptTextRecognizer(recognizer: MlKitReceiptTextRecognizer): ReceiptTextRecognizer
}
