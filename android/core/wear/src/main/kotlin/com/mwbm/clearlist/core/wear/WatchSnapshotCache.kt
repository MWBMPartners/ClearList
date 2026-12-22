package com.mwbm.clearlist.core.wear

import com.mwbm.clearlist.core.model.AppStyle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The lists the watch last had, with its optimistic ticks, kept for the next launch and for the Tile (iOS's Watch keeps
 * them in its App Group, `writeWidgetData` and `writeGroceryListID`, UtilitiesAppGroup.swift). Like iOS's
 * snapshots they belong to an account: written only for the [WatchOutbox]'s active account and read back only while
 * it's still active, so another account's lists never show.
 */
public class WatchSnapshotCache(
    private val storage: BlobStore,
    private val outbox: WatchOutbox,
) {
    private data class Stored(
        val accountScope: String,
        val lists: List<WatchListSnapshot>,
        val groceryListId: String,
        val style: String? = null,
        val nowNext: List<WatchNowNext> = emptyList(),
        val cooking: CookingGlance? = null,
    )

    /** The lists kept for the active account; none when there is none or they were another account's (iOS `readWidgetData`). */
    public fun lists(): List<WatchListSnapshot> = current()?.lists.orEmpty()

    /** The grocery list's id, "" when none was kept (iOS `readGroceryListID`). */
    public fun groceryListId(): String = current()?.groceryListId.orEmpty()

    /** Keeps [lists] for [scope] if it's the active account; whether what's kept changed (iOS `writeWidgetData`). */
    public fun writeLists(
        lists: List<WatchListSnapshot>,
        scope: String,
    ): Boolean = write(scope) { it.copy(lists = lists) }

    /** The app's style as last received ([AppStyle.NATIVE] when none was kept; the look survives a restart). */
    public fun style(): AppStyle = AppStyle.fromRaw(current()?.style) ?: AppStyle.NATIVE

    /** The upcoming plans as last received. */
    public fun nowNext(): List<WatchNowNext> = current()?.nowNext.orEmpty()

    /** The cooking step as last received. */
    public fun cooking(): CookingGlance? = current()?.cooking

    /** Keeps the style, the plans and the cooking step for [scope] if it's the active account. */
    public fun writeLook(
        style: String?,
        nowNext: List<WatchNowNext>,
        scope: String,
        cooking: CookingGlance? = null,
    ): Boolean = write(scope) { it.copy(style = style, nowNext = nowNext.take(WatchNowNext.MAX), cooking = cooking) }

    /** Keeps the grocery list's id for [scope] if it's the active account (iOS `writeGroceryListID`). */
    public fun writeGroceryListId(
        id: String,
        scope: String,
    ): Boolean = write(scope) { it.copy(groceryListId = id) }

    /** Forgets the lists (iOS `deactivateAccountScope` removes the snapshots); whether anything was kept. */
    public fun clear(): Boolean =
        synchronized(this) {
            if (storage.read()?.isNotEmpty() != true) return false
            storage.write(ByteArray(0))
            true
        }

    private fun current(): Stored? {
        val active = runCatching { outbox.activeScope() }.getOrNull() ?: return null
        return load()?.takeIf { it.accountScope == active }
    }

    private fun write(
        scope: String,
        change: (Stored) -> Stored,
    ): Boolean =
        synchronized(this) {
            val active = runCatching { outbox.activeScope() }.getOrNull()
            if (active == null || active != scope) return false
            val previous = load()?.takeIf { it.accountScope == scope } ?: Stored(scope, emptyList(), "")
            val bytes = encode(change(previous))
            if (bytes contentEquals storage.read()) return false
            storage.write(bytes)
            true
        }

    private fun load(): Stored? =
        runCatching {
            val bytes = storage.read()?.takeIf { it.isNotEmpty() } ?: return null
            val o = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject ?: return null
            val lists = o["lists"] as? JsonArray ?: return null
            Stored(
                accountScope = o.string("accountScope") ?: return null,
                lists = lists.map { WatchSnapshotJson.readList(it) ?: return null },
                groceryListId = o.string("groceryListID") ?: return null,
                style = o.string("style"),
                nowNext = WatchNowNext.decode(o["nowNext"]?.stringOrNull()?.toByteArray(Charsets.UTF_8)),
                cooking = CookingGlance.decode(o["cooking"]?.stringOrNull()?.toByteArray(Charsets.UTF_8)),
            )
        }.getOrNull()

    private fun encode(stored: Stored): ByteArray =
        JsonObject(
            sortedMapOf<String, JsonElement>(
                "accountScope" to JsonPrimitive(stored.accountScope),
                "groceryListID" to JsonPrimitive(stored.groceryListId),
                "lists" to JsonArray(stored.lists.map(WatchSnapshotJson::list)),
            ).apply {
                stored.style?.let { put("style", JsonPrimitive(it)) }
                if (stored.nowNext.isNotEmpty()) put("nowNext", JsonPrimitive(WatchNowNext.encode(stored.nowNext).toString(Charsets.UTF_8)))
                stored.cooking?.let { put("cooking", JsonPrimitive(it.encode().toString(Charsets.UTF_8))) }
            },
        ).toString().toByteArray(Charsets.UTF_8)
}
