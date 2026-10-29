package com.mwbm.clearlist.feature.receipts

import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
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
    private val photo = ReceiptSamples.receiptPhoto()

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
                viewModelFactory { initializer { ReceiptScannerViewModel(graph.scanner, graph.allowance, images) } },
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
}
