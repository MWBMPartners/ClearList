package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scan List's view model (iOS `OCRScanSheet`'s phases, `performOCR` and `parseItems`, ViewsOCRScanSheet.swift:27-353),
 * with a fake recogniser and photo library, on the test scheduler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class OcrScanViewModelTest {
    private val store = ViewModelStore()
    private val images = FakeImages()
    private val recognizer = FakeRecognizer()
    private var emoji = mapOf("milk" to "🥛")
    private val photo: Bitmap = createBitmap(8, 8)

    @After
    fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    private fun TestScope.scan(): OcrScanViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return ViewModelProvider.create(
            store,
            viewModelFactory { initializer { OcrScanViewModel(images, recognizer, RememberedEmoji { emoji }) } },
        )["ocr", OcrScanViewModel::class]
    }

    private val OcrScanViewModel.phase get() = state.value.phase
    private val OcrScanViewModel.names get() =
        state.value.items.lines
            .map { it.name }

    @Test
    fun `it opens on the sources with nothing read`() =
        runTest {
            val vm = scan()
            assertEquals(OcrScanPhase.PICK_SOURCE, vm.phase)
            assertEquals(0, vm.state.value.items.count)
        }

    @Test
    fun `a photo from the camera is read, its lines become items, each chosen, with the person's own emoji`() =
        runTest {
            val vm = scan()
            val hold = CompletableDeferred<Unit>().also { recognizer.hold = it }
            recognizer.lines = ReceiptSamples.listLines
            vm.process(photo)
            runCurrent()
            assertEquals(OcrScanPhase.PROCESSING, vm.phase)
            hold.complete(Unit)
            runCurrent()
            assertEquals(OcrScanPhase.PREVIEW, vm.phase)
            assertEquals(listOf("Milk", "Bread", "Free range eggs", "Bananas", "Greek yoghurt", "Olive oil"), vm.names)
            assertEquals(
                listOf("🥛", "", "", "", "", ""),
                vm.state.value.items.lines
                    .map { it.emoji },
            )
            assertTrue(vm.state.value.items.allSelected)
            assertEquals(listOf(photo), recognizer.read)
        }

    @Test
    fun `the lines keep the recogniser's order, each one its own line`() =
        runTest {
            val vm = scan()
            // Two columns read as two runs on one line: Scan List keeps them apart, as iOS keeps Vision's lines.
            recognizer.lines = listOf("Milk", "Eggs", "Bread", "Jam")
            vm.process(photo)
            runCurrent()
            assertEquals(listOf("Milk", "Eggs", "Bread", "Jam"), vm.names)
        }

    @Test
    fun `a photo from the library is read once it opens`() =
        runTest {
            val vm = scan()
            val picked = Uri.parse("content://media/picker/0/list.jpg")
            images.picked[picked] = photo
            recognizer.lines = listOf("- milk", "Eggs")
            vm.process(picked)
            assertEquals(OcrScanPhase.PROCESSING, vm.phase)
            runCurrent()
            assertEquals(OcrScanPhase.PREVIEW, vm.phase)
            assertEquals(listOf("Milk", "Eggs"), vm.names)
        }

    @Test
    fun `a photo with no lines worth adding, or none that opens, has no text`() =
        runTest {
            val vm = scan()
            recognizer.lines = listOf("PRODUCE", "x", "  ")
            vm.process(photo)
            runCurrent()
            assertEquals(OcrScanPhase.NO_TEXT, vm.phase)
            assertEquals(0, vm.state.value.items.count)

            vm.pickAgain()
            assertEquals(OcrScanPhase.PICK_SOURCE, vm.phase)
            vm.process(Uri.parse("content://media/picker/0/gone.jpg"))
            runCurrent()
            assertEquals(OcrScanPhase.NO_TEXT, vm.phase)
            assertEquals(listOf(photo), recognizer.read)
        }

    @Test
    fun `the emoji are read when the photo is, so one chosen meanwhile shows`() =
        runTest {
            val vm = scan()
            emoji = mapOf("eggs" to "🥚")
            recognizer.lines = listOf("Milk", "Eggs")
            vm.process(photo)
            runCurrent()
            assertEquals(
                listOf("", "🥚"),
                vm.state.value.items.lines
                    .map { it.emoji },
            )
        }

    @Test
    fun `a tap leaves a line out, Select All and Deselect All choose them all or none`() =
        runTest {
            val vm = scan()
            recognizer.lines = listOf("Milk", "Eggs", "Bread")
            vm.process(photo)
            runCurrent()
            vm.toggle(1)
            assertEquals(listOf("Milk", "Bread"), vm.state.value.items.selectedNames)
            vm.toggleAll()
            assertEquals(listOf("Milk", "Eggs", "Bread"), vm.state.value.items.selectedNames)
            vm.toggleAll()
            assertEquals(emptyList<String>(), vm.state.value.items.selectedNames)
            assertEquals(OcrScanPhase.PREVIEW, vm.phase)
        }

    @Test
    fun `Rescan goes back to the sources with the lines dropped`() =
        runTest {
            val vm = scan()
            recognizer.lines = listOf("Milk", "Eggs")
            vm.process(photo)
            runCurrent()
            vm.pickAgain()
            assertEquals(OcrScanState(), vm.state.value)
        }

    @Test
    fun `a newer photo replaces the read under way`() =
        runTest {
            val vm = scan()
            val first = CompletableDeferred<Unit>().also { recognizer.hold = it }
            recognizer.lines = listOf("Old")
            vm.process(photo)
            runCurrent()
            recognizer.hold = null
            recognizer.lines = listOf("New")
            val second = createBitmap(4, 4)
            vm.process(second)
            runCurrent()
            assertEquals(listOf("New"), vm.names)
            first.complete(Unit)
            runCurrent()
            assertEquals(listOf("New"), vm.names)
            assertEquals(OcrScanPhase.PREVIEW, vm.phase)
        }

    @Test
    fun `closing mid-read stops it, and nothing changes after`() =
        runTest {
            val vm = scan()
            val hold = CompletableDeferred<Unit>().also { recognizer.hold = it }
            recognizer.lines = listOf("Milk")
            vm.process(photo)
            runCurrent()
            vm.close()
            hold.complete(Unit)
            runCurrent()
            assertEquals(OcrScanPhase.PROCESSING, vm.phase)
            assertEquals(0, vm.state.value.items.count)
        }
}

/** A recogniser that reads [lines] from any photo, held until [hold] completes. */
internal class FakeRecognizer(
    var lines: List<String> = emptyList(),
) : ReceiptTextRecognizer {
    var hold: CompletableDeferred<Unit>? = null
    val read: MutableList<Bitmap> = mutableListOf()

    override suspend fun recognise(bitmap: Bitmap): List<OcrFragment> {
        read += bitmap
        hold?.await()
        return lines.map { OcrFragment(it, 1f, null) }
    }
}
