package com.mwbm.clearlist.feature.receipts

import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeShoppingNotices
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.ShoppingNotices
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The receipt scanner's view model (iOS `ReceiptScannerView`'s phases and `process(_:)`) over the real AI read and
 * allowance against a scripted server, with the photos and their on-device text faked; on the test scheduler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ReceiptScannerViewModelTest {
    private val authScope = CoroutineScope(Job())
    private val store = ViewModelStore()
    private val images = FakeImages()
    private val notices = FakeShoppingNotices()
    private val activities = ShoppingActivityService(notices) { "user" }
    private val photo = ReceiptSamples.receiptPhoto()

    /** The accounts that have continued past the AI notice; these tests start with "user-sam" past it. */
    private val accepted = MemoryAiScanNoticeStore().apply { accept("user-sam") }

    @After
    fun tearDown() {
        store.clear()
        authScope.cancel()
        Dispatchers.resetMain()
    }

    private fun TestScope.scanner(
        signedIn: Boolean = true,
        personalKey: String? = null,
    ): Pair<ScannerGraph, ReceiptScannerViewModel> {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val graph = ScannerGraph(signedIn, personalKey, backgroundScope, authScope)
        val viewModel =
            ViewModelProvider.create(
                store,
                viewModelFactory {
                    initializer {
                        ReceiptScannerViewModel(
                            graph.scanner,
                            graph.allowance,
                            images,
                            activities,
                            graph.bills,
                            graph.auth,
                            accepted,
                        )
                    }
                },
            )[
                "scanner",
                ReceiptScannerViewModel::class,
            ]
        runCurrent()
        return graph to viewModel
    }

    private fun ScannerGraph.paths() = server.requests.map { it.first }

    @Test
    fun `it opens on the sources and asks for this month's allowance`() =
        runTest {
            val (graph, vm) = scanner()
            graph.server.reply(
                "/rest/v1/rpc/clearlist_scan_balance",
                200,
                """{"freeScansRemaining":3,"freeScansPerMonth":4,"resetsAt":"2026-11-01T00:00:00Z"}""",
            )
            assertEquals(ScanPhase.PICK_SOURCE, vm.state.value.phase)
            assertNull(vm.state.value.allowance)
            vm.shown()
            runCurrent()
            assertEquals(ReceiptSamples.threeLeft, vm.state.value.allowance)
            assertEquals(listOf("/rest/v1/rpc/clearlist_scan_balance"), graph.paths())
        }

    @Test
    fun `signed out there's no allowance to ask for`() =
        runTest {
            val (graph, vm) = scanner(signedIn = false)
            vm.shown()
            runCurrent()
            assertNull(vm.state.value.allowance)
            assertTrue(graph.server.requests.isEmpty())
        }

    @Test
    fun `signed in, a photo is read with AI and goes to review, the allowance updated`() =
        runTest {
            val (graph, vm) = scanner()
            val hold = CompletableDeferred<Unit>()
            graph.server.reply("/functions/v1/parse-receipt", 200, ReceiptSamples.edgeReceipt, hold)
            vm.process(photo)
            runCurrent()
            vm.state.value.let {
                assertEquals(ScanPhase.PROCESSING, it.phase)
                assertTrue("Analysing with AI…", it.usingAi)
                assertEquals(photo, it.photo)
                assertNull(it.aiFallbackMessage)
            }
            hold.complete(Unit)
            runCurrent()
            vm.state.value.let {
                assertEquals(ScanPhase.REVIEW, it.phase)
                assertNull("the photo is released once read", it.photo)
                assertEquals("Tesco", it.parsed?.storeName)
                assertEquals(listOf("semi skimmed milk", "white bread"), it.parsed?.items?.map { item -> item.normalizedName })
                assertEquals(2, it.allowance?.remaining)
            }
            // The device's text was never needed.
            assertEquals(0, images.recognised)
        }

    @Test
    fun `scans used up, the reason shows while the receipt is read on the device`() =
        runTest {
            val (graph, vm) = scanner()
            graph.server.reply("/functions/v1/parse-receipt", 402, ReceiptSamples.limitReply)
            val ocr = CompletableDeferred<Unit>()
            images.hold = ocr
            vm.process(photo)
            runCurrent()
            vm.state.value.let {
                assertEquals(ScanPhase.PROCESSING, it.phase)
                assertFalse("the spinner and Reading receipt…", it.usingAi)
                assertTrue(it.aiFallbackMessage!!.startsWith("You've used your 4 free AI scans this month. Resets "))
                assertEquals(0, it.allowance?.remaining)
            }
            ocr.complete(Unit)
            runCurrent()
            vm.state.value.let {
                assertEquals(ScanPhase.REVIEW, it.phase)
                assertEquals(listOf("MILK", "BREAD"), it.parsed?.items?.map { item -> item.name })
                // The reason goes on to review, as iOS hands `aiFallbackMessage` over.
                assertNotNull(it.aiFallbackMessage)
            }
        }

    @Test
    fun `scans used up with a personal key, the key reads the same photo`() =
        runTest {
            val (graph, vm) = scanner(personalKey = "sk-ant-personal")
            graph.server.reply("/functions/v1/parse-receipt", 402, ReceiptSamples.limitReply)
            val text =
                """{"storeName":"Sainsbury's","date":"2026-10-21","total":4.5,"items":[{"name":"Chicken Breast","totalPrice":4.5,"confidence":0.95}]}"""
            graph.server.reply(
                "/v1/messages",
                200,
                """{"stop_reason":"end_turn","content":[{"type":"text","text":${kotlinx.serialization.json.Json.encodeToString(text)}}]}""",
            )
            vm.process(photo)
            runCurrent()
            assertEquals(listOf("/functions/v1/parse-receipt", "/v1/messages"), graph.paths())
            assertEquals(ScanPhase.REVIEW, vm.state.value.phase)
            assertEquals(
                "Sainsbury's",
                vm.state.value.parsed
                    ?.storeName,
            )
            assertNull(vm.state.value.aiFallbackMessage)
            assertTrue("The review says the personal key read it", vm.state.value.usedPersonalKey)
        }

    @Test
    fun `a receipt read through the server doesn't say the personal key read it`() =
        runTest {
            val (graph, vm) = scanner(personalKey = "sk-ant-personal")
            graph.server.reply("/functions/v1/parse-receipt", 200, ReceiptSamples.edgeReceipt)
            vm.process(photo)
            runCurrent()
            assertEquals(ScanPhase.REVIEW, vm.state.value.phase)
            assertFalse(vm.state.value.usedPersonalKey)
        }

    @Test
    fun `the first AI scan waits for the notice, and Continue reads it with AI and remembers the account`() =
        runTest {
            accepted.clear()
            val (graph, vm) = scanner()
            graph.server.reply("/functions/v1/parse-receipt", 200, ReceiptSamples.edgeReceipt)
            vm.process(photo)
            runCurrent()
            assertTrue(vm.state.value.noticePending)
            assertEquals(ScanPhase.PICK_SOURCE, vm.state.value.phase)
            assertTrue("Nothing is sent before the answer", graph.paths().isEmpty())
            vm.continueNotice()
            runCurrent()
            assertFalse(vm.state.value.noticePending)
            assertEquals(ScanPhase.REVIEW, vm.state.value.phase)
            assertEquals(listOf("/functions/v1/parse-receipt"), graph.paths())
            assertTrue(accepted.isAccepted("user-sam"))
            val record = accepted.record("user-sam")
            assertNotNull(record)
            assertTrue(record!!.accepted)
            assertEquals(com.mwbm.clearlist.core.data.AiScanNotice.NOTICE_VERSION, record.noticeVersion)
            assertTrue(record.timestampMillis > 0L)
            // The account has seen it: the next photo goes straight to the AI.
            vm.process(photo)
            runCurrent()
            assertFalse(vm.state.value.noticePending)
        }

    @Test
    fun `Use On-Device reads the photo on the device, sends nothing and asks again next time`() =
        runTest {
            accepted.clear()
            val (graph, vm) = scanner()
            images.lines =
                listOf(
                    com.mwbm.clearlist.core.featureslogic
                        .OcrLine("THANK YOU", 1f),
                )
            vm.process(photo)
            runCurrent()
            assertTrue(vm.state.value.noticePending)
            vm.useOnDevice()
            runCurrent()
            assertFalse(vm.state.value.noticePending)
            assertTrue("The paths are only the allowance check", graph.paths().none { it.contains("parse-receipt") })
            assertNull(vm.state.value.aiFallbackMessage)
            assertFalse(accepted.isAccepted("user-sam"))
            vm.tryAnotherPhoto()
            vm.process(photo)
            runCurrent()
            assertTrue(vm.state.value.noticePending)
        }

    @Test
    fun `dismissing the notice drops the photo`() =
        runTest {
            accepted.clear()
            val (graph, vm) = scanner()
            vm.process(photo)
            runCurrent()
            vm.dismissNotice()
            runCurrent()
            assertFalse(vm.state.value.noticePending)
            assertEquals(ScanPhase.PICK_SOURCE, vm.state.value.phase)
            assertTrue(graph.paths().isEmpty())
        }

    @Test
    fun `a bill photo waits for the notice too, and Use On-Device reads it on the device`() =
        runTest {
            accepted.clear()
            val (graph, vm) = scanner()
            vm.purpose = ScanPurpose.BILL
            vm.process(photo)
            runCurrent()
            assertTrue(vm.state.value.noticePending)
            vm.useOnDevice()
            runCurrent()
            assertTrue(graph.paths().none { it.contains("parse-receipt") })
            assertNull(vm.state.value.aiFallbackMessage)
        }

    @Test
    fun `withdrawing Continue re-gates the next receipt and bill scan`() =
        runTest {
            val (graph, vm) = scanner()
            accepted.forget("user-sam")
            vm.process(photo)
            runCurrent()
            assertTrue(vm.state.value.noticePending)
            assertTrue(graph.paths().none { it.contains("parse-receipt") })
            vm.dismissNotice()
            vm.purpose = ScanPurpose.BILL
            vm.process(photo)
            runCurrent()
            assertTrue(vm.state.value.noticePending)
            assertTrue(graph.paths().none { it.contains("parse-receipt") })
        }

    @Test
    fun `an older notice version asks again before a receipt is sent`() =
        runTest {
            accepted.clear()
            accepted.put(
                "user-sam",
                com.mwbm.clearlist.core.data.AiScanConsent(
                    accepted = true,
                    timestampMillis = 1L,
                    noticeVersion = 1,
                ),
            )
            val (graph, vm) = scanner()
            vm.process(photo)
            runCurrent()
            assertTrue(vm.state.value.noticePending)
            assertTrue(graph.paths().isEmpty())
        }

    @Test
    fun `signed out with no key, the device reads it, and nothing read is No Items Found`() =
        runTest {
            val (graph, vm) = scanner(signedIn = false)
            images.lines =
                listOf(
                    com.mwbm.clearlist.core.featureslogic
                        .OcrLine("THANK YOU", 1f),
                )
            vm.process(photo)
            runCurrent()
            assertFalse(vm.state.value.usingAi)
            assertEquals(ScanPhase.NO_ITEMS, vm.state.value.phase)
            assertNull(vm.state.value.aiFallbackMessage)
            assertTrue(graph.server.requests.isEmpty())

            vm.enterManually()
            runCurrent()
            assertEquals(ScanPhase.REVIEW, vm.state.value.phase)
            assertEquals(
                emptyList<Any>(),
                vm.state.value.parsed
                    ?.items,
            )

            vm.tryAnotherPhoto()
            runCurrent()
            assertEquals(ScanPhase.PICK_SOURCE, vm.state.value.phase)
            assertNull(vm.state.value.parsed)
        }

    @Test
    fun `a photo picked from the library or Files is read once it's open, and one that won't open goes back`() =
        runTest {
            val (_, vm) = scanner(signedIn = false)
            val good = Uri.parse("content://media/picker/1")
            images.picked[good] = photo
            val ocr = CompletableDeferred<Unit>()
            images.hold = ocr
            vm.process(good)
            runCurrent()
            assertEquals(ScanPhase.PROCESSING, vm.state.value.phase)
            assertEquals(photo, vm.state.value.photo)
            ocr.complete(Unit)
            runCurrent()
            assertEquals(ScanPhase.REVIEW, vm.state.value.phase)

            vm.tryAnotherPhoto()
            runCurrent()
            vm.process(Uri.parse("content://media/picker/broken"))
            runCurrent()
            assertEquals(ScanPhase.PICK_SOURCE, vm.state.value.phase)
            assertNull(vm.state.value.photo)
        }

    @Test
    fun `a new photo replaces the read under way`() =
        runTest {
            val (graph, vm) = scanner()
            val first = CompletableDeferred<Unit>()
            graph.server.reply("/functions/v1/parse-receipt", 200, ReceiptSamples.edgeReceipt, first)
            graph.server.reply("/functions/v1/parse-receipt", 402, ReceiptSamples.limitReply)
            vm.process(photo)
            runCurrent()
            val second = ReceiptSamples.receiptPhoto()
            vm.process(second)
            runCurrent()
            first.complete(Unit)
            runCurrent()
            // The second read's answer stands: scans used up, read on the device.
            assertEquals(ScanPhase.REVIEW, vm.state.value.phase)
            assertEquals(
                listOf("MILK", "BREAD"),
                vm.state.value.parsed
                    ?.items
                    ?.map { it.name },
            )
            assertNotNull(vm.state.value.aiFallbackMessage)
        }

    @Test
    fun `closing mid-read stops it and touches nothing`() =
        runTest {
            val (graph, vm) = scanner()
            val hold = CompletableDeferred<Unit>()
            graph.server.reply("/functions/v1/parse-receipt", 200, ReceiptSamples.edgeReceipt, hold)
            vm.process(photo)
            runCurrent()
            vm.close()
            hold.complete(Unit)
            runCurrent()
            assertEquals(ScanPhase.PROCESSING, vm.state.value.phase)
            assertNull(vm.state.value.parsed)
            assertEquals(0, images.recognised)
        }

    // The receipt-scan notification (iOS's receipt-scan Live Activity, ViewsReceiptScannerView.swift)

    @Test
    fun `reading a photo shows Scanning Receipt as a notification, gone once it's read`() =
        runTest {
            val (graph, vm) = scanner()
            val hold = CompletableDeferred<Unit>()
            graph.server.reply("/functions/v1/parse-receipt", 200, ReceiptSamples.edgeReceipt, hold)
            vm.process(photo)
            runCurrent()
            val scanning = checkNotNull(notices.receiptScan)
            assertEquals("Scanning Receipt", scanning.start.listName)
            assertEquals(0, scanning.state.scanItemsFound)
            hold.complete(Unit)
            runCurrent()
            assertNull(notices.receiptScan)
            // What it read reached it just before it went (iOS updates, then ends at once).
            val read = notices.history.last { it.kind == ShoppingNotices.Kind.RECEIPT_SCAN }.state
            assertEquals(2 to "Tesco", read.scanItemsFound to read.scanStoreName)
        }

    @Test
    fun `a new photo starts a notification of its own, and closing takes it away`() =
        runTest {
            val (graph, vm) = scanner()
            val first = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            graph.server.reply("/functions/v1/parse-receipt", 200, ReceiptSamples.edgeReceipt, first)
            graph.server.reply("/functions/v1/parse-receipt", 200, ReceiptSamples.edgeReceipt, second)
            vm.process(photo)
            runCurrent()
            val firstScan = checkNotNull(notices.receiptScan).start.listId
            vm.process(ReceiptSamples.receiptPhoto())
            runCurrent()
            val secondScan = checkNotNull(notices.receiptScan).start.listId
            assertTrue(firstScan != secondScan)
            // The first read finishing late touches nothing of the second's.
            first.complete(Unit)
            runCurrent()
            assertEquals(secondScan, notices.receiptScan?.start?.listId)
            vm.close()
            assertNull(notices.receiptScan)
            second.complete(Unit)
            runCurrent()
            assertNull(notices.receiptScan)
        }

    @Test
    fun `a scan never touches a shopping trip's notification`() =
        runTest {
            val (_, vm) = scanner()
            val trip = ShoppingLiveStart("LIST", "Groceries", "🛒", 2, "#34C759", ShoppingMode.SOLO)
            activities.start(trip, ShoppingLiveState(checkedCount = 1, totalItems = 2))
            vm.process(photo)
            runCurrent()
            vm.close()
            assertEquals(trip, notices.shopping?.start)
        }

    // Scan Bill (holiday plan M7, iOS ReceiptScannerView(purpose: .bill))

    @Test
    fun `enter bill manually opens an empty bill in the device currency`() =
        runTest {
            val (_, vm) = scanner(signedIn = false)
            vm.purpose = ScanPurpose.BILL
            vm.enterBillManually()
            runCurrent()
            vm.state.value.let {
                assertEquals(ScanPhase.REVIEW, it.phase)
                assertEquals("GBP", it.billDraft?.currency)
                assertTrue(
                    it.billDraft
                        ?.lines
                        .orEmpty()
                        .isEmpty(),
                )
                assertNull(it.aiFallbackMessage)
            }
        }

    @Test
    fun `signed out, a bill photo is read on the device and goes to the editor`() =
        runTest {
            val (graph, vm) = scanner(signedIn = false)
            vm.purpose = ScanPurpose.BILL
            vm.process(photo)
            runCurrent()
            vm.state.value.let {
                assertEquals(ScanPhase.REVIEW, it.phase)
                assertNull("signed out there's no AI to explain", it.aiFallbackMessage)
                assertTrue(
                    "the till's lines are the bill's",
                    it.billDraft
                        ?.lines
                        .orEmpty()
                        .isNotEmpty(),
                )
                assertNull("the photo is released once read", it.photo)
            }
            assertTrue("no server was asked", graph.server.requests.isEmpty())
        }

    @Test
    fun `a bill with no lines says so and try another photo drops it`() =
        runTest {
            images.lines = emptyList()
            val (_, vm) = scanner(signedIn = false)
            vm.purpose = ScanPurpose.BILL
            vm.process(photo)
            runCurrent()
            assertEquals(ScanPhase.NO_ITEMS, vm.state.value.phase)
            vm.tryAnotherPhoto()
            runCurrent()
            assertEquals(ScanPhase.PICK_SOURCE, vm.state.value.phase)
            assertNull(vm.state.value.billDraft)
        }

    @Test
    fun `a bill read uses the AI path only when signed in`() =
        runTest {
            val (_, signedIn) = scanner()
            signedIn.purpose = ScanPurpose.BILL
            signedIn.process(photo)
            runCurrent()
            // The scripted server has no bill reply: the AI read failed, so the device read it and says why.
            assertTrue(signedIn.state.value.aiFallbackMessage != null)
            assertEquals(ScanPhase.REVIEW, signedIn.state.value.phase)
        }
}
