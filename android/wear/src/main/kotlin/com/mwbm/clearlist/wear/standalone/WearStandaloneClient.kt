package com.mwbm.clearlist.wear.standalone

import com.mwbm.clearlist.core.wear.StandaloneSnapshots
import com.mwbm.clearlist.core.wear.WatchItemNames
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchReviewAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

/** What a pull makes: the lists with the List Rules applied for the account, and which is the grocery list. */
data class StandalonePull(
    val accountScope: String,
    val lists: List<WatchListSnapshot>,
    val groceryListId: String,
)

/** What the server said of a tick (API_CONTRACT §5.3, §13.2). */
enum class TickReply { TICKED, PENDING, REFUSED, GONE }

/** What the server said of a join code (API_CONTRACT §3.44). */
sealed interface JoinReply {
    /** Joined: [listId] is the list to open. */
    data class Joined(
        val listId: String,
    ) : JoinReply

    /** `invalid_code` (a reply or an exception): "That code didn't work. Ask for a new one." */
    data object Invalid : JoinReply

    /** `rate_limited` (42501): "Too many tries. Wait an hour." */
    data object RateLimited : JoinReply

    /** The server's switch is off (0A000 `join_codes_off`, or 404 `PGRST202` without the migration): nothing was stored. */
    data object Off : JoinReply

    /** One of `accept_invite`'s own words ("This invite has been revoked"). */
    data class Refused(
        val message: String,
    ) : JoinReply
}

/** The server refuses a write in words the watch shows. */
class WearRefused(
    message: String,
) : Exception(message)

/**
 * The standalone watch's REST client (docs/widgets/DESIGN.md §8.6, W42; the §0.1 headers). It **pulls** the account's live lists (§5.5, RLS-scoped), their
 * items (§5.6) and the members states (§3.31, for admin status), and builds snapshot v2 with the List Rules ([StandaloneSnapshots]).
 * It **writes** ticks (§5.3 with the check group and the stored-state reply of §13.2), adds (§5.2's minimal insert), reviews (§3.39)
 * and `list-notify` after a tick on a shared list, and **redeems join codes** (§3.44). Every call is the account's own session; the
 * answer to a write is the server's, and the lists are pulled again after it.
 */
