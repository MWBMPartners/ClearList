package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How the list deleter reaches storage and sync. */
public interface ListDeletionPort {
    /** Whether the list still exists here (sync may delete it during the Undo window). */
    public fun isAvailable(list: ClearList): Boolean

    /** A personal list: deleted at once. */
    public fun deletePersonal(list: ClearList)

    /** A shared list: leave or stop sharing through the sync engine ([SharedListSyncEngine.deleteList]), so others keep their items. */
    public suspend fun deleteShared(list: ClearList)
}

/**
 * Deleting a list with Undo (iOS `ListDeleter`): the list disappears at once
 * and an Undo bar shows; the deletion runs when the window ends (or the app
 * goes to the background: call [commit]), so Undo has nothing to restore.
 * Use from the main thread.
 */
public class ListDeleter(
    private val scope: CoroutineScope,
    private val port: ListDeletionPort,
) {
    public companion object {
        public val UNDO_WINDOW: Duration = 6.seconds

        /** The Undo bar's text. */
        public fun message(list: ClearList): String {
            val name = "\u201C${list.name}\u201D"
            if (!list.isSharedRemotely || list.shareRole == ShareRole.REVOKED) return "Deleted $name"
            return if (list.shareRole == ShareRole.OWNER) "Deleted $name and stopped sharing" else "Left $name"
        }
    }

    public data class Pending(
        val list: ClearList,
        val message: String,
    ) {
        /** Read out by TalkBack when the bar appears. */
        val announcement: String get() = "$message. Undo available."
    }

    public data class State(
        /** The list waiting out its Undo window. */
        val pending: Pending? = null,
        /** Hidden from Home and the archive: the pending list, and shared lists still reaching the server. */
        val hiddenIds: Set<UUID> = emptySet(),
        /** A shared list couldn't be deleted (e.g. offline), so it is back: "Couldn't Delete List". */
        val errorMessage: String? = null,
    )

    private val mutableState = MutableStateFlow(State())
    public val state: StateFlow<State> = mutableState.asStateFlow()
    private var timer: Job? = null

    public fun isHidden(list: ClearList): Boolean = list.id in mutableState.value.hiddenIds

    /** Hides [list] now and deletes it when the Undo window ends. Permanent lists are never deleted. */
    public fun delete(list: ClearList) {
        if (!port.isAvailable(list) || list.isPermanent) return
        // One Undo at a time: the previous deletion goes ahead.
        commit()
        mutableState.update { it.copy(pending = Pending(list, message(list)), hiddenIds = it.hiddenIds + list.id) }
        timer =
            scope.launch {
                delay(UNDO_WINDOW)
                timer = null
                commit()
            }
    }

    public fun undo() {
        val pending = mutableState.value.pending ?: return
        endWindow()
        mutableState.update { it.copy(hiddenIds = it.hiddenIds - pending.list.id) }
    }

    /** Ends the Undo window now. A shared list stays hidden until the server answers, and comes back if it refuses. */
    public fun commit() {
        val pending = mutableState.value.pending ?: return
        endWindow()
        val list = pending.list
        if (!port.isAvailable(list) || !list.isSharedRemotely) {
            if (port.isAvailable(list)) port.deletePersonal(list)
            unhide(list.id)
            return
        }
        scope.launch {
            try {
                // Sync may have deleted it in the meantime.
                if (port.isAvailable(list)) port.deleteShared(list)
            } catch (e: CancellationException) {
                ensureActive()
            } catch (e: Exception) {
                mutableState.update {
                    it.copy(
                        // iOS `ErrorText.message(for:)` (ViewsHomeView.swift `delete(_:in:)`): never the system's text.
                        errorMessage = "\u201C${list.name}\u201D is still on this device. ${ErrorText.message(e)}",
                    )
                }
            } finally {
                unhide(list.id)
            }
        }
    }

    public fun dismissError() {
        mutableState.update { it.copy(errorMessage = null) }
    }

    private fun unhide(id: UUID) {
        mutableState.update { it.copy(hiddenIds = it.hiddenIds - id) }
    }

    private fun endWindow() {
        timer?.cancel()
        timer = null
        mutableState.update { it.copy(pending = null) }
    }
}

/**
 * The item an Undo window is open for, kept across a crash (iOS
 * `PendingItemDelete`): if the app dies mid-window, the next launch finishes
 * the deletion the person asked for.
 */
public class PendingItemDelete(
    private val store: PreferenceStore,
) {
    public companion object {
        public const val KEY: String = "clearlist.pendingItemDelete"
    }

    public val recordedId: UUID? get() = store.getString(KEY)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    public fun record(id: UUID) {
        store.putString(KEY, id.toString().uppercase())
    }

    public fun clear() {
        store.remove(KEY)
    }

    /** At launch: the item whose deletion was interrupted, cleared so it is handled once. */
    public fun takeInterrupted(): UUID? = recordedId.also { clear() }
}

/** How the item undo reaches storage and sync. */
public interface ItemDeletionPort {
    /** Whether the item and its list still exist (a collaborator may delete either during the window). */
    public fun isAvailable(item: ListItem): Boolean

    /** Deletes the item for real, telling sync first on a shared list. */
    public fun delete(item: ListItem)
}

/**
 * Deleting an item with Undo (iOS `ListDetailView.deleteWithUndo`): the row
 * goes at once and "Deleted “<name>” · Undo" shows; the item is deleted when the
 * window ends or another item is deleted. Use from the main thread.
 */
public class ItemDeleteUndo(
    private val scope: CoroutineScope,
    private val port: ItemDeletionPort,
    private val record: PendingItemDelete,
) {
    public companion object {
        public val UNDO_WINDOW: Duration = 4.seconds

        /** The toast's text, worded as a deleted list's (iOS `ListDetailView.deletedMessage`): "Deleted “Milk”". */
        public fun message(item: ListItem): String = "Deleted \u201C${item.name}\u201D"
    }

    private val mutablePending = MutableStateFlow<ListItem?>(null)

    /** The item waiting out its window; the list screen hides it and shows the toast. */
    public val pending: StateFlow<ListItem?> = mutablePending.asStateFlow()
    private var timer: Job? = null

    /** Starts the window; false (nothing happens) on a view-only list or an item already gone. */
    public fun delete(
        item: ListItem,
        listIsReadOnly: Boolean,
    ): Boolean {
        if (listIsReadOnly || !port.isAvailable(item)) return false
        commit()
        mutablePending.value = item
        record.record(item.id)
        timer =
            scope.launch {
                delay(UNDO_WINDOW)
                timer = null
                commit()
            }
        return true
    }

    /** The item to show again, or null when it or its list went during the window. */
    public fun undo(): ListItem? {
        val item = mutablePending.value ?: return null
        clear()
        return item.takeIf { port.isAvailable(it) }
    }

    public fun commit() {
        val item = mutablePending.value ?: return
        if (port.isAvailable(item)) port.delete(item)
        clear()
    }

    private fun clear() {
        record.clear()
        timer?.cancel()
        timer = null
        mutablePending.value = null
    }
}
