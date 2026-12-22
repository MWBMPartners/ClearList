package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.RecipeImport
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.UUID

/** What the "File by Hand" sheet starts with. [fileIsDropped]: a file that isn't a picture, so only its words are kept, if [hasWords]. */
public data class FileByHandDraft(
    val itemId: UUID,
    val name: String,
    val lists: List<ClearList>,
    val listId: UUID?,
    val fileIsDropped: Boolean,
    val hasWords: Boolean = true,
)

public enum class FileByHandOutcome {
    SAVED,

    /** Nothing was changed: no name, or no list that can be added to. */
    REFUSED,

    /** The capture isn't waiting on this phone any more (filed, dismissed, or ClearList has it now). Nothing was changed. */
    GONE,

    /** It is a picture that couldn't be read. Nothing was changed, so the picture is still there. */
    PHOTO_UNREADABLE,
}

/** What the sheet asks; [FileByHand] answers, a test stands in. */
public interface FileByHandActions {
    /** Null when the capture isn't waiting on this phone. */
    public suspend fun draft(itemId: UUID): FileByHandDraft?

    public suspend fun save(
        itemId: UUID,
        name: String,
        listId: UUID?,
    ): FileByHandOutcome
}

/**
 * "File by Hand" (iOS `FileByHand`, ViewsSmartCapture.swift:252): an ordinary item made from a capture that never reached the
 * server, which is then dropped from the outbox. All of it is on this phone, so it works offline; only the person's Save does it.
 * The capture is looked up again at Save, and a picture that can't be turned into the item's photo keeps the capture.
 */
public class FileByHand(
    private val outbox: InboxOutbox,
    private val applier: InboxApplier,
    private val lists: ListStore,
    private val repository: ListRepository,
    private val emoji: RememberedEmoji,
    private val settings: AppSettings,
    private val scope: () -> String,
    /** The item's photo from the capture's file (iOS `receiptUploadJPEG(maxDimension: 1600, maxBytes: 1_048_576)`). */
    private val photo: suspend (File) -> ByteArray?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : FileByHandActions {
    private val saving = Mutex()

    override suspend fun draft(itemId: UUID): FileByHandDraft? {
        val account = scope()
        val item = waiting(itemId, account) ?: return null
        val open = openLists(account)
        val origin = Ids.parse(item.origin?.id.orEmpty())
        val words = words(item)
        val from =
            open.firstOrNull { list ->
                list.id == origin ||
                    (item.origin?.kind == "item" && origin != null && lists.items(list.key).any { it.id == origin })
            }
        return FileByHandDraft(
            itemId = item.id,
            name = suggestedName(item, words),
            lists = open,
            listId = (from ?: RecipeImport.primaryWritableList(open, settings[AppSetting.NATIVE_GROCERY_LIST_ID]))?.id,
            fileIsDropped = item.kind == InboxOutboxItem.Kind.FILE && !item.isPicture,
            hasWords = words.isNotEmpty(),
        )
    }

    /** One at a time, and a second tap finds the capture gone: never two items. */
    override suspend fun save(
        itemId: UUID,
        name: String,
        listId: UUID?,
    ): FileByHandOutcome =
        saving.withLock {
            val account = scope()
            val item = waiting(itemId, account) ?: return@withLock FileByHandOutcome.GONE
            val list = openLists(account).firstOrNull { it.id == listId } ?: return@withLock FileByHandOutcome.REFUSED
            val title = SwiftText.trimmed(name)
            if (title.isEmpty()) return@withLock FileByHandOutcome.REFUSED
            var picture: ByteArray? = null
            if (item.isPicture) {
                picture = outbox.payloadFile(item)?.let { photo(it) } ?: return@withLock FileByHandOutcome.PHOTO_UNREADABLE
            }
            val words = words(item)
            val place = CaptureLocationStore(applier.prefs, account).record(item.captureId.toString())
            val remembered = emoji.remembered()
            val added =
                repository
                    .addItems(list) { current, items ->
                        val made =
                            ListAdd
                                .newItem(
                                    ServerBounds.text(title, ServerBounds.NAME_LENGTH),
                                    current,
                                    items,
                                    remembered,
                                    emptyList(),
                                    smartSuggestions = false,
                                )?.copy(
                                    link = ServerBounds.link(item.url),
                                    notes = words.takeIf { it.isNotEmpty() }?.let { ServerBounds.text(it, ServerBounds.NOTES_LENGTH) },
                                )
                        listOfNotNull(if (place == null) made else made?.taken(place.fix))
                    }.firstOrNull() ?: return@withLock FileByHandOutcome.REFUSED
            picture?.let { repository.setPhoto(list, added.id, it) }
            // The item is made: a capture that can't be removed now stays in the inbox rather than undoing it.
            withContext(io) { runCatching { outbox.remove(item.id, account) } }
            FileByHandOutcome.SAVED
        }

    /** The capture, while it is still only on this phone. */
    private suspend fun waiting(
        itemId: UUID,
        account: String,
    ): InboxOutboxItem? = withContext(io) { runCatching { outbox.item(itemId, account) }.getOrNull()?.takeIf { it.importId == null } }

    /** The account's open lists this person can add to, in Home's order (iOS `activeLists` and `mayFile`). */
    private suspend fun openLists(account: String): List<ClearList> =
        ListDetail
            .inHomeOrder(lists.activeLists(account).first())
            .filter { it.isEverydayList && !it.isGroup && applier.canAdd(it) }

    private suspend fun words(item: InboxOutboxItem): String =
        withContext(io) {
            if (item.kind == InboxOutboxItem.Kind.TEXT) {
                runCatching { outbox.payloadFile(item)?.readText() }.getOrNull()
            } else {
                outbox.sidecarText(item)
            }.orEmpty()
        }

    public companion object {
        private const val NAME_SUGGESTION = 80

        private val InboxOutboxItem.isPicture: Boolean
            get() = kind == InboxOutboxItem.Kind.FILE && mimeType?.startsWith("image/") == true

        /** The first line that says something, else the address's site (iOS `suggestedName`). */
        public fun suggestedName(
            item: InboxOutboxItem,
            words: String,
        ): String {
            val line =
                words
                    .lineSequence()
                    .map(SwiftText::trimmedOfSpaces)
                    .firstOrNull { it.codePointCount(0, it.length) > 2 && !it.startsWith("Code:") }
            val name = line ?: item.url?.let { runCatching { URI(it).host }.getOrNull() }.orEmpty()
            val count = name.codePointCount(0, name.length).coerceAtMost(NAME_SUGGESTION)
            return name.substring(0, name.offsetByCodePoints(0, count))
        }
    }
}
