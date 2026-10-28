package com.mwbm.clearlist.core.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.mwbm.clearlist.core.database.entity.ClearListEntity
import com.mwbm.clearlist.core.model.ShareRole

/**
 * What a database restored from a backup, or moved from another phone, must
 * lose before anything syncs: the shared lists' copies. Their offline queues,
 * journals and pull cursors are never backed up, so the server is their only
 * source of truth (as iOS pulls shared lists from Supabase); after sign-in the
 * engine imports each one again. Kept without its sync state, a copy could
 * come back as a list the person has since left, or upload items that were
 * deleted for everyone meanwhile (SYNC_SPEC §2.12, the first-pull upload).
 *
 * Personal lists stay, as do read-only copies whose sharing had already
 * ended, which never sync again. Recipes imported into a dropped copy stay as
 * standalone recipes. Photos of the dropped items go with them.
 */
public object RestoredSharedCopies {
    /** A list row in an account's scope whose sharing hasn't ended: what the purge drops. */
    private fun dropped(alias: String) =
        "$alias.accountScope <> '${ClearListEntity.PERSONAL_SCOPE}' AND " +
            "($alias.shareRole IS NULL OR $alias.shareRole <> '${ShareRole.REVOKED.raw}')"

    private val statements =
        listOf(
            "UPDATE recipes SET listAccountScope = NULL, listId = NULL WHERE EXISTS (SELECT 1 FROM lists l " +
                "WHERE l.accountScope = recipes.listAccountScope AND l.id = recipes.listId AND ${dropped("l")})",
            "DELETE FROM list_item_photos WHERE EXISTS (SELECT 1 FROM list_items i JOIN lists l " +
                "ON l.accountScope = i.accountScope AND l.id = i.listId " +
                "WHERE i.accountScope = list_item_photos.accountScope AND i.id = list_item_photos.itemId AND ${dropped("l")})",
            "DELETE FROM list_items WHERE EXISTS (SELECT 1 FROM lists l " +
                "WHERE l.accountScope = list_items.accountScope AND l.id = list_items.listId AND ${dropped("l")})",
            "DELETE FROM lists WHERE ${dropped("lists")}",
        )

    /** Drops them in one transaction, children first, so it holds whether or not foreign keys are enforced yet. */
    public fun remove(connection: SQLiteConnection) {
        connection.execSQL("BEGIN IMMEDIATE TRANSACTION")
        try {
            statements.forEach(connection::execSQL)
            connection.execSQL("COMMIT TRANSACTION")
        } catch (e: Throwable) {
            connection.execSQL("ROLLBACK TRANSACTION")
            throw e
        }
    }
}
