package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.CoopChannel
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Shake to suggest on the list screen's view model (iOS `ListDetailView.handleShake` and the sheet's `onAdd` and
 * `onDismiss`, ViewsListDetailView.swift:549-570, :1613-1651), over Room and the real engine: what the sheet suggests,
 * when a shake counts (the setting, a grocery list the user can add to, in front with nothing over it, no typing to
 * undo, the 10 s and 60 s cooldowns in `clearlist.shakeLastTrigger` and `clearlist.shakeDismissNoAdd`), adding a chip
 * once, and the dismissal count.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailShakeViewModelTest : ViewModelTestBase() {
    private val nowSeconds get() = now.toEpochMilli() / 1_000.0

    private fun bought(
        name: String,
        times: Int,
    ) = List(times) { PurchaseRecord.create(name, 1.0, "each", t0.minusSeconds((it + 1) * 86_400L), listName = "Groceries") }

    /** Groceries with Milk and collected Eggs, shown, and a purchase history of coffee (3), pasta (2) and milk (2). */
    private suspend fun kotlinx.coroutines.test.TestScope.groceriesShown(): Screen {
        val screen =
            screen {
                it.insertList(groceries, listOf(milk, eggs))
                (bought("Coffee", 3) + bought("Pasta", 2) + bought("Milk", 2)).forEach { record ->
                    purchaseHistoryDao().upsert(record.toEntity())
                }
            }
        screen.vm.shown()
        runCurrent()
        return screen
    }

    private suspend fun Screen.stored(): List<ListItem> = store.items(content.list.key).sortedBy { it.sortOrder }

    @Test
    fun `a shake suggests the usual buys not on the list, and records when it counted`() =
        runTest {
            val screen = groceriesShown()
            assertTrue(screen.vm.listensForShakes.value)
            assertTrue(screen.vm.shaken(addBarBusy = false, presenting = false))
            runCurrent()
            val sheet = checkNotNull(screen.vm.shake.value)
            assertTrue(sheet.isPersonalized)
            assertEquals(listOf("Coffee", "Pasta"), sheet.suggestions.map { it.name })
            assertEquals(nowSeconds, settings[AppSetting.SHAKE_LAST_TRIGGER], 0.0)
            // While it's up, another shake does nothing.
            assertFalse(screen.vm.shaken(addBarBusy = false, presenting = false))
        }

    @Test
    fun `without purchase history it's the commonly forgotten not on the list`() =
        runTest {
            val screen =
                screen { it.insertList(groceries, listOf(milk, eggs)) }
            screen.vm.shown()
            screen.vm.shaken(addBarBusy = false, presenting = false)
            runCurrent()
            val sheet = checkNotNull(screen.vm.shake.value)
            assertFalse(sheet.isPersonalized)
            assertEquals(
                listOf("Butter", "Salt", "Toilet Paper", "Sponges", "Bin Bags", "Olive Oil", "Garlic", "Onions"),
                sheet.suggestions.map { it.name },
            )
        }

    @Test
    fun `a shake counts once 10 s have passed, or 60 s after three sheets dismissed without adding`() =
        runTest {
            val screen = groceriesShown()
            settings.set(AppSetting.SHAKE_LAST_TRIGGER, nowSeconds - 9)
            assertFalse(screen.vm.shaken(addBarBusy = false, presenting = false))
            settings.set(AppSetting.SHAKE_LAST_TRIGGER, nowSeconds - 10)
            settings.set(AppSetting.SHAKE_DISMISS_NO_ADD, 3)
            assertFalse(screen.vm.shaken(addBarBusy = false, presenting = false))
            settings.set(AppSetting.SHAKE_LAST_TRIGGER, nowSeconds - 60)
            assertTrue(screen.vm.shaken(addBarBusy = false, presenting = false))
        }

    @Test
    fun `no shake counts with the setting off, on another kind of list, a view-only copy, typing to undo, or something over the list`() =
        runTest {
            val screen = groceriesShown()
            assertFalse(screen.vm.shaken(addBarBusy = true, presenting = false))
            assertFalse(screen.vm.shaken(addBarBusy = false, presenting = true))
            settings.set(AppSetting.SHAKE_ENABLED, false)
            runCurrent()
            assertFalse(screen.vm.listensForShakes.value)
            assertFalse(screen.vm.shaken(addBarBusy = false, presenting = false))
            screen.vm.hidden()
            settings.set(AppSetting.SHAKE_ENABLED, true)
            assertFalse("pushed over", screen.vm.shaken(addBarBusy = false, presenting = false))
            assertEquals(0.0, settings[AppSetting.SHAKE_LAST_TRIGGER], 0.0)

            val todo = groceries.copy(id = id(5), name = "Chores", listType = ListType.TODO)
            val chores = screen(todo) { it.insertList(todo, emptyList()) }
            chores.vm.shown()
            runCurrent()
            assertFalse(chores.vm.listensForShakes.value)
            assertFalse(chores.vm.shaken(addBarBusy = false, presenting = false))

            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val viewing = screen(viewer) { it.insertList(viewer, emptyList()) }
            viewing.vm.shown()
            runCurrent()
            assertFalse(viewing.vm.listensForShakes.value)
            assertFalse(viewing.vm.shaken(addBarBusy = false, presenting = false))
            assertNull(viewing.vm.shake.value)
        }

    @Test
    fun `with nothing left to suggest there's no sheet, but the shake still counted`() =
        runTest {
            val everything =
                listOf("Butter", "Salt", "Toilet Paper", "Sponges", "Bin Bags", "Olive Oil", "Garlic", "Onions", "Eggs", "Milk")
                    .mapIndexed { index, name -> ListItem(id = id(100 + index), name = name, sortOrder = index, createdAt = t0) }
            val screen = screen { it.insertList(groceries, everything) }
            screen.vm.shown()
            assertTrue(screen.vm.shaken(addBarBusy = false, presenting = false))
            runCurrent()
            assertNull(screen.vm.shake.value)
            assertEquals(nowSeconds, settings[AppSetting.SHAKE_LAST_TRIGGER], 0.0)
        }

    @Test
    fun `a chip adds its item once with its aisle, and dismissing counts only sheets with nothing added`() =
        runTest {
            val screen = groceriesShown()
            screen.vm.shaken(addBarBusy = false, presenting = false)
            runCurrent()
            assertTrue(screen.vm.addShakeSuggestion(1))
            assertFalse("added already", screen.vm.addShakeSuggestion(1))
            runCurrent()
            assertTrue(checkNotNull(screen.vm.shake.value).suggestions[1].isAdded)
            assertEquals(1, checkNotNull(screen.vm.shake.value).addedCount)
            val pasta = screen.stored().single { it.name == "Pasta" }
            assertEquals(AisleCategory.CANNED_PANTRY, pasta.category)

            settings.set(AppSetting.SHAKE_DISMISS_NO_ADD, 2)
            screen.vm.shakeDismissed()
            runCurrent()
            assertNull(screen.vm.shake.value)
            assertEquals(0, settings[AppSetting.SHAKE_DISMISS_NO_ADD])

            // Nothing added this time: one more towards the longer cooldown.
            settings.set(AppSetting.SHAKE_LAST_TRIGGER, nowSeconds - 10)
            screen.vm.shaken(addBarBusy = false, presenting = false)
            runCurrent()
            screen.vm.shakeDismissed()
            runCurrent()
            assertEquals(1, settings[AppSetting.SHAKE_DISMISS_NO_ADD])
        }

    @Test
    fun `on a shared list a chip's item is sent at once with added in the feed`() =
        runTest {
            backend.remoteLists[shared.id] =
                RemoteList(
                    id = shared.id.toString(),
                    userId = account,
                    name = shared.name,
                    emoji = shared.emoji,
                    listType = shared.listType.raw,
                    accentColorHex = shared.accentColorHex,
                    updatedAt = "2026-10-28T09:00:00+00:00",
                )
            backend.members = listOf(ListShareMember("row-me", shared.id.toString(), account, ShareRole.EDITOR.raw, "Xavi"))
            val editor = shared.copy(shareRole = ShareRole.EDITOR)
            val screen = screen(editor) { it.insertList(editor, emptyList()) }
            screen.vm.shown()
            runCurrent()
            joinAccepted(CoopChannel.topic(shared.id))
            backend.activity.clear()
            screen.vm.shaken(addBarBusy = false, presenting = false)
            runCurrent()
            screen.vm.addShakeSuggestion(0)
            runCurrent()
            assertEquals(listOf(Logged(ActivityAction.ADDED, "Butter")), backend.activity)
        }
}
