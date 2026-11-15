package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.LinkPreviewOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** iOS `LinkPriceTests.theAddBarsLatePreviewSavesThePriceWithOrWithoutTheName` (`ListDetailView.applyLatePreview`), over a real list. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailLatePreviewPortTest : ViewModelTestBase() {
    private val link = "https://www.johnlewis.com/le-creuset-casserole"
    private val host = "johnlewis.com"
    private val title = "Le Creuset Casserole"

    private suspend fun Screen.stored(): List<ListItem> = store.items(content.list.key).sortedBy { it.sortOrder }

    private fun slow(minor: Long? = 23_900) {
        linkFetch = {
            delay(5_000)
            LinkPreviewOutcome.Preview(LinkPreview(title = title, price = minor?.let { LinkPreview.Price(it, "GBP") }))
        }
    }

    private fun baselineFor(link: String) = LinkPriceBaseline(23_900, "GBP", now, LinkPriceBaseline.key(link))

    @Test
    fun `the add bar's late preview saves the price with or without the name`() =
        runTest {
            // Still named after the host: renamed from the title, and the price saved, in the one write.
            slow()
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.addLink(link)
            advanceTimeBy(3_001)
            runCurrent()
            val named = screen.stored().last()
            assertEquals(host, named.name)
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(title, screen.stored().last().name)
            assertEquals(baselineFor(link), screen.stored().last().linkPrice)

            // Renamed by the person inside the 3 s: the name they chose stays, and the price is still saved.
            val link2 = "$link-2"
            screen.vm.addLink(link2)
            advanceTimeBy(3_001)
            runCurrent()
            val second = screen.stored().last()
            screen.repository.editItem(screen.content.list, second.id) { it.copy(name = "Mum's casserole") }
            advanceTimeBy(2_000)
            runCurrent()
            val renamed = screen.stored().last { it.id == second.id }
            assertEquals("Mum's casserole", renamed.name)
            assertEquals(baselineFor(link2), renamed.linkPrice)

            // Nothing left to write: no preview at all.
            linkFetch = {
                delay(5_000)
                LinkPreviewOutcome.Unavailable
            }
            screen.vm.addLink("$link-3")
            advanceTimeBy(3_001)
            runCurrent()
            val third = screen.stored().last()
            screen.repository.editItem(screen.content.list, third.id) { it.copy(name = "Chosen") }
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals("Chosen", screen.stored().last { it.id == third.id }.name)
            assertNull(screen.stored().last { it.id == third.id }.linkPrice)

            // A list that became view-only since: nothing at all.
            slow()
            val viewing = screen(shared) { it.insertList(shared, listOf(milk)) }
            viewing.vm.addLink("$link-4")
            advanceTimeBy(3_001)
            runCurrent()
            val fourth = viewing.stored().last()
            viewing.store.edit(viewing.content.list.key) { list -> saveList(list.copy(shareRole = ShareRole.VIEWER)) }
            advanceTimeBy(2_000)
            runCurrent()
            val theirs = viewing.stored().last { it.id == fourth.id }
            assertEquals(host, theirs.name)
            assertNull(theirs.linkPrice)
        }
}
