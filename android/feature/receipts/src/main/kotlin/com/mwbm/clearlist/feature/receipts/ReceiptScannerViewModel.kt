package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.BillScanner
import com.mwbm.clearlist.core.data.ReceiptScanner
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.ParsedReceipt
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
)

/**
 * The receipt scanner (iOS `ReceiptScannerView`, ViewsReceiptScannerView.swift:14-279): a photo from the camera, the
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

        /** A photo from the camera (iOS `process(_:)`). */
        public fun process(photo: Bitmap) {
            processing?.cancel()
            processing = viewModelScope.launch { read(photo) }
        }

        /** A photo or document picked from the library or Files: read once it's open; one that won't open goes back. */
        public fun process(uri: Uri) {
            processing?.cancel()
            scan.value = ReceiptScannerState(phase = ScanPhase.PROCESSING, usingAi = usesAi)
            processing =
                viewModelScope.launch {
                    val photo = images.load(uri)
                    if (photo == null) scan.value = ReceiptScannerState() else read(photo)
                }
        }

        private suspend fun read(photo: Bitmap) {
            scan.value = ReceiptScannerState(phase = ScanPhase.PROCESSING, photo = photo, usingAi = usesAi)
            // "Scanning Receipt" shows as an ongoing notification while it reads (iOS `startReceiptScan`).
            endScanActivity()
            val token = activities.startReceiptScan().also { scanId = it }
            if (purpose == ScanPurpose.BILL) {
                val outcome = bills.scan(images.photo(photo))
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
                scanner.read(images.photo(photo)) { message ->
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
