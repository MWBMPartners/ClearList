package com.mwbm.clearlist.core.database.inbox

import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.inbox.FileByHand
import com.mwbm.clearlist.core.data.inbox.FileByHandOutcome
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.util.UUID

/** "File by Hand" over the real stores (iOS `FileByHand`). Nothing here reaches a server: it is all as offline. Made-up data. */
@RunWith(RobolectricTestRunner::class)
class FileByHandTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val outbox by lazy { InboxOutbox(folder.newFolder("outbox")) }
    private val jpeg = byteArrayOf(1, 2, 3)
    private var picture: ByteArray? = jpeg

    private val groceries =
        ClearList(
            id = UUID.randomUUID(),
            name = "Groceries",
            listType = ListType.GROCERY,
            backupAccountScope = ALICE,
            updatedAt = Instant.ofEpochSecond(2000),
        )
    private val books =
        ClearList(id = UUID.randomUUID(), name = "Books", backupAccountScope = ALICE, updatedAt = Instant.ofEpochSecond(1000))

    private fun TestScope.subject(phone: InboxPhone) =
        FileByHand(
            outbox,
            phone.applier,
            phone.lists,
            phone.repository,
            RoomRememberedEmoji(phone.db),
            InMemoryAppSettings(),
            scope = { ALICE },
            photo = { picture },
            io = StandardTestDispatcher(testScheduler),
        )

    private suspend fun InboxPhone.seed() {
        lists.insertList(groceries, emptyList())
        lists.insertList(books, emptyList())
    }

    @Test
    fun `typed words become one ordinary item in the chosen list and the capture is gone`() =
        runTest {
            val phone = InboxPhone(this).also { it.seed() }
            val capture = outbox.enqueueText("  Code: 123\nOat milk\nfor Friday", ALICE, UUID.randomUUID())
            val byHand = subject(phone)

            val draft = byHand.draft(capture.id)!!
            assertEquals("Oat milk", draft.name)
            assertEquals(listOf("Groceries", "Books"), draft.lists.map { it.name })
            assertEquals(groceries.id, draft.listId)
            // Nothing is filed by looking.
            assertTrue(phone.allItems().isEmpty())

            assertEquals(FileByHandOutcome.SAVED, byHand.save(capture.id, " Oat milk ", books.id))
            val item = phone.itemsOf(books).single()
            assertEquals("Oat milk", item.name)
            assertEquals("  Code: 123\nOat milk\nfor Friday", item.notes)
            assertNull(outbox.item(capture.id, ALICE))
        }

    @Test
    fun `two saves at once make one item`() =
        runTest {
            val phone = InboxPhone(this).also { it.seed() }
            val capture = outbox.enqueueText("Oat milk", ALICE, UUID.randomUUID())
            val byHand = subject(phone)

            val first = async { byHand.save(capture.id, "Oat milk", groceries.id) }
            val second = async { byHand.save(capture.id, "Oat milk", groceries.id) }

            assertEquals(setOf(FileByHandOutcome.SAVED, FileByHandOutcome.GONE), setOf(first.await(), second.await()))
            assertEquals(1, phone.allItems().size)
        }

    @Test
    fun `a link keeps its address and is named for its site, in the list it was captured on`() =
        runTest {
            val phone = InboxPhone(this).also { it.seed() }
            val capture =
                outbox.enqueueUrl(
                    "https://example.com/a/page",
                    ALICE,
                    UUID.randomUUID(),
                    origin = InboxEnvelope.Origin(kind = "list", id = books.id.toString()),
                )
            val byHand = subject(phone)
            val draft = byHand.draft(capture.id)!!
            assertEquals("example.com", draft.name)
            assertEquals(books.id, draft.listId)

            byHand.save(capture.id, draft.name, draft.listId)
            assertEquals("https://example.com/a/page", phone.itemsOf(books).single().link)
        }

    @Test
    fun `a file with no words read from it doesn't say they are kept`() =
        runTest {
            val phone = InboxPhone(this).also { it.seed() }
            val source = folder.newFile("made-up.pdf").apply { writeBytes(byteArrayOf(9, 9, 9, 9)) }
            val capture = outbox.enqueueFile(source, mimeType = "application/pdf", scope = ALICE, captureId = UUID.randomUUID())
            val draft = subject(phone).draft(capture.id)!!
            assertEquals(listOf(true, false), listOf(draft.fileIsDropped, draft.hasWords))
        }

    @Test
    fun `a picture becomes the item's photo, and one that can't be read keeps the capture`() =
        runTest {
            val phone = InboxPhone(this).also { it.seed() }
            val source = folder.newFile("made-up.jpg").apply { writeBytes(byteArrayOf(9, 9, 9, 9)) }
            val capture = outbox.enqueueFile(source, mimeType = "image/jpeg", scope = ALICE, captureId = UUID.randomUUID())
            val byHand = subject(phone)
            assertEquals(false, byHand.draft(capture.id)!!.fileIsDropped)

            picture = null
            assertEquals(FileByHandOutcome.PHOTO_UNREADABLE, byHand.save(capture.id, "Poster", books.id))
            assertTrue(phone.allItems().isEmpty())
            assertTrue(outbox.item(capture.id, ALICE) != null)

            picture = jpeg
            assertEquals(FileByHandOutcome.SAVED, byHand.save(capture.id, "Poster", books.id))
            assertArrayEquals(jpeg, phone.lists.observePhoto(books.key, phone.itemsOf(books).single().id).first())
        }

    @Test
    fun `a blank name, an unknown list and another account's capture change nothing`() =
        runTest {
            val phone = InboxPhone(this).also { it.seed() }
            val capture = outbox.enqueueText("Oat milk", ALICE, UUID.randomUUID())
            val theirs = outbox.enqueueText("Secret", BOB, UUID.randomUUID())
            val byHand = subject(phone)

            assertEquals(FileByHandOutcome.REFUSED, byHand.save(capture.id, "   ", books.id))
            assertEquals(FileByHandOutcome.REFUSED, byHand.save(capture.id, "Oat milk", UUID.randomUUID()))
            assertEquals(FileByHandOutcome.GONE, byHand.save(theirs.id, "Secret", books.id))
            assertNull(byHand.draft(theirs.id))
            assertTrue(phone.allItems().isEmpty())
            assertTrue(outbox.item(capture.id, ALICE) != null)
        }
}
