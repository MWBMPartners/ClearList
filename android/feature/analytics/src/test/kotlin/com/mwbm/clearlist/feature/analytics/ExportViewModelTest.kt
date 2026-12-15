package com.mwbm.clearlist.feature.analytics

import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.ExportDays
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.SpendingExport
import com.mwbm.clearlist.core.model.AisleCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The Export sheet's view model (iOS `ExportSheet`) over Room and the app's cache: the range it opens on, each file
 * written byte for byte as [SpendingExport] makes it (Excel's byte-order mark kept), the content Uri and MIME type the
 * share sheet gets, one export at a time, and a file that can't be written. In London and British English.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
class ExportViewModelTest : AnalyticsTestBase() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val london = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-10-29T10:00:00Z")

    private fun at(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Instant = LocalDateTime.of(year, month, day, hour, 0).atZone(london).toInstant()

    /** Newest first: today's shop credited to the Clubcard and Sam, one on the range's first day, and one before it. */
    private val receipts: List<Receipt> =
        listOf(
            Receipt(
                storeName = "Tesco, Extra",
                receiptDate = at(2026, 10, 29, hour = 9),
                total = 4.70,
                paymentMethod = "Contactless",
                loyaltyCardId = AnalyticsSamples.clubcard.id,
                householdMemberId = AnalyticsSamples.sam.id,
                createdAt = now,
                items =
                    listOf(
                        ReceiptItem.create("Semi Skimmed Milk", category = AisleCategory.DAIRY, unitPrice = 1.45),
                        ReceiptItem.create("Free Range Eggs", category = AisleCategory.DAIRY, quantity = 2, unitPrice = 1.85),
                        ReceiptItem.create("Clubcard Price", unitPrice = -0.45),
                    ),
            ),
            Receipt(
                storeName = "Corner Shop",
                receiptDate = at(2025, 10, 29, hour = 0),
                total = 2.15,
                createdAt = now,
                items = listOf(ReceiptItem.create("Apples \"Pink Lady\"", category = AisleCategory.PRODUCE, unitPrice = 2.15)),
            ),
            Receipt(
                storeName = "Last Year",
                receiptDate = at(2025, 10, 28, hour = 23),
                total = 1.0,
                createdAt = now,
                items = listOf(ReceiptItem.create("Bread", unitPrice = 1.0)),
            ),
        )

    private class Sheet(
        val vm: ExportViewModel,
    ) {
        val state: ExportState get() = vm.state.value
    }

    private suspend fun TestScope.sheet(files: ExportFiles = CacheExportFiles(context, StandardTestDispatcher(testScheduler))): Sheet {
        // The provider as the app's process starts it, from the manifest: attached, it forgets any earlier test's
        // cache folder (Robolectric gives each test its own; FileProvider keeps its roots in a static cache).
        val info =
            ProviderInfo().apply {
                authority = ExportFileProvider.authority(context)
                grantUriPermissions = true
                exported = false
            }
        Robolectric.buildContentProvider(ExportFileProvider::class.java).create(info)
        database(receipts)
        db.loyaltyCardDao().upsert(AnalyticsSamples.clubcard.toEntity())
        db.householdMemberDao().upsert(AnalyticsSamples.sam.toEntity())
        return Sheet(viewModel { ExportViewModel(store, files, clock(now)) })
    }

    private fun exported(name: String) = File(File(context.cacheDir, "exports"), name)

    /** What [kind] holds for the receipts from a year ago to today, as the ported logic writes it. */
    private fun expected(kind: SpendingExport): ByteArray =
        kind
            .csv(
                receipts.take(2),
                listOf(AnalyticsSamples.clubcard),
                listOf(AnalyticsSamples.sam),
                AnalyticsCalendar(london),
                ExportViewModel.monthLabel(java.util.Locale.UK, london),
            ).toByteArray(Charsets.UTF_8)

    @Test
    fun `it opens on a year ago to today`() =
        runTest {
            val sheet = sheet()
            assertEquals(ExportDays(LocalDate.of(2025, 10, 29), LocalDate.of(2026, 10, 29)), sheet.state.days)
            assertFalse(sheet.state.isExporting)
            assertNull(sheet.state.failure)
            assertNull(sheet.state.exported)
        }

    @Test
    fun `All Receipts writes every line in the range's days to the cache, byte for byte with Excel's mark`() =
        runTest {
            val sheet = sheet()
            sheet.vm.export(SpendingExport.ALL_RECEIPTS)
            assertTrue(sheet.state.isExporting)
            runCurrent()
            val file = checkNotNull(sheet.state.exported)
            assertFalse(sheet.state.isExporting)
            val bytes = exported("clearlist_receipts.csv").readBytes()
            assertArrayEquals(expected(SpendingExport.ALL_RECEIPTS), bytes)
            // UTF-8's byte-order mark, then iOS's header; the shop from before the range isn't in it.
            assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.copyOfRange(0, 3))
            val text = bytes.toString(Charsets.UTF_8)
            assertTrue(text.startsWith("\uFEFFReceipt Date,Store,Payment Method,Shopped By,Item Name,"))
            assertTrue(
                text.contains("2026-10-29,\"Tesco, Extra\",Contactless,Sam,Free Range Eggs,Dairy & Eggs,2,1.85,3.70,4.70,Tesco Clubcard,"),
            )
            assertTrue(text.contains("2025-10-29,Corner Shop,,,\"Apples \"\"Pink Lady\"\"\",Produce,1,2.15,2.15,2.15,,0\n"))
            assertFalse(text.contains("Last Year"))
            assertEquals("clearlist_receipts.csv", file.name)
            assertEquals("text/csv", file.mimeType)
        }

    @Test
    fun `the file is shared through the app's own provider, as text slash csv, and reads back the same`() =
        runTest {
            val sheet = sheet()
            sheet.vm.export(SpendingExport.ITEM_PRICES)
            runCurrent()
            val file = checkNotNull(sheet.state.exported)
            assertEquals(Uri.parse("content://${context.packageName}.exports/exports/clearlist_prices.csv"), file.uri)
            assertEquals("text/csv", context.contentResolver.getType(file.uri))
            val read = context.contentResolver.openInputStream(file.uri)!!.use { it.readBytes() }
            assertArrayEquals(expected(SpendingExport.ITEM_PRICES), read)
            sheet.vm.exportShared()
            assertNull(sheet.state.exported)
        }

    @Test
    fun `Monthly Summary names its months in the device's language`() =
        runTest {
            val sheet = sheet()
            sheet.vm.export(SpendingExport.MONTHLY_SUMMARY)
            runCurrent()
            val text = exported("clearlist_summary.csv").readText()
            assertEquals(expected(SpendingExport.MONTHLY_SUMMARY).toString(Charsets.UTF_8), text)
            assertEquals(
                "\uFEFFMonth,Total Spend,Trip Count,Average Per Trip,Top Store,Top Category\n" +
                    "Oct 2025,2.15,1,2.15,Corner Shop,Produce\n" +
                    "Oct 2026,4.70,1,4.70,\"Tesco, Extra\",Dairy & Eggs\n",
                text,
            )
        }

    @Test
    fun `the days chosen bound what's exported, each day whole, and a second export replaces the first file`() =
        runTest {
            val sheet = sheet()
            sheet.vm.setStartDay(LocalDate.of(2025, 10, 28))
            sheet.vm.setEndDay(LocalDate.of(2025, 10, 28))
            assertEquals(ExportDays(LocalDate.of(2025, 10, 28), LocalDate.of(2025, 10, 28)), sheet.state.days)
            sheet.vm.export(SpendingExport.ITEM_PRICES)
            runCurrent()
            assertEquals(
                "\uFEFFItem Name,Date,Store,Unit Price,Quantity\nBread,2025-10-28,Last Year,1.00,1\n",
                exported("clearlist_prices.csv").readText(),
            )
            sheet.vm.setEndDay(LocalDate.of(2025, 10, 27))
            sheet.vm.export(SpendingExport.ITEM_PRICES)
            runCurrent()
            assertEquals("\uFEFFItem Name,Date,Store,Unit Price,Quantity\n", exported("clearlist_prices.csv").readText())
            // Written whole and renamed over the last: nothing half-written is left beside it.
            assertEquals(
                listOf("clearlist_prices.csv"),
                File(context.cacheDir, "exports").list()!!.filter { it.startsWith("clearlist_prices") },
            )
        }

    @Test
    fun `one export at a time`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val written = mutableListOf<String>()
            val sheet =
                sheet { name, _, mime ->
                    written += name
                    gate.await()
                    ExportedFile(Uri.parse("content://test/$name"), mime, name)
                }
            sheet.vm.export(SpendingExport.ALL_RECEIPTS)
            runCurrent()
            sheet.vm.export(SpendingExport.MONTHLY_SUMMARY)
            runCurrent()
            assertTrue(sheet.state.isExporting)
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("clearlist_receipts.csv"), written)
            assertFalse(sheet.state.isExporting)
            sheet.vm.export(SpendingExport.MONTHLY_SUMMARY)
            runCurrent()
            assertEquals(listOf("clearlist_receipts.csv", "clearlist_summary.csv"), written)
        }

    @Test
    fun `a file that can't be written says so in plain words, until OK`() =
        runTest {
            val sheet = sheet { _, _, _ -> throw IOException("write failed: ENOSPC (No space left on device)") }
            sheet.vm.export(SpendingExport.ALL_RECEIPTS)
            runCurrent()
            assertFalse(sheet.state.isExporting)
            // The system's "write failed: ENOSPC …" stays out of the alert (audit M10).
            assertEquals("Try again.", sheet.state.failure)
            assertNull(sheet.state.exported)
            sheet.vm.dismissFailure()
            assertNull(sheet.state.failure)
        }

    @Test
    fun `the share sheet sends the file as its type, with read access for the app picked`() {
        val uri = Uri.parse("content://${context.packageName}.exports/exports/clearlist_receipts.csv")
        val chooser = shareIntent(ExportedFile(uri, "text/csv", "clearlist_receipts.csv"))
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/csv", send.type)
        assertEquals(uri, IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(uri, send.clipData?.getItemAt(0)?.uri ?: chooser.clipData?.getItemAt(0)?.uri)
        assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }
}
