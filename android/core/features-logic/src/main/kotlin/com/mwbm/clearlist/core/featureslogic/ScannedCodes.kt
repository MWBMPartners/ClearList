package com.mwbm.clearlist.core.featureslogic

/**
 * The kinds of code the barcode scanner reads (iOS `BarcodeScannerSheet.wantedCodeTypes`, ViewsBarcodeScannerSheet.swift:169):
 * EAN-13, which takes UPC-A in on iOS, EAN-8, UPC-E and Code 128. ML Kit reports UPC-A as a kind of its own.
 */
public enum class ScannedFormat { EAN_13, EAN_8, UPC_A, UPC_E, CODE_128 }

/** What the scanner looks a read code up as. */
public object ScannedCodes {
    private val twelveDigits = Regex("^[0-9]{12}$")

    /**
     * The code as iOS's scanner reads it: AVFoundation reads a UPC-A as the EAN-13 it is, its 12 digits after a 0,
     * where ML Kit gives the 12 digits, so a UPC-A gets its 0 and both look the product up alike. Anything else as read.
     */
    public fun value(
        format: ScannedFormat,
        raw: String,
    ): String = if (format == ScannedFormat.UPC_A && twelveDigits.matches(raw)) "0$raw" else raw
}
