package com.mwbm.clearlist

import com.mwbm.clearlist.core.data.GrocerySplit
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.shell.GrocerySplitShowing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * The shell gives the receipt review and Receipt details the grocery split's sheet (holiday plan M9.9,
 * docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7.3). `:feature:receipts` can't reach `:feature:bills`, so the review finds
 * the sheet through `LocalGrocerySplitHost`; without it, Split Receipt closes the review at once and nothing is split, with no error.
 * Receipt details' sheet is kept by [GrocerySplitShowing] over a configuration change (the M9d Android review): pinned here.
 */
class GrocerySplitEntriesSourcesTest {
    private val shell = File("src/main/kotlin/com/mwbm/clearlist/shell/ClearlistShell.kt").readText()

    @Test
    fun `the review finds the split sheet through the shell's host, around every screen`() {
        assertTrue("GrocerySplitHost { request, onClosed -> GrocerySplitSheet(request, onClosed) }" in shell)
        // Provided inside the signed-in shell, around all it shows: the scanner opens from four modules.
        val main = shell.indexOf("is Gate.Main ->")
        val provided = shell.indexOf("CompositionLocalProvider(LocalGrocerySplitHost provides grocerySplitHost) {")
        val screens = shell.indexOf("MainShell(")
        val scanner = shell.indexOf("ReceiptScanner(onDismiss = { receiptScan = null })")
        assertTrue("$main < $provided < $screens, $scanner", main in 0 until provided && provided < screens && provided < scanner)
    }

    @Test
    fun `receipt details hands its split to the shell's sheet, kept over a configuration change`() {
        assertTrue("val splitShowing = hiltViewModel<GrocerySplitShowing>()" in shell)
        assertTrue("val grocerySplit = splitShowing.request(current.lease.generation)" in shell)
        assertTrue("onSplit = { splitShowing.show(current.lease.generation, it) }," in shell)
        assertTrue("GrocerySplitSheet(request, onClosed = splitShowing::closed)" in shell)
    }

    @Test
    fun `the offer reads the phone's zone through DeviceZone at each ask`() {
        val module = File("src/main/kotlin/com/mwbm/clearlist/di/GrocerySplitModule.kt").readText()
        assertTrue(module.contains("deviceZone: DeviceZone,"))
        assertTrue(module.contains("deviceZone::current,\n        )"))
        assertFalse(module.contains("systemDefault"))
    }

    @Test
    fun `the kept split sheet is the asking account's until it closes`() {
        val request =
            GrocerySplitRequest(
                ClearList(name = "Split shop", isSharedRemotely = true),
                GrocerySplitRequest.Kind.Split(
                    GrocerySplit.Receipt(UUID.randomUUID(), "Tesco", Instant.EPOCH, "GBP", 1.0, null, emptyList()),
                ),
            )
        val showing = GrocerySplitShowing()
        val account = UUID.randomUUID()
        assertNull(showing.request(account))
        showing.show(account, request)
        assertEquals(request, showing.request(account))
        assertNull("Another account's shell never shows it", showing.request(UUID.randomUUID()))
        showing.closed()
        assertNull(showing.request(account))
    }
}
