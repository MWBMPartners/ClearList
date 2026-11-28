package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.LinkPreviewOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A link typed or pasted into the add bar (holiday plan M1; iOS `addLinkItem`, ViewsListDetailView.swift:1509-1539, and
 * `AddItemPanel.addLink`), on the view model over Room and the real engine: named after the page's title when it comes
 * within 3 s, else after the host and renamed by a late title only while the name is untouched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailLinkViewModelTest : ViewModelTestBase() {
    private val kettle = "https://www.example.com/kettle"
    private val title = "Le Creuset Kettle"

    private suspend fun Screen.stored(): List<ListItem> = store.items(content.list.key).sortedBy { it.sortOrder }

    @Test
    fun `a pasted link adds an item named after the page`() =
        runTest {
            linkFetch = { LinkPreviewOutcome.Preview(LinkPreview(title = "  Le Creuset\n Kettle ")) }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            // A paste into the empty bar is one link item, never a bulk paste.
            assertNull(screen.vm.typed("", kettle))
            runCurrent()
            val added = screen.stored().last()
            assertEquals(title, added.name)
            assertEquals(kettle, added.link)
            assertFalse(screen.vm.addPanel.value.addingLink)
            assertEquals(listOf(kettle), linkAsked)
            // Not learnt for "Your Items".
            assertEquals(emptyList<Any>(), screen.db.userCustomItemDao().all())
        }

    @Test
    fun `a link with no preview in 3 s is named after its host`() =
        runTest {
            linkFetch = {
                delay(10_000)
                LinkPreviewOutcome.Unavailable
            }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            assertFalse(screen.vm.addItem(kettle))
            runCurrent()
            advanceTimeBy(2_999)
            assertTrue(screen.vm.addPanel.value.addingLink)
            assertEquals(listOf("Milk"), screen.stored().map { it.name })
            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf("Milk", "example.com"), screen.stored().map { it.name })
            assertFalse(screen.vm.addPanel.value.addingLink)
            advanceUntilIdle()
            assertEquals("example.com", screen.stored().last().name)
        }

    @Test
    fun `a late title renames an untouched host name`() =
        runTest {
            linkFetch = {
                delay(5_000)
                LinkPreviewOutcome.Preview(LinkPreview(title = title))
            }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink("https://example.com/kettle")
            advanceTimeBy(3_001)
            runCurrent()
            assertEquals("example.com", screen.stored().last().name)
            // The load runs in the background scope, which advanceUntilIdle doesn't wait for.
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(title, screen.stored().last().name)
        }

    @Test
    fun `a late answer with no title writes nothing to the item`() =
        runTest {
            linkFetch = {
                delay(5_000)
                LinkPreviewOutcome.Unavailable
            }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink("https://example.com/kettle")
            advanceTimeBy(3_001)
            runCurrent()
            assertEquals("example.com", screen.stored().last().name)
            val id = screen.stored().last().id
            screen.store.observeItems(screen.content.list.key).test {
                awaitItem()
                // The control: rewriting a row, even to the same values, is seen by the observer.
                screen.repository.editItem(screen.content.list, id) { it }
                runCurrent()
                awaitItem()
                advanceTimeBy(2_000)
                runCurrent()
                // The late answer had no title: no row write.
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
            assertEquals("example.com", screen.stored().last().name)
        }

    @Test
    fun `a late title leaves a name the person changed`() =
        runTest {
            linkFetch = {
                delay(5_000)
                LinkPreviewOutcome.Preview(LinkPreview(title = title))
            }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink("https://example.com/kettle")
            advanceTimeBy(3_001)
            runCurrent()
            val id = screen.stored().last().id
            screen.repository.editItem(screen.content.list, id) { it.copy(name = "Kettle") }
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals("Kettle", screen.stored().last().name)
        }

    private fun priced(minor: Long? = 23_900) =
        LinkPreviewOutcome.Preview(
            LinkPreview(
                title = title,
                price =
                    minor?.let {
                        LinkPreview.Price(it, "GBP")
                    },
            ),
        )

    /** iOS `addingALinkSavesItsFirstPrice`: a price within the 3 s is the price "when added", saved with the item. */
    @Test
    fun `adding a link saves its first price`() =
        runTest {
            linkFetch = { priced() }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink(kettle)
            runCurrent()
            val added = screen.stored().last()
            assertEquals(LinkPriceBaseline(23_900, "GBP", now, LinkPriceBaseline.key(kettle)), added.linkPrice)
            assertEquals(title, added.name)
            // A page with no price saves none.
            linkFetch = { priced(minor = null) }
            screen.vm.addLink("https://example.com/mug")
            runCurrent()
            assertNull(screen.stored().last().linkPrice)
        }

    /** iOS `aLatePriceIsSavedEvenAfterARename`: the person renamed the item inside the 3 s window; the price is still saved. */
    @Test
    fun `a late price is saved even after a rename`() =
        runTest {
            linkFetch = {
                delay(5_000)
                priced()
            }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink(kettle)
            advanceTimeBy(3_001)
            runCurrent()
            val id = screen.stored().last().id
            assertNull(screen.stored().last().linkPrice)
            screen.repository.editItem(screen.content.list, id) { it.copy(name = "Kettle") }
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals("Kettle", screen.stored().last().name)
            assertEquals(LinkPriceBaseline(23_900, "GBP", now, LinkPriceBaseline.key(kettle)), screen.stored().last().linkPrice)
        }

    /** iOS `aLatePreviewSavesThePriceForTheSameLinkOnly`: a link changed meanwhile gets neither the late name nor the price. */
    @Test
    fun `a late preview saves the price for the same link only`() =
        runTest {
            linkFetch = {
                delay(5_000)
                priced()
            }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink(kettle)
            advanceTimeBy(3_001)
            runCurrent()
            val id = screen.stored().last().id
            screen.repository.editItem(screen.content.list, id) { it.copy(link = "https://example.com/mug") }
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals("example.com", screen.stored().last().name)
            assertNull(screen.stored().last().linkPrice)
        }

    @Test
    fun `the add bar is busy while a link is added`() =
        runTest {
            linkFetch = {
                delay(1_000)
                LinkPreviewOutcome.Preview(LinkPreview(title = title))
            }
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            var added = 0
            val job = backgroundScope.launch { screen.vm.linkAdded.collect { added++ } }
            screen.vm.addLink("https://example.com/kettle")
            runCurrent()
            assertTrue(screen.vm.addPanel.value.addingLink)
            // A second link waits its turn: ignored while one is busy.
            screen.vm.addLink("https://example.com/other")
            advanceTimeBy(1_001)
            runCurrent()
            assertFalse(screen.vm.addPanel.value.addingLink)
            assertEquals(1, added)
            assertEquals(listOf("Milk", title), screen.stored().map { it.name })
            job.cancel()
        }

    @Test
    fun `a view-only copy adds no link`() =
        runTest {
            val viewing = groceries.copy(isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.VIEWER)
            val screen = screen(viewing) { it.insertList(viewing, listOf(milk)) }
            screen.vm.addLink(kettle)
            assertFalse(screen.vm.addItem(kettle))
            runCurrent()
            advanceUntilIdle()
            assertFalse(screen.vm.addPanel.value.addingLink)
            assertEquals(listOf("Milk"), screen.stored().map { it.name })
        }

    @Test
    fun `a link with an aisle chosen is typed text, not a link item`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            assertTrue(screen.vm.addItem("https://example.com/x", com.mwbm.clearlist.core.model.AisleCategory.OTHER))
            runCurrent()
            assertEquals(null, screen.stored().last().link)
        }

    // The "Named from the link" toast (F1; iOS `showLinkToast`, `hideLinkToast` and `rename`, ViewsListDetailView.swift:1787-1814)

    private fun Screen.toasted(): String? =
        vm.state.value.linkToastItem
            ?.name

    private fun previewNow() {
        linkFetch = { LinkPreviewOutcome.Preview(LinkPreview(title = title)) }
    }

    @Test
    fun `adding a link shows the toast for six seconds, fifteen with a screen reader`() =
        runTest {
            previewNow()
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink(kettle)
            runCurrent()
            assertEquals(title, screen.toasted())
            advanceTimeBy(5_999)
            assertEquals(title, screen.toasted())
            advanceTimeBy(2)
            assertNull(screen.toasted())

            screen.vm.setScreenReaderOn(true)
            screen.vm.addLink("https://example.com/other")
            runCurrent()
            advanceTimeBy(14_999)
            assertEquals(title, screen.toasted())
            advanceTimeBy(2)
            assertNull(screen.toasted())
        }

    @Test
    fun `with several links the toast names the last one`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            linkFetch = { LinkPreviewOutcome.Preview(LinkPreview(title = "First")) }
            screen.vm.addLink(kettle)
            runCurrent()
            linkFetch = { LinkPreviewOutcome.Preview(LinkPreview(title = "Second")) }
            screen.vm.addLink("https://example.com/other")
            runCurrent()
            assertEquals("Second", screen.toasted())
            // The first one's timer doesn't cut the second's short.
            advanceTimeBy(5_000)
            assertEquals("Second", screen.toasted())
        }

    @Test
    fun `a delete hides the toast, and a link commits a waiting delete first`() =
        runTest {
            previewNow()
            val screen = screen { it.insertList(groceries, listOf(milk, bread)) }
            screen.vm.addLink(kettle)
            runCurrent()
            assertEquals(title, screen.toasted())
            assertTrue(screen.vm.deleteItem(milk))
            runCurrent()
            assertNull(screen.toasted())
            assertEquals(
                milk.id,
                screen.vm.state.value.pendingDelete
                    ?.id,
            )

            // The newest toast wins: the delete goes ahead (no Undo toast) and the link's shows.
            screen.vm.addLink("https://example.com/other")
            runCurrent()
            assertNull(screen.vm.state.value.pendingDelete)
            assertEquals(title, screen.toasted())
            assertEquals(false, screen.stored().any { it.name == "Milk" })
        }

    @Test
    fun `the template toast and leaving the list hide the link toast`() =
        runTest {
            previewNow()
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink(kettle)
            runCurrent()
            screen.vm.saveCopyAsTemplate()
            runCurrent()
            assertNull(screen.toasted())
            assertTrue(screen.vm.state.value.toast != null)

            screen.vm.addLink("https://example.com/other")
            runCurrent()
            assertNull(screen.vm.state.value.toast)
            assertEquals(title, screen.toasted())
            screen.vm.hidden()
            runCurrent()
            assertNull(screen.toasted())
        }

    @Test
    fun `Rename hides the toast and is refused on a view-only copy or a gone item`() =
        runTest {
            previewNow()
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink(kettle)
            runCurrent()
            val named = checkNotNull(screen.vm.state.value.linkToastItem)
            assertTrue(screen.vm.rename(named))
            runCurrent()
            assertNull(screen.toasted())
            assertEquals(false, screen.vm.rename(named.copy(id = java.util.UUID.randomUUID())))

            val viewing =
                groceries.copy(
                    id = shared.id,
                    isSharedRemotely = true,
                    sharedAccountScope = account,
                    shareRole = ShareRole.VIEWER,
                )
            val viewer = screen(viewing) { it.insertList(viewing, listOf(milk)) }
            assertEquals(false, viewer.vm.rename(milk))
        }
}
