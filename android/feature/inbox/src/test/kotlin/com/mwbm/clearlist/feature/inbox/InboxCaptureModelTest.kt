package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxAppCapture
import com.mwbm.clearlist.core.data.inbox.InboxAppFile
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/** The in-app capture's busy state (iOS InboxOCRTests: the refused capture, and the copies the picker is still making). */
@OptIn(ExperimentalCoroutinesApi::class)
class InboxCaptureModelTest {
    private val roots = ArrayList<File>()

    @After
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun directory(name: String) = createTempDirectory(name).toFile().also { roots.add(it) }

    @Test
    fun `a capture refused while another runs removes its copies at once`() =
        runTest {
            val scope = TestScope(StandardTestDispatcher(testScheduler))
            val box = InboxOutbox(directory("inbox-capture"))
            // Smart filing off: the capture ends at once, so the test is about the busy state alone.
            val model = InboxCaptureModel(scope, { InboxAppCapture(box, { "alice" }, { false }) })
            val picks = directory("picks")
            val first = File(picks, "a.jpg").also { it.writeBytes(byteArrayOf(1)) }
            val second = File(picks, "b.jpg").also { it.writeBytes(byteArrayOf(2)) }
            model.save(emptyList(), cleanup = listOf(first))
            assertTrue(model.isSaving)
            // Refused: busy.
            model.save(listOf(InboxAppFile(second, "b.jpg", "image/jpeg")), cleanup = listOf(second))
            assertFalse(second.exists())
            scope.advanceUntilIdle()
            assertFalse("and the running capture removes its own", first.exists())
            assertFalse(model.isSaving)
        }

    @Test
    fun `the capture stays busy while the pickers files are copied`() {
        val model = InboxCaptureModel(TestScope(), { InboxAppCapture(null, { null }, { false }) })
        assertTrue(model.beginLoading())
        assertFalse("a second Add meanwhile is refused before anything is copied", model.beginLoading())
        assertTrue(model.isSaving)
    }

    @Test
    fun `the copies a loading capture made are saved as its own and removed after`() =
        runTest {
            val scope = TestScope(StandardTestDispatcher(testScheduler))
            val box = InboxOutbox(directory("inbox-capture"))
            val model = InboxCaptureModel(scope, { InboxAppCapture(box, { "alice" }, { false }) })
            val copy = File(directory("picks"), "inbox-photo-1.jpg").also { it.writeBytes(byteArrayOf(1)) }
            model.load { InboxPickedCopy(listOf(InboxAppFile(copy, "a.jpg", "image/jpeg")), listOf(copy)) }
            assertTrue(model.isSaving)
            // A second Add while the files are being copied is refused before it copies anything.
            var copiedAgain = false
            model.load {
                copiedAgain = true
                InboxPickedCopy()
            }
            scope.advanceUntilIdle()
            assertFalse(copiedAgain)
            scope.advanceUntilIdle()
            assertFalse(copy.exists())
            assertTrue(model.state.value is InboxCaptureState.Done)
        }
}
