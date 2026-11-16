package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * More ▸ Icon & Colour (iOS `ListLookSheet`, ViewsComponentsListKinds.swift:249-334) through the screen's view model
 * over Room, the real repository and engine and its scripted server: a kind sets the list's emoji (its type stays),
 * a colour its accent, each marking the list updated; a shared list's change goes to the server as a metadata patch,
 * a personal list's stays on this device, and a view-only copy takes neither.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailLookViewModelTest : ViewModelTestBase() {
    private val party = ListKind.all.first { it.id == "party" }
    private val purple = "#AF52DE"

    private fun TestScope.afterThePause() {
        advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
        runCurrent()
    }

    @Test
    fun `a kind sets a personal list's emoji and a colour its accent, here only, its type kept`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            screen.vm.setKind(party)
            runCurrent()
            screen.vm.setColour(purple)
            runCurrent()
            afterThePause()

            val stored = checkNotNull(screen.store.list(groceries.key))
            assertEquals("🎉", stored.emoji)
            assertEquals(purple, stored.accentColorHex)
            // Party is a general kind; the list stays a grocery list, with its groceries' rules.
            assertEquals(ListType.GROCERY, stored.listType)
            assertEquals(now, stored.updatedAt)
            assertEquals("🎉", screen.content.list.emoji)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `on a shared list the icon and colour reach the other members as a metadata patch`() =
        runTest {
            val screen = screen(shared) { it.insertList(shared, listOf(milk)) }
            screen.vm.setKind(party)
            runCurrent()
            afterThePause()
            screen.vm.setColour(purple)
            runCurrent()
            afterThePause()

            val patches = backend.metadataPatches.map { (_, fields) -> fields.mapValues { (it.value as JsonPrimitive).content } }
            assertEquals(listOf(mapOf("emoji" to "🎉"), mapOf("accent_color_hex" to purple)), patches)
            assertEquals(purple, screen.store.list(shared.key)?.accentColorHex)
        }

    @Test
    fun `a view-only copy keeps its icon and colour`() =
        runTest {
            val viewing = shared.copy(shareRole = ShareRole.VIEWER)
            val screen = screen(viewing) { it.insertList(viewing, listOf(milk)) }
            screen.vm.setKind(party)
            screen.vm.setColour(purple)
            runCurrent()
            afterThePause()

            val stored = checkNotNull(screen.store.list(viewing.key))
            assertEquals(viewing.emoji, stored.emoji)
            assertEquals(viewing.accentColorHex, stored.accentColorHex)
            assertTrue(backend.calls.isEmpty())
        }
}
