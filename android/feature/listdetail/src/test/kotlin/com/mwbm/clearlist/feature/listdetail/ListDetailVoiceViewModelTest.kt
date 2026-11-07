package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.data.SpeechRecognition
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The add bar's voice input on the list screen's view model (iOS `AddItemPanel`'s dictation and
 * `ListDetailView.addVoiceItems`, ViewsListDetailView.swift:1565-1580, :2197-2351), over Room and the real engine with
 * a fake recogniser: recording and what's heard so far, the items split and added as typed text is (remembered emoji
 * and amount), "Added N items" for 2 s, the bar emptied, the mic tip's count, paste detection off while recording,
 * stopping as the screen goes, a view-only copy adding nothing, a shared list's items sent with "added", and the
 * error haptic and the microphone alert.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailVoiceViewModelTest : ViewModelTestBase() {
    private val Screen.panel: AddPanelState get() = vm.addPanel.value

    private suspend fun Screen.stored(): List<ListItem> = store.items(content.list.key).sortedBy { it.sortOrder }

    /** Every event the screen is asked to act on, from now. */
    private fun TestScope.events(screen: Screen): List<VoiceEvent> =
        mutableListOf<VoiceEvent>().also { events ->
            backgroundScope.launch { screen.vm.voice.toList(events) }
            runCurrent()
        }

    @Test
    fun `dictation records, shows what's heard, and adds each item it splits off with Added N items for 2 s`() =
        runTest {
            val screen =
                screen {
                    it.insertList(groceries, listOf(milk))
                    customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id = id(40), itemName = "eggs", emoji = "🐣"))
                    List(3) { n -> PurchaseRecord.create("Bread", 2.0, "each", t0.minusSeconds(n * 86_400L), listName = "Groceries") }
                        .forEach { record -> purchaseHistoryDao().upsert(record.toEntity()) }
                }
            val events = events(screen)
            runCurrent()

            screen.vm.toggleDictation()
            runCurrent()
            assertTrue(screen.panel.isRecording)
            speech.listener.heard("eggs")
            runCurrent()
            assertEquals("eggs", screen.panel.transcript)
            speech.listener.heard("eggs and bread, tomatoes")
            speech.listener.ended(SpeechRecognition.End.FINISHED)
            runCurrent()

            assertFalse(screen.panel.isRecording)
            assertEquals("", screen.panel.transcript)
            val stored = screen.stored()
            assertEquals(listOf("Milk", "eggs", "bread", "tomatoes"), stored.map { it.name })
            // As typed text is added: the remembered emoji, the usual amount, the catalog's aisle.
            assertEquals("🐣", stored[1].emoji)
            assertEquals(2.0, stored[2].quantity, 0.0)
            assertEquals(listOf(VoiceEvent.CLEARED), events)
            assertEquals(3, screen.panel.voiceAdded?.count)

            advanceTimeBy(1_999)
            assertNotNull(screen.panel.voiceAdded)
            advanceTimeBy(2)
            assertNull(screen.panel.voiceAdded)
        }

    @Test
    fun `a second dictation restarts the confirmation's wait, and the mic stops a recording at once`() =
        runTest {
            val screen = screen { it.insertList(groceries, emptyList()) }
            screen.vm.toggleDictation()
            speech.listener.heard("milk")
            screen.vm.toggleDictation()
            runCurrent()
            val first = screen.panel.voiceAdded
            assertEquals(1, first?.count)
            assertEquals(1, speech.cancels)

            advanceTimeBy(1_500)
            screen.vm.toggleDictation()
            speech.listener.heard("tea and coffee")
            screen.vm.toggleDictation()
            runCurrent()
            assertEquals(2, screen.panel.voiceAdded?.count)
            advanceTimeBy(1_000)
            assertNotNull("restarted, not cut short by the first's", screen.panel.voiceAdded)
            advanceTimeBy(1_001)
            assertNull(screen.panel.voiceAdded)
            assertEquals(listOf("milk", "tea", "coffee"), screen.stored().map { it.name })
        }

    @Test
    fun `the tip shows for a list's first five openings, and never again once the mic has recorded`() =
        runTest {
            settings.set(AppSetting.TIP_SHOWN_COUNT, 4)
            val screen = screen { it.insertList(groceries, emptyList()) }
            runCurrent()
            assertEquals(5, settings[AppSetting.TIP_SHOWN_COUNT])
            assertTrue(screen.panel.showsMicTip)

            screen.vm.toggleDictation()
            runCurrent()
            assertEquals(6, settings[AppSetting.TIP_SHOWN_COUNT])
            assertFalse(screen.panel.showsMicTip)
        }

    @Test
    fun `the sixth opening hides the tip, and later ones leave the count`() =
        runTest {
            settings.set(AppSetting.TIP_SHOWN_COUNT, 5)
            val screen = screen { it.insertList(groceries, emptyList()) }
            runCurrent()
            assertEquals(6, settings[AppSetting.TIP_SHOWN_COUNT])
            assertFalse(screen.panel.showsMicTip)
            screen.vm.hidden()

            screen(groceries.copy(id = id(4))) { it.insertList(groceries.copy(id = id(4)), emptyList()) }
            runCurrent()
            assertEquals(6, settings[AppSetting.TIP_SHOWN_COUNT])
        }

    @Test
    fun `while the mic records, text arriving in jumps is never taken for a paste`() =
        runTest {
            val screen = screen { it.insertList(groceries, emptyList()) }
            screen.vm.toggleDictation()
            assertNull(screen.vm.typed("", "milk, eggs, bread"))
            screen.vm.toggleDictation()
            assertEquals(listOf("milk", "eggs", "bread"), screen.vm.typed("", "milk, eggs, bread"))
        }

    @Test
    fun `leaving the screen or the app stops recording and adds what was heard`() =
        runTest {
            val screen = screen { it.insertList(groceries, emptyList()) }
            screen.vm.toggleDictation()
            speech.listener.heard("butter")
            screen.vm.stopDictation()
            runCurrent()
            assertFalse(screen.panel.isRecording)
            assertEquals(listOf("butter"), screen.stored().map { it.name })

            screen.vm.toggleDictation()
            speech.listener.heard("jam")
            screen.vm.hidden()
            runCurrent()
            assertEquals(listOf("butter", "jam"), screen.stored().map { it.name })
            assertEquals(2, speech.cancels)
        }

    @Test
    fun `a view-only copy adds nothing and keeps what was heard in the bar`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val screen = screen(viewer) { it.insertList(viewer, listOf(milk)) }
            val events = events(screen)
            screen.vm.toggleDictation()
            speech.listener.heard("crisps")
            speech.listener.ended(SpeechRecognition.End.FINISHED)
            runCurrent()
            assertEquals(listOf("Milk"), screen.stored().map { it.name })
            assertNull(screen.panel.voiceAdded)
            assertEquals(emptyList<VoiceEvent>(), events)
        }

    @Test
    fun `on a shared list each dictated item is sent at once with added in the feed`() =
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
            val editor = shared.copy(shareRole = ShareRole.EDITOR)
            val screen = screen(editor) { it.insertList(editor, emptyList()) }
            backend.activity.clear()
            screen.vm.toggleDictation()
            speech.listener.heard("crisps and dip")
            speech.listener.ended(SpeechRecognition.End.FINISHED)
            runCurrent()
            assertEquals(listOf("crisps", "dip"), backend.upserted.map { it["name"].toString().trim('"') })
            assertEquals(listOf(Logged(ActivityAction.ADDED, "crisps"), Logged(ActivityAction.ADDED, "dip")), backend.activity)
        }

    @Test
    fun `a recogniser that can't start is the error haptic, and a refused microphone the alert`() =
        runTest {
            val screen = screen { it.insertList(groceries, emptyList()) }
            val events = events(screen)
            speech.available = false
            screen.vm.toggleDictation()
            runCurrent()
            assertFalse(screen.panel.isRecording)

            speech.available = true
            screen.vm.toggleDictation()
            speech.listener.ended(SpeechRecognition.End.NOT_ALLOWED)
            runCurrent()
            assertEquals(listOf(VoiceEvent.FAILED, VoiceEvent.NOT_ALLOWED), events)
        }
}
