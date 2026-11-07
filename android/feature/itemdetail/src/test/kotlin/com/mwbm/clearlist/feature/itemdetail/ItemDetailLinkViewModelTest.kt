package com.mwbm.clearlist.feature.itemdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.LinkPreviewOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Item Details' link on its view model (holiday plan M1; ViewsItemLinkSection.swift): stored, previewed, removed. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ItemDetailLinkViewModelTest : ItemDetailTestBase() {
    private suspend fun Sheet.stored(id: UUID = milk.id): ListItem? = store.items(checkNotNull(state.list).key).firstOrNull { it.id == id }

    @Test
    fun `a link is set, normalised and removed`() =
        runTest {
            linkFetch = { LinkPreviewOutcome.Preview(LinkPreview(title = "Kettle")) }
            val sheet = sheet()
            sheet.vm.setLink("https://example.com/kettle")
            runCurrent()
            assertEquals("https://example.com/kettle", sheet.stored()?.link)
            // The preview loads by itself for the stored link, and never renames the item.
            assertEquals(listOf("https://example.com/kettle"), linkAsked)
            assertEquals("Kettle", sheet.state.linkPreview?.title)
            assertEquals("Milk", sheet.stored()?.name)

            sheet.vm.setLink(null)
            runCurrent()
            assertNull(sheet.stored()?.link)
            assertNull(sheet.state.linkPreview)
        }

    @Test
    fun `a viewer can't change the link`() =
        runTest {
            val linked = milk.copy(link = "https://example.com/kettle")
            val sheet = sheet(viewer, linked)
            sheet.vm.setLink(null)
            sheet.vm.setLink("https://example.org/")
            runCurrent()
            assertEquals("https://example.com/kettle", sheet.stored()?.link)
            assertEquals(true, sheet.state.isReadOnly)
        }
}
