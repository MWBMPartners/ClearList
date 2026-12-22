package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.FileByHandActions
import com.mwbm.clearlist.core.data.inbox.FileByHandDraft
import com.mwbm.clearlist.core.data.inbox.FileByHandOutcome
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** When "File by Hand" is offered, and that one tap saves once. Made-up data. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class FileByHandSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val list = ClearList(id = UUID.randomUUID(), name = "Books")

    private class Actions(
        private val list: ClearList,
    ) : FileByHandActions {
        val saves = ArrayList<Triple<UUID, String, UUID?>>()
        val answer = CompletableDeferred<FileByHandOutcome>()

        override suspend fun draft(itemId: UUID) = FileByHandDraft(itemId, "Oat milk", listOf(list), list.id, fileIsDropped = true)

        override suspend fun save(
            itemId: UUID,
            name: String,
            listId: UUID?,
        ): FileByHandOutcome {
            saves += Triple(itemId, name, listId)
            return answer.await()
        }
    }

    private val item = UUID.randomUUID()
    private val local = InboxSamples.nothingFound.copy(id = item.toString(), importId = null, outboxItemId = item.toString())

    @Test
    fun `it is offered only for a capture that never reached the server, and only with V2`() {
        val server = InboxSamples.nothingFound.copy(outboxItemId = UUID.randomUUID().toString())
        val off = local.copy(id = "off")
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                Column {
                    FileByHandButton(local, Actions(list))
                    FileByHandButton(server, Actions(list))
                    FileByHandButton(off, null)
                }
            }
        }
        compose.onNodeWithTag(inboxByHandTag(local.id)).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag(inboxByHandTag(server.id)).assertDoesNotExist()
        compose.onNodeWithTag(inboxByHandTag(off.id)).assertDoesNotExist()
    }

    @Test
    fun `a double tap on Save saves once, and it closes when saved`() {
        val actions = Actions(list)
        var closed = 0
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.LEDGER, darkMode = true) {
                Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
                    FileByHandContent(item, actions) { closed += 1 }
                }
            }
        }
        compose.onNodeWithTag(BY_HAND_SAVE_TAG).performClick()
        compose.onNodeWithTag(BY_HAND_SAVE_TAG).performClick()
        compose.onNodeWithTag(BY_HAND_SAVE_TAG).assertIsNotEnabled()
        assertEquals(listOf(Triple<UUID, String, UUID?>(item, "Oat milk", list.id)), actions.saves)
        actions.answer.complete(FileByHandOutcome.SAVED)
        compose.waitForIdle()
        assertEquals(1, closed)
    }
}
