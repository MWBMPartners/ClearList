package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.BarcodeLookupException
import com.mwbm.clearlist.core.featureslogic.BarcodeProduct
import com.mwbm.clearlist.core.featureslogic.BarcodeProducts
import com.mwbm.clearlist.core.featureslogic.BarcodeScanError
import com.mwbm.clearlist.core.network.BarcodeLookupClient
import com.mwbm.clearlist.core.network.BarcodeLookupResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * A scanned barcode's product on Open Food Facts (iOS `BarcodeScannerService.lookup`, ServicesBarcodeScannerService.swift):
 * its name, emoji and aisle, or why there's none: not found (also any reply but a found product with a name) or a
 * network error.
 */
public class BarcodeLookup(
    private val client: BarcodeLookupClient,
) {
    public suspend fun product(barcode: String): Result<BarcodeProduct> {
        val result =
            try {
                client.lookup(barcode)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Anything else the connection throws reads as iOS's `URLSession` failing.
                BarcodeLookupResult.NetworkError
            }
        return when (result) {
            is BarcodeLookupResult.Found -> BarcodeProducts.fromResponse(result.body)
            BarcodeLookupResult.NotFound -> Result.failure(BarcodeLookupException(BarcodeScanError.PRODUCT_NOT_FOUND))
            BarcodeLookupResult.NetworkError -> Result.failure(BarcodeLookupException(BarcodeScanError.NETWORK_ERROR))
        }
    }
}

/**
 * The barcode scanner's lookups (iOS `BarcodeScannerSheet`, ViewsBarcodeScannerSheet.swift:36-46, :141-166): a code
 * the camera reads is looked up unless it's the one just read or a lookup is under way; found, the product goes to
 * [onFound] (the scanner closes and the list adds it); not found or offline, the reason shows for 2.5 s, then the same
 * code can be tried again. [cancel] (Cancel, or the scanner going) drops a lookup under way, so nothing is added after.
 */
public class BarcodeScanSession(
    private val scope: CoroutineScope,
    private val lookup: suspend (String) -> Result<BarcodeProduct>,
    private val onFound: (BarcodeProduct) -> Unit,
) {
    /** The status pill: looking up, or the last lookup's error (else "Point at a product barcode"). */
    public data class Status(
        val isLookingUp: Boolean = false,
        val error: String? = null,
    )

    private val current = MutableStateFlow(Status())
    public val status: StateFlow<Status> get() = current.asStateFlow()

    /** Stops a code read again and again from starting a lookup each time (iOS `lastScanned`). */
    private var lastScanned: String? = null
    private var lookupJob: Job? = null
    private var closed = false

    /** The camera read [code] (iOS `BarcodeCameraView`'s `onCode`). */
    public fun detected(code: String) {
        if (closed || code == lastScanned || current.value.isLookingUp) return
        lastScanned = code
        lookupJob?.cancel()
        lookupJob = scope.launch { look(code) }
    }

    private suspend fun look(code: String) {
        current.value = Status(isLookingUp = true)
        val result = lookup(code)
        // A cancelled lookup (Cancel, the scanner closing, a newer scan) adds nothing.
        val product = result.getOrNull()
        if (product != null) {
            closed = true
            onFound(product)
            return
        }
        val reason = (result.exceptionOrNull() as? BarcodeLookupException)?.reason ?: BarcodeScanError.NETWORK_ERROR
        current.value = Status(error = reason.message)
        // The error clears and the same code may be tried again after 2.5 s.
        delay(ERROR_SHOWN_MILLIS)
        current.value = Status()
        lastScanned = null
    }

    /** Cancel, or the scanner closing (iOS `lookupTask?.cancel()`): a lookup under way is dropped. */
    public fun cancel() {
        closed = true
        lookupJob?.cancel()
        lookupJob = null
    }

    /** The scanner shows again: as fresh as a new sheet (iOS's `@State` starts over). */
    public fun reopen() {
        cancel()
        closed = false
        lastScanned = null
        current.value = Status()
    }

    public companion object {
        /** How long a failed lookup's reason shows before the scanner tries again (iOS 2.5 s). */
        public const val ERROR_SHOWN_MILLIS: Long = 2_500
    }
}