class WearStandaloneClient(
    private val auth: WearAuth,
    private val http: HttpTransport,
    private val clock: () -> Instant = Instant::now,
    private val newId: () -> UUID = UUID::randomUUID,
) {
    private var displayName: String? = null

    private suspend fun call(
        method: String,
        path: String,
        body: JsonElement? = null,
        prefer: String? = null,
        functions: Boolean = false,
    ): HttpResponse {
        val headers =
            buildMap {
                put("Authorization", "Bearer ${auth.accessToken()}")
                put("Content-Type", "application/json")
                if (!functions) put("apikey", WearBackend.ANON_KEY)
                prefer?.let { put("Prefer", it) }
            }
        return http.send(
            HttpRequest(method, "${WearBackend.URL}${if (functions) "/functions/v1" else "/rest/v1"}/$path", headers, body?.toString()),
        )
    }

    private fun rows(reply: HttpResponse): List<JsonObject> {
        if (reply.status !in 200..299) throw WearRefused(message(reply))
        return Json.parseToJsonElement(reply.body).jsonArray.map { it.jsonObject }
    }

    /** The error's words (§0.1): `message`, else `error`, else `msg`. */
    private fun message(reply: HttpResponse): String =
        runCatching {
            val o = Json.parseToJsonElement(reply.body).jsonObject
            listOf("message", "error", "msg").firstNotNullOfOrNull { (o[it] as? JsonPrimitive)?.contentOrNull }
        }.getOrNull() ?: "The server refused (${reply.status})"

    /** The account's lists as the watch shows them. [WearAuthError.SignedOut] when there is no session. */
    suspend fun pull(): StandalonePull {
        val me = auth.userId ?: throw WearAuthError.SignedOut()
        val lists = rows(call("GET", "grocery_lists?select=*&deleted_at=is.null&order=created_at.asc"))
        val items = mutableMapOf<String, List<JsonObject>>()
        val memberships = mutableMapOf<String, StandaloneSnapshots.Membership>()
        for (list in lists) {
            val id = (list["id"] as? JsonPrimitive)?.contentOrNull?.lowercase() ?: continue
            if ((list["layout"] as? JsonPrimitive)?.contentOrNull == "group") continue
            items[id] = rows(call("GET", "list_items?list_id=eq.$id&select=*&deleted_at=is.null&order=sort_order.asc,id.asc&limit=$PAGE"))
            // A personal list has no membership to read: the reply is a refusal, and the person owns it alone.
            val members = call("POST", "rpc/clearlist_list_members", buildJsonObject { put("p_list", id) })
            if (members.status in 200..299) {
                StandaloneSnapshots.membership(Json.parseToJsonElement(members.body), me)?.let { memberships[id] = it }
            }
        }
        val built = StandaloneSnapshots.build(lists, items, memberships, me, accountScope = me)
        return StandalonePull(me, built, StandaloneSnapshots.groceryId(built))
    }

    /** One tick or untick (§5.3, new apps): what the server did with it. */
    suspend fun tick(
        listId: String,
        itemId: String,
        checked: Boolean,
        at: Instant = clock(),
    ): TickReply {
        val me = auth.userId ?: throw WearAuthError.SignedOut()
        val name = name(me)
        // The check group is sent whole: is_checked, checked_by and checked_at together.
        val body =
            buildJsonObject {
                put("is_checked", checked)
                if (checked) put("checked_by", name.orEmpty()) else put("checked_by", JsonNull)
                if (checked) put("checked_at", seconds(at)) else put("checked_at", JsonNull)
            }
        val reply =
            call(
                "PATCH",
                "list_items?id=eq.${itemId.lowercase()}&deleted_at=is.null&select=id,is_checked,tick_pending_by,crossed_out_at",
                body,
                "return=representation",
            )
        val row = rows(reply).firstOrNull() ?: return TickReply.GONE
        val stored = (row["is_checked"] as? JsonPrimitive)?.contentOrNull == "true"
        val pendingBy = (row["tick_pending_by"] as? JsonPrimitive)?.contentOrNull?.lowercase()
        return when {
            stored == checked -> TickReply.TICKED.also { notifyCollected(listId) }
            checked && !stored && pendingBy == me -> TickReply.PENDING.also { notifyCollected(listId) }
            else -> TickReply.REFUSED
        }
    }

    /** §5.2's minimal insert, one row for each name in [text] (split as the phone splits it), after the list's last item. */
    suspend fun add(
        listId: String,
        text: String,
        sortOrder: Int,
    ) {
        val me = auth.userId ?: throw WearAuthError.SignedOut()
        val names = WatchItemNames.names(text)
        if (names.isEmpty()) return
        val body =
            buildJsonArray {
                names.forEachIndexed { index, itemName ->
                    add(
                        buildJsonObject {
                            put("id", newId().toString())
                            put("list_id", listId.lowercase())
                            put("user_id", me)
                            put("source", "manual")
                            put("name", itemName)
                            put("emoji", "")
                            put("quantity", 1)
                            put("unit", "each")
                            put("category", "other")
                            put("is_checked", false)
                            put("sort_order", sortOrder + index)
                        },
                    )
                }
            }
        val reply = call("POST", "list_items", body, "resolution=merge-duplicates,return=minimal")
        if (reply.status !in 200..299) throw WearRefused(message(reply))
    }

    /** §3.39: [action] on [itemIds] (at most 500), as the admin. A refusal (42501 `not_admin`) says so. */
    suspend fun review(
        listId: String,
        itemIds: List<String>,
        action: WatchReviewAction,
    ) {
        val body =
            buildJsonObject {
                put("p_list", listId.lowercase())
                put("p_items", JsonArray(itemIds.map { JsonPrimitive(it.lowercase()) }))
                put("p_action", action.raw)
            }
        val reply = call("POST", "rpc/clearlist_review_ticks", body)
        if (reply.status !in 200..299) throw WearRefused(message(reply))
    }

    /**
     * §3.44: the code as typed. The server normalises it; this only refuses what can't be a code (not 10 symbols). Both the
     * exceptions (`code`, in the error body) and the `{"error", "code"}` replies of HTTP 200 are read.
     */
    suspend fun redeem(code: String): JoinReply {
        val reply = call("POST", "rpc/clearlist_redeem_join_code", buildJsonObject { put("p_code", code) })
        val o = runCatching { Json.parseToJsonElement(reply.body).jsonObject }.getOrNull()
        val errorCode = (o?.get("code") as? JsonPrimitive)?.contentOrNull
        val hint = (o?.get("hint") as? JsonPrimitive)?.contentOrNull
        // 404 PGRST202: the function isn't there, so the switch can't be on.
        if (reply.status == 404 && (errorCode == "PGRST202" || hint == "join_codes_off")) return JoinReply.Off
        if (errorCode == "0A000" || hint == "join_codes_off") return JoinReply.Off
        if (hint == "rate_limited") return JoinReply.RateLimited
        if (errorCode == "22023" || hint == "invalid_code" || errorCode == "invalid_code") return JoinReply.Invalid
        if (reply.status !in 200..299) throw WearRefused(message(reply))
        if ((o?.get("success") as? JsonPrimitive)?.contentOrNull == "true") {
            val list = (o["list_id"] as? JsonPrimitive)?.contentOrNull
            if (list != null) return JoinReply.Joined(list.lowercase())
        }
        val error = (o?.get("error") as? JsonPrimitive)?.contentOrNull
        return if (error != null) JoinReply.Refused(error) else JoinReply.Invalid
    }

    /** Tells the others (§3.12 `collected`; the server makes it `pending` on an approval list). Best effort: a failure is nothing. */
    private suspend fun notifyCollected(listId: String) {
        runCatching {
            call(
                "POST",
                "list-notify",
                buildJsonObject {
                    put("listId", listId.lowercase())
                    put("kind", "collected")
                },
                functions = true,
            )
        }
    }

    private suspend fun name(me: String): String? {
        displayName?.let { return it }
        val rows = runCatching { rows(call("GET", "clearlist_profiles?id=eq.$me&select=display_name")) }.getOrNull()
        return (rows?.firstOrNull()?.get("display_name") as? JsonPrimitive)?.contentOrNull?.also { displayName = it }
    }

    private fun seconds(at: Instant): String = at.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()

    private companion object {
        const val PAGE = 500
    }
}
