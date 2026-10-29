package com.mwbm.clearlist.feature.barcode

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.BarcodeLookup
import com.mwbm.clearlist.core.data.BarcodeScanSession
import com.mwbm.clearlist.core.featureslogic.BarcodeProduct
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject

/**
 * The barcode scanner (iOS `BarcodeScannerSheet`): each code the camera reads is looked up on Open Food Facts
 * ([BarcodeScanSession]); the product found goes out once on [found] (the scanner closes and the list adds it). One
 * per showing of the scanner; closing it ([close], or the scanner going) drops a lookup under way.
 */
@HiltViewModel
public class BarcodeScannerViewModel
    @Inject
    constructor(
        lookup: BarcodeLookup,
        /** The live view the screen shows. */
        public val camera: BarcodeCamera,
    ) : ViewModel() {
        private val products = MutableSharedFlow<BarcodeProduct>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        private val session = BarcodeScanSession(viewModelScope, lookup::product) { products.tryEmit(it) }

        /** The status pill: looking up, or why the last code gave nothing. */
        public val status: StateFlow<BarcodeScanSession.Status> get() = session.status

        /** The product found: the scanner closes and the list adds it. */
        public val found: SharedFlow<BarcodeProduct> get() = products.asSharedFlow()

        /** The scanner shows: as fresh as a new sheet. */
        public fun shown() {
            session.reopen()
        }

        /** The camera read [code]. */
        public fun detected(code: String) {
            session.detected(code)
        }

        /** Cancel, or the scanner closing (iOS `lookupTask?.cancel()`). */
        public fun close() {
            session.cancel()
        }

        override fun onCleared() {
            session.cancel()
        }
    }
