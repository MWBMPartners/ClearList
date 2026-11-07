package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals

/** The barcode scanner reads codes as iOS's does (AVFoundation reads a UPC-A as an EAN-13). */
class ScannedCodesTest {
    @Test
    fun `a UPC-A is looked up as the EAN-13 iOS reads, anything else as read`() {
        assertEquals("0036000291452", ScannedCodes.value(ScannedFormat.UPC_A, "036000291452"))
        assertEquals("5000112548167", ScannedCodes.value(ScannedFormat.EAN_13, "5000112548167"))
        assertEquals("96385074", ScannedCodes.value(ScannedFormat.EAN_8, "96385074"))
        assertEquals("01234565", ScannedCodes.value(ScannedFormat.UPC_E, "01234565"))
        assertEquals("ABC-123/x", ScannedCodes.value(ScannedFormat.CODE_128, "ABC-123/x"))
        // Only twelve ASCII digits are a UPC-A to pad (Arabic-Indic digits aren't, whatever the regex engine).
        assertEquals("٠٣٦٠٠٠٢٩١٤٥٢", ScannedCodes.value(ScannedFormat.UPC_A, "٠٣٦٠٠٠٢٩١٤٥٢"))
        assertEquals("03600029145", ScannedCodes.value(ScannedFormat.UPC_A, "03600029145"))
    }
}
