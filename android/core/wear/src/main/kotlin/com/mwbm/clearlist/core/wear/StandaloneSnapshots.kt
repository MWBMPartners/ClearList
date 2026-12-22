package com.mwbm.clearlist.core.wear

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.OffsetDateTime

/**
 * What a standalone watch makes of the rows it pulls (docs/widgets/DESIGN.md §8.6, W42): `[WatchListSnapshot]` v2, with the List Rules
 * applied for the account, so the screens, Tiles and complications read the same thing a phone's snapshot gives them. The rows are
 * PostgREST's (API_CONTRACT §2.1, §2.2, §13.1) and the members state is `clearlist_list_members`' (§3.31). Pure.
 */
public object StandaloneSnapshots {
    /** What one list's members reply says of the person. */
    public data class Membership(
        val role: String,
        val isAdmin: Boolean,
        val members: Int,
    )

    /**
     * The lists the person can see, in the order given: live ones, not archived and not group roots (which hold no items), each with
     * its live items. [items] and [memberships] are by lowercase list id; a list with no membership reply is the person's own and
     * unshared.
     */
    public fun build(
        lists: List<JsonObject>,
        items: Map<String, List<JsonObject>>,
        memberships: Map<String, Membership>,
        me: String,
        accountScope: String,
    ): List<WatchListSnapshot> =
        lists
            .filter { it.text("deleted_at") == null && it.flag("is_archived") != true && it.text("layout") != "group" }
            .mapNotNull { list ->
                val id = list.text("id")?.lowercase() ?: return@mapNotNull null
                val owner = list.text("user_id")?.lowercase() == me.lowercase()
                val member = memberships[id]
                val role = if (owner) "owner" else member?.role ?: "viewer"
                val actor = WatchActor(me, role, isAdmin = owner || member?.isAdmin == true)
                val rules =
                    WatchRuleSet(
                        membersAdd = list.flag("rule_members_add") ?: true,
                        membersTick = list.flag("rule_members_tick") ?: true,
                        tickApproval = list.flag("rule_tick_approval") ?: false,
                        membersClear = list.flag("rule_members_clear") ?: true,
                        membersDeleteOwn = list.flag("rule_members_delete_own") ?: true,
                    )
                val shared = (member?.members ?: 1) > 1
                val rows =
                    items[id].orEmpty().filter {
                        it.text("deleted_at") == null &&
                            it.text("removed_at") == null &&
                            it.text("crossed_out_at") == null
                    }
                WatchListSnapshot(
                    id = id,
                    name = list.text("name") ?: "",
                    emoji = list.text("emoji") ?: "",
                    accentColorHex = list.text("accent_color_hex") ?: "#007AFF",
                    isPinned = list.flag("is_pinned") ?: false,
                    budget = list.number("budget"),
                    items =
                        rows
                            .sortedWith(
                                compareBy({ it.number("sort_order") ?: 0.0 }, { it.text("id") }),
                            ).map { item(it, actor, rules, shared, me) },
                    accountScope = accountScope,
                    isReadOnly = !actor.canEdit,
                    listType = list.text("list_type"),
                    isShared = shared,
                    canAdd = WatchRules.canAdd(actor, rules),
                    isAdmin = WatchRules.canReview(actor),
                    needsApproval = shared && rules.tickApproval,
                    isProject = if (list.text("layout") == "project" && list.text("parent_list_id") == null) true else null,
                )
            }

    /** The app's grocery list for the watch: the first writable grocery list, "" when there is none (iOS `groceryListID`). */
    public fun groceryId(lists: List<WatchListSnapshot>): String =
        lists.firstOrNull { it.listType == "grocery" && it.allowsChanges }?.id.orEmpty()

    private fun item(
        row: JsonObject,
        actor: WatchActor,
        rules: WatchRuleSet,
        shared: Boolean,
        me: String,
    ): WatchItemSnapshot {
        val checked = row.flag("is_checked") ?: false
        val author = row.text("user_id")
        val pendingBy = row.text("tick_pending_by")
        val pending = pendingBy != null && !checked
        val mine = pending && pendingBy.lowercase() == me.lowercase()
        val assignedToMe = row.text("assignee_id")?.lowercase() == me.lowercase()
        return WatchItemSnapshot(
            id = row.text("id")?.lowercase() ?: "",
            name = row.text("name") ?: "",
            emoji = row.text("emoji") ?: "",
            quantity = row.number("quantity")?.takeIf { it.isFinite() } ?: 1.0,
            unit = row.text("unit") ?: "each",
            isChecked = checked,
            category = row.text("category"),
            isPending = pending,
            tick = WatchRules.widgetTick(checked, author, actor, rules),
            pendingMine = if (mine) true else null,
            // W12: the ticker's name only to an admin, or to the ticker.
            pendingBy = if (pending && (WatchRules.canReview(actor) || mine)) row.text("tick_pending_name") else null,
            pendingAt = if (pending) row.text("tick_pending_at")?.let(::instant) else null,
            addedBy = if (shared && author?.lowercase() != me.lowercase()) row.text("added_by") else null,
            assignee = row.text("assignee_name"),
            assignedToMe = if (assignedToMe) true else null,
            dueAt = row.text("due_at")?.let(::instant),
        )
    }

    /** `2026-10-27T12:34:56.123456+00:00` or a plain `Z` time. */
    public fun instant(text: String): Instant? = runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.flag(key: String): Boolean? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    private fun JsonObject.number(key: String): Double? =
        (get(key) as? JsonPrimitive)?.let {
            if (it.isString) it.content.toDoubleOrNull() else it.doubleOrNull
        }

    /** The members state's reply (§3.31) as [Membership] for [me], or null when it names no role. */
    public fun membership(
        reply: JsonElement,
        me: String,
    ): Membership? {
        val o = reply as? JsonObject ?: return null
        val role = o.text("myRole") ?: return null
        val members = o["members"] as? JsonArray ?: JsonArray(emptyList())
        val mine = members.mapNotNull { it as? JsonObject }.firstOrNull { it.text("userId")?.lowercase() == me.lowercase() }
        return Membership(role, mine?.flag("isAdmin") == true || role == "owner", members.size)
    }
}
