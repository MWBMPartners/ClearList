package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.featureslogic.ScannedListItems
import com.mwbm.clearlist.core.featureslogic.ScannedListLines
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where Scan List is (iOS `OCRScanSheet.ScanPhase`). */
public enum class OcrScanPhase {
    /** "Scan a List": the camera or the photo library. */
    PICK_SOURCE,

    /** "Reading text…". */
    PROCESSING,

    /** The lines read, to choose from and add. */
    PREVIEW,

    /** "No Text Found". */
    NO_TEXT,
}

/** What Scan List shows: its phase, and once a photo is read its lines and which are chosen (iOS `items`). */
@Immutable
public data class OcrScanState(
    val phase: OcrScanPhase = OcrScanPhase.PICK_SOURCE,
    val items: ScannedListItems = ScannedListItems.of(emptyList()),
)

/**
 * Scan List (iOS `OCRScanSheet`, ViewsOCRScanSheet.swift:27-353): a photo from the camera or the library is read on the
 * device (iOS `ReceiptScannerService.recogniseText`; here the receipt scanner's ML Kit recogniser, its lines as it
 * finds them) and its lines become items (`ScannedListLines`), each with the emoji the person chose for its name; none
 * is "No Text Found". A newer photo replaces the read under way, and [close] (the sheet going) stops it. One per
 * showing of the sheet; adding is the list's (the sheet hands it [OcrScanState.items]' chosen names).
 */
@HiltViewModel
public class OcrScanViewModel
    @Inject
    constructor(
        private val images: ReceiptImages,
        private val recognizer: ReceiptTextRecognizer,
        private val emoji: RememberedEmoji,
    ) : ViewModel() {
        private val scan = MutableStateFlow(OcrScanState())
        private var reading: Job? = null

        public val state: StateFlow<OcrScanState> = scan.asStateFlow()

        /** A photo from the camera (iOS `phase = .processing; performOCR(on:)`). */
        public fun process(photo: Bitmap) {
            reading?.cancel()
            scan.value = OcrScanState(phase = OcrScanPhase.PROCESSING)
            reading = viewModelScope.launch { read(photo) }
        }

        /**
         * A photo picked from the library: read once it's open. One that won't open has no text to read (iOS's
         * recogniser gives no lines for an image without pixels).
         */
        public fun process(uri: Uri) {
            reading?.cancel()
            scan.value = OcrScanState(phase = OcrScanPhase.PROCESSING)
            reading =
                viewModelScope.launch {
                    val photo = images.load(uri)
                    if (photo == null) scan.value = OcrScanState(phase = OcrScanPhase.NO_TEXT) else read(photo)
                }
        }

        private suspend fun read(photo: Bitmap) {
            val lines = recognizer.recognise(photo).map { it.text }
            // The emoji resolve as they will when added, so the person's own choices show.
            val parsed = ScannedListLines.parse(lines, emoji.remembered())
            scan.value =
                if (parsed.isEmpty()) {
                    OcrScanState(phase = OcrScanPhase.NO_TEXT)
                } else {
                    OcrScanState(phase = OcrScanPhase.PREVIEW, items = ScannedListItems.of(parsed))
                }
        }

        /** A row's tap: the line at [index] left out or brought back. */
        public fun toggle(index: Int) {
            scan.update { it.copy(items = it.items.toggled(index)) }
        }

        /** Select All, or Deselect All. */
        public fun toggleAll() {
            scan.update { it.copy(items = it.items.allToggled()) }
        }

        /** Rescan (the preview's) and Try Again (No Text Found's): back to the sources, the lines dropped. */
        public fun pickAgain() {
            reading?.cancel()
            reading = null
            scan.value = OcrScanState()
        }

        /** The sheet closed mid-read (iOS `onDisappear`): stop reading. */
        public fun close() {
            reading?.cancel()
            reading = null
        }
    }
