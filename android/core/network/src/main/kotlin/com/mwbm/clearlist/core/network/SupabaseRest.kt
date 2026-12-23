package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.RemoteListShape
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.SyncedListMetadata
import com.mwbm.clearlist.core.sync.UniversalColumns
import com.mwbm.clearlist.core.sync.string
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * PostgREST calls for shared lists, exactly as iOS makes them
 * (`ServicesSupabaseManager.swift` `sharingRequest` and its callers;
 * API_CONTRACT §0.1, §5). Ids go lowercase; timestamps whole-second `Z`.
 */
public class SupabaseRest(
    private val config: SupabaseConfig,
    private val auth: AuthClient,
    private val inviteTokens: InviteTokenStore,
    private val clock: () -> Instant = Instant::now,
) {
    // Request runner

    /** One authenticated call. Any non-2xx is [SupabaseError.Http]; the raw body comes back otherwise. */
    public suspend fun request(
        path: String,
        method: String,
        body: JsonElement? = null,
        prefer: String? = null,
        timeout: Duration = HttpTransport.DEFAULT_TIMEOUT,
    ): String {
        val lease = auth.accountLease
        auth.validate(lease)
        body?.let(::requireFinite)
        val token = auth.validToken()
        auth.validate(lease)
        val response = auth.send(SupabaseRequests.rest(config, path, method, token, body, prefer), timeout)
        if (response.status !in 200..299) throw SupabaseError.http(response.status, response.body)
        return response.body
    }

    private suspend fun <T> get(
        path: String,
        decoder: DeserializationStrategy<T>,
    ): T = decode(request(path, "GET"), decoder)

    // Bills (holiday plan M7 §7; API_CONTRACT §5.20)

    /**
     * One shared-bill call, answered with its status and body whatever the status (iOS `billRequest`,
     * ServicesSupabaseManager.swift:1880-1887): the bill outbox decides per status and PostgREST code what to do. A 401
     * refreshes the session once and repeats the call (iOS `SharedBills.request`, ServicesSharedBills.swift:1050-1056).
     * Throws only when the call couldn't be made or answered: no session, the account changed (a CancellationException),
     * the network (an IOException).
     */
    public suspend fun billRequest(
        path: String,
        method: String,
        body: JsonElement? = null,
        prefer: String? = null,
        timeout: Duration = HttpTransport.DEFAULT_TIMEOUT,
    ): HttpResponse {
        val reply = send(path, method, body, prefer, timeout)
        if (reply.status != 401) return reply
        auth.refreshSession()
        return send(path, method, body, prefer, timeout)
    }

    /**
     * A bill's new rows of [table] (`ignore-duplicates`, `return=representation`), one POST per column group
     * ([SupabaseRows.columnGroups]: members and guests, lines with and without a unit price; iOS `send(.insertMany)`,
     * ServicesSharedBills.swift:1681-1695). Every group's reply, in order: the first that isn't 2xx ends them, for its code;
     * each 2xx one carries the rows it stored (none for rows ignored as duplicates).
     */
    public suspend fun insertBillRows(
        table: String,
        rows: List<JsonObject>,
    ): List<HttpResponse> {
        val replies = mutableListOf<HttpResponse>()
        for (group in SupabaseRows.columnGroups(rows)) {
            val reply = billRequest("/rest/v1/$table", "POST", JsonArray(group), BillRows.INSERT_PREFER)
            replies += reply
            if (reply.status !in 200..299) break
        }
        return replies
    }

    /**
     * A payment's rows in ONE request (a JSON array, `ignore-duplicates`, `return=representation`): the server refuses a group
     * written by two requests (M8 §3.5.5), and every row has the same keys, so no column grouping (iOS `send(.insertMany)` for
     * `bill_settlements`, ServicesSharedBills.swift:1683-1685).
     */
    public suspend fun insertBillRowsTogether(
        table: String,
        rows: List<JsonObject>,
    ): HttpResponse = billRequest("/rest/v1/$table", "POST", JsonArray(rows), BillRows.INSERT_PREFER)

    /** One row inserted alone (a bill, a settlement), `ignore-duplicates`, `return=representation` (iOS `send(.insert)`, :1073-1076). */
    public suspend fun insertBillRow(
        table: String,
        row: JsonObject,
    ): HttpResponse = billRequest("/rest/v1/$table", "POST", row, BillRows.INSERT_PREFER)

    /** Only [fields] of the row [rowId] of [table] (`return=representation`: `[]` means RLS refused it; iOS `send(.patch)`, :1090-1094). */
    public suspend fun patchBillRow(
        table: String,
        rowId: String,
        fields: JsonObject,
        byGroup: Boolean = false,
    ): HttpResponse =
        // A payment's rows by their group, in one request (M8 §3.5.4: a payment is taken back whole; iOS `send(.patch)`, :1646-1652).
        billRequest("/rest/v1/$table?${if (byGroup) "group_id" else "id"}=eq.${rowId.lowercase()}", "PATCH", fields, BillRows.PATCH_PREFER)

    /**
     * `rpc/<name>` with [body] as the bill outbox sends one (no `Prefer`): the answer RPCs `clearlist_confirm_settlement` and
     * `clearlist_decline_settlement` (M8 §3.20), `clearlist_add_recurring_bill` (§3.18) and `clearlist_payment_links`. The
     * status and body come back whatever they are (iOS `request("/rest/v1/rpc/…")`).
     */
    public suspend fun billRpc(
        name: String,
        body: JsonObject,
    ): HttpResponse = billRequest("/rest/v1/rpc/$name", "POST", body)

    /**
     * Whether the server has M8's balances (M8 §8.1; iOS `balancesProbePath`): the same primary-key miss on `bill_recurrences`,
     * which stands for the whole of `20261107170000`.
     */
    public suspend fun probeBalances(): HttpResponse = billRequest(BALANCES_PROBE_PATH, "GET")

    // Payment links (holiday plan M8 §5; API_CONTRACT §1.8, §3.19)

    /** The signed-in user's own handles: `GET clearlist_profiles?id=eq.<me>&select=pay_monzo,pay_paypal,pay_revolut` (iOS `fetchPaymentHandles`). */
    public suspend fun fetchPaymentHandles(): HttpResponse {
        val me = auth.currentUserId?.lowercase() ?: throw SupabaseError.NotAuthenticated()
        return billRequest("/rest/v1/clearlist_profiles?id=eq.$me&select=pay_monzo,pay_paypal,pay_revolut", "GET")
    }

    /**
     * One of the signed-in user's own handles (`null` clears it): `PATCH clearlist_profiles?id=eq.<me>`, always the signed-in id,
     * `Prefer: return=representation` (an empty reply is a refusal; iOS `setPaymentHandle`).
     */
    public suspend fun setPaymentHandle(
        column: String,
        handle: String?,
    ): HttpResponse {
        val me = auth.currentUserId?.lowercase() ?: throw SupabaseError.NotAuthenticated()
        val body = buildJsonObject { put(column, handle?.let(::JsonPrimitive) ?: JsonNull) }
        return billRequest("/rest/v1/clearlist_profiles?id=eq.$me", "PATCH", body, BillRows.PATCH_PREFER)
    }

    /** The co-members' handles of a list's tree: `rpc/clearlist_payment_links {"p_list"}` (iOS `fetchPaymentLinks`). */
    public suspend fun fetchPaymentLinks(listId: UUID): HttpResponse =
        billRpc("clearlist_payment_links", buildJsonObject { put("p_list", Ids.wire(listId)) })

    /** An absolute claim on (`line_id`, `participant_id`), its stored row back (iOS `send(.claim)`, :1095-1098). */
    public suspend fun upsertBillClaim(claim: JsonObject): HttpResponse =
        billRequest("/rest/v1/bill_claims?${BillRows.CLAIM_CONFLICT}", "POST", claim, BillRows.CLAIM_PREFER)

    /**
     * Whether the server has bills (M7 §7.1; iOS `probeIfNeeded`, :1316-1334): a primary-key lookup that matches nothing
     * ([BILLS_PROBE_PATH]), so the probe costs one index probe whatever the account can see (the M7 backend review's S2:
     * `select=id&limit=1` made Postgres scan every bill through the RLS functions for someone who sees none). 200 means
     * the table is there.
     */
    public suspend fun probeBills(): HttpResponse = billRequest(BILLS_PROBE_PATH, "GET")

    /**
     * The extras probe (M9d §1.6.3; iOS `extrasProbePath`): the same primary-key miss on `bills`, asking for the column that stands
     * for the whole of `20261107200000_bill_extras`. 200 means grocery splits and "I didn't have any" are there; 400 `42703` means
     * a server without it.
     */
    public suspend fun probeExtras(): HttpResponse = billRequest(EXTRAS_PROBE_PATH, "GET")

    /**
     * Who added each of a shared list's items (grocery splits, M9d §1.6.4; iOS `itemAdders`): `list_items.user_id` by item id,
     * lowercase. `GET list_items?select=id,user_id&list_id=eq.<L>&id=in.(…)`, at most [ITEM_ADDERS_PER_REQUEST] ids a request, one
     * after another, [ITEM_ADDERS_TIMEOUT] each. An id missing from the reply has no server row (an item still waiting to upload).
     * Any failure throws, and the caller reads no adders for the whole split. Members already read these rows.
     */
    public suspend fun itemAdders(
        listId: UUID,
        itemIds: List<UUID>,
    ): Map<UUID, String> {
        val ids = itemIds.distinct().map(Ids::wire)
        val adders = LinkedHashMap<UUID, String>()
        for (batch in ids.chunked(ITEM_ADDERS_PER_REQUEST)) {
            val body =
                request(
                    "/rest/v1/list_items?select=id,user_id&list_id=eq.${Ids.wire(listId)}&id=in.(${batch.joinToString(",")})",
                    "GET",
                    timeout = ITEM_ADDERS_TIMEOUT,
                )
            val rows =
                try {
                    (Json.parseToJsonElement(body) as? JsonArray)?.map { it as? JsonObject ?: throw IllegalArgumentException("row") }
                } catch (e: IllegalArgumentException) {
                    throw SupabaseError.DecodingFailed(e.message ?: "list_items adders")
                } ?: throw SupabaseError.DecodingFailed("list_items adders")
            for (row in rows) {
                val item = Ids.parse(row.string("id")) ?: continue
                val user = Ids.parse(row.string("user_id")) ?: continue
                adders[item] = Ids.wire(user)
            }
        }
        return adders
    }

    /** A bill's places with their accounts, removed ones too: a duplicate member's remap (iOS `remapDuplicateMembers`, ServicesSharedBills.swift:1809-1813). */
    public suspend fun fetchBillParticipants(billId: String): HttpResponse =
        billRequest("/rest/v1/bill_participants?bill_id=eq.${billId.lowercase()}&select=id,user_id,deleted_at", "GET")

    /**
     * Every row of [table] matching [filter] (`list_id=eq.<L>&deleted_at=is.null`, …), in keyset pages of
     * [PagedPull.ITEM_PAGE_SIZE] ordered by id, claims by (`line_id`, `participant_id`) with an `or=` keyset (iOS
     * `fetchAll`, ServicesSharedBills.swift:2387-2417). Throws [SupabaseError.Http] for a page that isn't 2xx and
     * [SupabaseError.DecodingFailed] for one that isn't an array of rows or doesn't move on.
     */
    public suspend fun fetchBillRows(
        table: String,
        filter: String,
    ): List<JsonObject> {
        val isClaims = table == "bill_claims"
        val order = if (isClaims) "line_id.asc,participant_id.asc" else "id.asc"
        val pageSize = PagedPull.ITEM_PAGE_SIZE
        val rows = ArrayList<JsonObject>()
        var cursor: String? = null
        repeat(PagedPull.MAX_PAGES) {
            var path = "/rest/v1/$table?$filter&select=*&order=$order&limit=$pageSize"
            if (cursor != null) path += "&$cursor"
            val reply = billRequest(path, "GET")
            if (reply.status !in 200..299) throw SupabaseError.http(reply.status, reply.body)
            val page =
                try {
                    (Json.parseToJsonElement(reply.body) as? JsonArray)?.map { it as? JsonObject ?: throw IllegalArgumentException(table) }
                } catch (e: IllegalArgumentException) {
                    throw SupabaseError.DecodingFailed(e.message ?: "$table pull")
                } ?: throw SupabaseError.DecodingFailed("$table pull returned no rows")
            rows += page
            val last = page.lastOrNull()
            if (page.size < pageSize || last == null) return rows
            val next =
                if (isClaims) {
                    val line = Ids.parse(last.string("line_id"))?.let(Ids::wire)
                    val person = Ids.parse(last.string("participant_id"))?.let(Ids::wire)
                    if (line != null && person != null) "or=(line_id.gt.$line,and(line_id.eq.$line,participant_id.gt.$person))" else null
                } else {
                    Ids.parse(last.string("id"))?.let { "id=gt.${Ids.wire(it)}" }
                }
            if (next == null || next == cursor) throw SupabaseError.DecodingFailed("$table paging made no progress")
            cursor = next
        }
        throw SupabaseError.DecodingFailed("$table paging exceeded its pages")
    }

    // Plan votes (holiday plan M9.4, M9c §A4; API_CONTRACT §2.13, §3.21)

    /** Whether the server has votes: [VoteRows.PROBE_PATH], answered as the bills' probe is (iOS `probeIfNeeded`, ServicesSharedVotes.swift:351-368). */
    public suspend fun probeVotes(): HttpResponse = billRequest(VoteRows.PROBE_PATH, "GET")

    /**
     * This account's vote on a plan of [listId] (`clearlist_set_plan_vote`, [VoteRows.body]; no Prefer header: an RPC returns
     * its stored row as a JSON object), with its status and body whatever the status (iOS `send`, ServicesSharedVotes.swift:286-297).
     */
    public suspend fun setPlanVote(
        listId: UUID,
        itemId: UUID,
        voted: Boolean,
    ): HttpResponse = billRequest(VoteRows.RPC_PATH, "POST", VoteRows.body(listId, itemId, voted))

    /**
     * Every vote of [listIds], `voted = false` rows too, in keyset pages of [VoteRows.PAGE_SIZE] ordered by id
     * ([VoteRows.pullPath]; iOS `fetchAll`, ServicesSharedVotes.swift:463-481). Throws [SupabaseError.Http] for a page that isn't
     * 2xx and [SupabaseError.DecodingFailed] for one that isn't an array of rows or doesn't move on.
     */
    public suspend fun fetchVoteRows(listIds: List<UUID>): List<JsonObject> {
        val rows = ArrayList<JsonObject>()
        var cursor: String? = null
        repeat(PagedPull.MAX_PAGES) {
            val reply = billRequest(VoteRows.pullPath(listIds, cursor), "GET")
            if (reply.status !in 200..299) throw SupabaseError.http(reply.status, reply.body)
            val page =
                try {
                    (Json.parseToJsonElement(reply.body) as? JsonArray)?.map {
                        it as? JsonObject ?: throw IllegalArgumentException(VoteRows.TABLE)
                    }
                } catch (e: IllegalArgumentException) {
                    throw SupabaseError.DecodingFailed(e.message ?: "votes pull")
                } ?: throw SupabaseError.DecodingFailed("votes pull returned no rows")
            rows += page
            val last = page.lastOrNull()
            if (page.size < VoteRows.PAGE_SIZE || last == null) return rows
            val next = Ids.parse(last.string("id"))?.let(Ids::wire)
            if (next == null || next == cursor) throw SupabaseError.DecodingFailed("plan_votes paging made no progress")
            cursor = next
        }
        throw SupabaseError.DecodingFailed("plan_votes paging exceeded its pages")
    }

    /** One authenticated call, whatever its status. */
    private suspend fun send(
        path: String,
        method: String,
        body: JsonElement?,
        prefer: String?,
        timeout: Duration = HttpTransport.DEFAULT_TIMEOUT,
    ): HttpResponse {
        val lease = auth.accountLease
        auth.validate(lease)
        body?.let(::requireFinite)
        val token = auth.validToken()
        auth.validate(lease)
        return auth.send(SupabaseRequests.rest(config, path, method, token, body, prefer), timeout)
    }

    // Lists and items

    /**
     * Asks once whether the server has the columns of 20270101100000 ([UniversalColumns]): one row's `facts`. A server without
     * them refuses the column, and nothing is learned (iOS `probeUniversalColumns`).
     */
    public suspend fun probeUniversalColumns() {
        if (UniversalColumns.live) return
        try {
            get("/rest/v1/list_items?select=facts&limit=1", ListSerializer(JsonObject.serializer()))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        UniversalColumns.seen()
    }

    /** The list row, or null when this account can't read it (revoked). */
    public suspend fun fetchRemoteList(listId: UUID): RemoteList? =
        get("/rest/v1/grocery_lists?id=eq.${Ids.wire(listId)}&select=*", ListSerializer(RemoteList.serializer())).firstOrNull()

    /**
     * Items for a list, tombstones included, so a first pull drops local
     * copies of deleted items instead of re-uploading them. With [since], only
     * the delta. Every page is fetched before anything is returned.
     */
    public suspend fun fetchRemoteListItems(
        listId: UUID,
        since: Instant?,
    ): List<RemoteListItem> =
        PagedPull.collectPages(PagedPull.ITEM_PAGE_SIZE) { after ->
            var path =
                "/rest/v1/list_items?list_id=eq.${Ids.wire(listId)}&select=*&order=updated_at.asc,id.asc&limit=${PagedPull.ITEM_PAGE_SIZE}"
            if (since != null) path += "&updated_at=gt.${SupabaseTimestamp.format(since)}"
            if (after != null) path += "&or=" + (PagedPull.keysetFilter(after) ?: throw SupabaseError.DecodingFailed("bad page cursor"))
            get(path, ListSerializer(RemoteListItem.serializer()))
        }

    /**
     * Upserts list rows, parents before children across statements, then one statement per group of rows with the same
     * keys ([SupabaseRows.listBatches]; M5 §1.7): the tree guard reads a stop's parent as the earlier rows of the statement
     * left it, and one rejected row fails its group. PostgREST refuses an array whose objects have different keys (400
     * PGRST102), and full rows carry optional columns (`event_*`, the tree's; on items `assignee_*`, `due_at`, `link`) only
     * once set (ServicesSupabaseManager.swift:1715-1726). Upserts are idempotent (merge-duplicates): a group that fails
     * after an earlier one landed is retried as before. Nothing is sent for no rows.
     */
    public suspend fun upsertListRows(rows: List<JsonObject>) {
        for (group in SupabaseRows.listBatches(rows)) request("/rest/v1/grocery_lists", "POST", JsonArray(group), UPSERT)
    }

    /**
     * The personal backup's list rows. A server without the projects migration takes them without the project columns:
     * the device keeps those, and every other list still backs up (iOS `upsertBackupListRows`).
     */
    public suspend fun upsertBackupListRows(rows: List<JsonObject>) {
        try {
            upsertListRows(rows)
        } catch (e: SupabaseError.Http) {
            if (!e.isMissingProjectColumns) throw e
            upsertListRows(rows.map { row -> JsonObject(row.filterKeys { !it.startsWith("project_") }) })
        }
    }

    /** One of the project link RPCs ([ProjectWire]): any status comes back, so the caller reads the hint. */
    public suspend fun projectCall(
        path: String,
        body: JsonObject,
    ): HttpResponse = billRequest(path, "POST", body)

    /**
     * [upsertListRows] for a tree's uploads (M5 §4.6; iOS `upsertTreeListRows`, ServicesSupabaseManager.swift:1728-1743),
     * returning the stored rows (`return=representation`, `select=*`): an upsert that meets a tombstone "succeeds"
     * (merge-duplicates keeps `deleted_at`), and only the reply shows it.
     */
    public suspend fun upsertTreeListRows(rows: List<JsonObject>): List<RemoteList> =
        SupabaseRows.listBatches(rows).flatMap { group ->
            decode(request("/rest/v1/grocery_lists?select=*", "POST", JsonArray(group), UPSERT_REPRESENTATION), LIST_ROWS)
        }

    /**
     * A trip's tree below its root (M5 §4.9; iOS `fetchTree`, ServicesSupabaseManager.swift:1039-1048): every live row, plus
     * the tombstones of [knownIds] (the tree's lists on this device; deleted stops pile up without bound, so never all of
     * them), one page ([treePath]). `complete` is false for a full page, whose absences prove nothing.
     */
    public suspend fun fetchTree(
        rootId: UUID,
        knownIds: List<UUID>,
    ): TreeRows {
        val rows = get(treePath(rootId, knownIds), LIST_ROWS)
        return TreeRows(rows, isCompletePull(rows.size))
    }

    /**
     * A group's lists (docs/groups/DESIGN.md §4 §5.23): every live list with `group_id` = [groupId], plus the tombstones of
     * [knownIds], one page ([groupPath]).
     */
    public suspend fun fetchGroupLists(
        groupId: UUID,
        knownIds: List<UUID>,
    ): TreeRows {
        val rows = get(groupPath(groupId, knownIds), LIST_ROWS)
        return TreeRows(rows, isCompletePull(rows.size))
    }

    /**
     * The rows of [ids], live or tombstoned, wherever they live (an upload's check, M5 §4.6; iOS `fetchListRows`,
     * ServicesSupabaseManager.swift:1050-1057). The owner reads all of their own rows; ids the caller can't read are absent.
     */
    public suspend fun fetchListRows(ids: List<UUID>): List<RemoteList> {
        val list = ids.map(Ids::wire).toSortedSet()
        if (list.isEmpty()) return emptyList()
        return get("/rest/v1/grocery_lists?id=in.(${list.joinToString(",")})&select=*", LIST_ROWS)
    }

    /**
     * Soft-deletes one list row only (M5 §4.9; iOS `softDeleteListOnly`, ServicesSupabaseManager.swift:1032-1037): a stop,
     * whose sub-stops and plans the server deletes (`grocery_lists_tree_delete`). [deletedAt] is the queued instant, so a
     * retry sends the same one. Any 2xx is done (a row already gone matches nothing and still answers 204).
     */
    public suspend fun softDeleteListOnly(
        listId: String,
        deletedAt: String,
    ) {
        request("/rest/v1/grocery_lists?id=eq.${listId.lowercase()}", "PATCH", buildJsonObject { put("deleted_at", deletedAt) }, MINIMAL)
    }

    /** `clearlist_backup_prune` (API_CONTRACT 8.1): any status comes back, so the caller reads the code. */
    public suspend fun backupPrune(
        lists: List<JsonObject>,
        forget: List<String>,
    ): HttpResponse =
        billRequest(
            "/rest/v1/rpc/clearlist_backup_prune",
            "POST",
            JsonObject(mapOf("p_lists" to JsonArray(lists), "p_forget" to JsonArray(forget.map(::JsonPrimitive)))),
        )

    /** Upserts item rows, one statement per group of rows with the same keys, as [upsertListRows]. */
    public suspend fun upsertListItemRows(rows: List<JsonObject>) {
        for (group in SupabaseRows.columnGroups(rows)) request("/rest/v1/list_items", "POST", JsonArray(group), UPSERT)
    }

    /** Updates only the given columns of a live item. False when no live row matched (never uploaded, or deleted). */
    public suspend fun patchListItemRow(
        itemId: UUID,
        fields: JsonObject,
    ): Boolean =
        matchedAny(request("/rest/v1/list_items?id=eq.${Ids.wire(itemId)}&deleted_at=is.null&select=id", "PATCH", fields, REPRESENTATION))

    /**
     * Shared metadata; never `user_id`, pin, archive or `deleted_at`. No matching row means it's no longer editable. A patch
     * with structure columns (M5 §4.6) asks for the stored shape back and returns it: the server may have corrected the
     * root, kept a trip's layout, or kept the old shape for a non-owner. Null for a patch without them (iOS
     * `patchListMetadataRow`, ServicesSupabaseManager.swift:1688-1703).
     */
    public suspend fun patchListMetadataRow(
        listId: UUID,
        fields: JsonObject,
    ): RemoteListShape? {
        val hasStructure = fields.keys.any { it in SyncedListMetadata.STRUCTURE_COLUMN_NAMES }
        val select = if (hasStructure) RemoteListShape.SELECT else "id"
        val reply =
            request("/rest/v1/grocery_lists?id=eq.${Ids.wire(listId)}&deleted_at=is.null&select=$select", "PATCH", fields, REPRESENTATION)
        if (!matchedAny(reply)) throw SupabaseError.Http(403, "This shared list is no longer editable.")
        if (!hasStructure) return null
        return decode(reply, ListSerializer(RemoteListShape.serializer())).firstOrNull()
    }

    /**
     * Soft-deletes an item so other members get a tombstone. False when no
     * row changed: the item never reached the server, or this account can no
     * longer edit the list; the caller must not treat that as done.
     */
    public suspend fun softDeleteListItem(itemId: UUID): Boolean =
        matchedAny(request("/rest/v1/list_items?id=eq.${Ids.wire(itemId)}&select=id", "PATCH", deletedNow(), REPRESENTATION))

    /**
     * A removal as new apps ask it: `PATCH list_items?id=eq.{id}&select=id,deleted_at`. A row back with `deleted_at` null means the
     * server accepted the request but did not apply it (the removal rule or the List Rules, docs/groups/DESIGN.md D22, §5.7); no
     * row back means nothing matched, as for [softDeleteListItem].
     */
    public suspend fun removeListItem(itemId: UUID): ItemRemoval {
        val rows =
            decode(
                request("/rest/v1/list_items?id=eq.${Ids.wire(itemId)}&select=id,deleted_at", "PATCH", deletedNow(), REPRESENTATION),
                ListSerializer(DeletedAt.serializer()),
            )
        val row = rows.firstOrNull() ?: return ItemRemoval.NO_ROW
        return if (row.deletedAt == null) ItemRemoval.REFUSED else ItemRemoval.REMOVED
    }

    /**
     * A tick as new apps ask it: `select=id,is_checked,tick_pending_by,crossed_out_at` (§5.3). Null when no live row matched.
     * The stored state is what counts: pending is `tick_pending_by` = me with `is_checked` false.
     */
    public suspend fun patchListItemRowStored(
        itemId: UUID,
        fields: JsonObject,
    ): StoredTick? =
        decode(
            request(
                "/rest/v1/list_items?id=eq.${Ids.wire(itemId)}&deleted_at=is.null&select=id,is_checked,tick_pending_by,crossed_out_at",
                "PATCH",
                fields,
                REPRESENTATION,
            ),
            ListSerializer(StoredTick.serializer()),
        ).firstOrNull()

    /** Whether a live row is readable: null when none is (never uploaded, or access lost). */
    public suspend fun fetchRemoteItemIsLive(itemId: UUID): Boolean? =
        get("/rest/v1/list_items?id=eq.${Ids.wire(itemId)}&select=deleted_at", ListSerializer(DeletedAt.serializer()))
            .firstOrNull()
            ?.let { it.deletedAt == null }

    /** The owner deletes a list after sharing: the row and its live items. */
    public suspend fun softDeleteList(listId: UUID) {
        val body = deletedNow()
        request("/rest/v1/grocery_lists?id=eq.${Ids.wire(listId)}", "PATCH", body, MINIMAL)
        request("/rest/v1/list_items?list_id=eq.${Ids.wire(listId)}&deleted_at=is.null", "PATCH", body, MINIMAL)
    }

    // Membership

    /**
     * Inserts the owner's own `list_shares` row, which invites need. Any
     * ON CONFLICT form fails RLS until the row exists, so it's a plain insert
     * where 409 means "already there", then the name is refreshed.
     */
    public suspend fun bootstrapOwnerMembership(
        listId: UUID,
        displayName: String?,
    ) {
        val me = myUserId()
        val name = displayName?.takeIf { it.isNotEmpty() }?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) }
        val body =
            buildJsonObject {
                put("list_id", Ids.wire(listId))
                put("user_id", me)
                put("role", "owner")
                if (name != null) put("display_name", name)
            }
        try {
            request("/rest/v1/list_shares", "POST", body, MINIMAL)
        } catch (e: SupabaseError.Http) {
            if (e.status != 409) throw e
        }
        if (name != null) {
            request(memberPath(listId, me), "PATCH", buildJsonObject { put("display_name", name) }, MINIMAL)
        }
    }

    /** Memberships of the signed-in user, to import lists shared with them or made elsewhere. */
    public suspend fun fetchMyShares(): List<ListShareMember> =
        get("/rest/v1/list_shares?user_id=eq.${myUserId()}&select=*", ListSerializer(ListShareMember.serializer()))

    public suspend fun fetchListMembers(listId: UUID): List<ListShareMember> =
        get(
            "/rest/v1/list_shares?list_id=eq.${Ids.wire(listId)}&order=joined_at.asc&select=*",
            ListSerializer(ListShareMember.serializer()),
        )

    /** Owner only; no Prefer header. */
    public suspend fun updateMemberRole(
        listId: UUID,
        userId: String,
        role: String,
    ) {
        request(memberPath(listId, userId.lowercase()), "PATCH", buildJsonObject { put("role", role) })
    }

    public suspend fun removeMember(
        listId: UUID,
        userId: String,
    ) {
        request(memberPath(listId, userId.lowercase()), "DELETE")
    }

    /** Logs `left` first: once the row is gone, RLS no longer allows the activity insert. */
    public suspend fun leaveSharedList(
        listId: UUID,
        displayName: String? = null,
    ) {
        val me = myUserId()
        logActivity(listId, ActivityAction.LEFT, displayName)
        request(memberPath(listId, me), "DELETE")
    }

    /**
     * The owner stops sharing: invites first, then every membership. If the
     * invite delete fails nothing else is touched, since a surviving link
     * could let its holder re-join.
     */
    public suspend fun unshareList(listId: UUID) {
        request("/rest/v1/share_invites?list_id=eq.${Ids.wire(listId)}", "DELETE")
        request("/rest/v1/list_shares?list_id=eq.${Ids.wire(listId)}", "DELETE")
    }

    // Invites

    /** Active (unused, unrevoked, unexpired) invites. Owner only by RLS. */
    public suspend fun fetchShareInvites(listId: UUID): List<ShareInvite> {
        val now = SupabaseTimestamp.format(clock())
        return get(
            "/rest/v1/share_invites?list_id=eq.${Ids.wire(listId)}&used_by=is.null&revoked_at=is.null&expires_at=gt.$now" +
                "&order=created_at.desc&select=*",
            ListSerializer(ShareInvite.serializer()),
        )
    }

    /** Every link of these lists that ran out after [since] or is still to, used and revoked too. Owner only by RLS. */
    public suspend fun fetchShareInviteStates(
        listIds: List<UUID>,
        since: Instant,
    ): List<ShareInviteState> =
        get(
            "/rest/v1/share_invites?list_id=in.(${listIds.joinToString(",") { Ids.wire(it) }})" +
                "&expires_at=gt.${SupabaseTimestamp.format(since)}" +
                "&select=id,list_id,created_at,expires_at,used_by,revoked_at,use_count,max_uses",
            ListSerializer(ShareInviteState.serializer()),
        )

    /**
     * A single-use invite for a list the caller owns. The raw token is kept on
     * this device; the server stores only its hash and sets its own 7-day
     * expiry (the one sent covers older servers that default to 48 hours).
     */
    public suspend fun createShareInvite(
        listId: UUID,
        role: InviteRole,
    ): ShareInvite {
        val me = myUserId()
        val token = newInviteToken()
        val body =
            buildJsonObject {
                put("list_id", Ids.wire(listId))
                put("invited_by", me)
                put("role", role.raw)
                put("token", token)
                put("expires_at", SupabaseTimestamp.format(clock().plusSeconds(INVITE_LIFETIME_SECONDS)))
            }
        val reply = request("/rest/v1/share_invites", "POST", body, REPRESENTATION)
        val invite =
            runCatching { SyncJson.decodeFromString(ListSerializer(ShareInvite.serializer()), reply).firstOrNull() }.getOrNull()
                ?: throw SupabaseError.DecodingFailed("share_invites insert returned no row")
        inviteTokens.save(token, invite.id)
        return invite
    }

    /** The link to share for an invite, when this device created it. */
    public fun joinLink(invite: ShareInvite): String? = inviteTokens.token(invite.id)?.let(ShareLinks::listInvite)

    public suspend fun revokeShareInvite(inviteId: String) {
        request("/rest/v1/share_invites?id=eq.${inviteId.lowercase()}", "PATCH", buildJsonObject { put("revoked_at", nowStamp()) }, MINIMAL)
        inviteTokens.remove(inviteId)
    }

    // Activity

    /** Appends a feed entry. Best effort: failures are ignored. The server overwrites `user_name`. */
    public suspend fun logActivity(
        listId: UUID,
        action: ActivityAction,
        displayName: String?,
        itemName: String? = null,
        itemEmoji: String? = null,
        targetName: String? = null,
        itemCount: Int? = null,
    ) {
        val me = auth.currentUserId?.lowercase() ?: return
        val body =
            buildJsonObject {
                put("list_id", Ids.wire(listId))
                put("user_id", me)
                put("user_name", ServerBounds.text(displayName ?: "Someone", ServerBounds.DISPLAY_NAME_LENGTH))
                put("action", action.raw)
                if (itemName != null) put("item_name", ServerBounds.text(itemName, ServerBounds.NAME_LENGTH))
                if (itemEmoji != null) put("item_emoji", itemEmoji)
                if (targetName != null) put("target_name", ServerBounds.text(targetName, ServerBounds.DISPLAY_NAME_LENGTH))
                if (itemCount != null) put("item_count", itemCount.coerceIn(1, 100_000))
            }
        bestEffort { request("/rest/v1/list_activity", "POST", body, MINIMAL) }
    }

    public suspend fun fetchActivity(
        listId: UUID,
        limit: Int = 50,
    ): List<ListActivityRow> =
        get(
            "/rest/v1/list_activity?list_id=eq.${Ids.wire(listId)}&order=created_at.desc&limit=$limit&select=*",
            ListSerializer(ListActivityRow.serializer()),
        )

    /** One feed for a whole trip (M5 §4.9; iOS `fetchActivity(listIDs:)`, ServicesSupabaseManager.swift:1567-1575): every list of the tree, newest first. */
    public suspend fun fetchActivity(
        listIds: List<UUID>,
        limit: Int = 50,
    ): List<ListActivityRow> =
        get(
            "/rest/v1/list_activity?list_id=in.(${listIds.map(Ids::wire).sorted().joinToString(",")})" +
                "&order=created_at.desc&limit=$limit&select=*",
            ListSerializer(ListActivityRow.serializer()),
        )

    // Events

    /** Replies to a list's event: lowercase user id → `going`, `maybe` or `not_going`. The first row per user wins. */
    public suspend fun fetchRsvps(listId: UUID): Map<String, String> {
        val rows = get("/rest/v1/list_rsvps?list_id=eq.${Ids.wire(listId)}&select=user_id,status", ListSerializer(Rsvp.serializer()))
        return buildMap { rows.forEach { putIfAbsent(it.userId.lowercase(), it.status) } }
    }

    // Profile

    /** The profile's display name, null when it has none. Throws when it couldn't be read, so "no name" is never guessed. */
    public suspend fun fetchMyDisplayName(): String? {
        val rows = get("/rest/v1/clearlist_profiles?id=eq.${myUserId()}&select=display_name", ListSerializer(ProfileName.serializer()))
        return rows.firstOrNull()?.displayName?.takeIf { it.isNotBlank() }
    }

    /** Sets the name on the profile and every membership row (`set_display_name`). */
    public suspend fun setDisplayName(name: String): String {
        val trimmed = DisplayNames.validated(name)
        try {
            request("/rest/v1/rpc/set_display_name", "POST", buildJsonObject { put("p_name", trimmed) })
        } catch (e: SupabaseError.Http) {
            if (e.serverMessage.contains("INVALID_NAME")) throw SupabaseError.InvalidInput(DisplayNames.RULE)
            throw e
        }
        return trimmed
    }

    // Recipes

    /** Counts an import. Errors are ignored: the import itself already succeeded. */
    public suspend fun recordRecipeImport(
        recipeId: String,
        listId: UUID?,
    ) {
        val me = auth.currentUserId ?: return
        val body =
            buildJsonObject {
                put("recipe_id", recipeId)
                put("user_id", me.lowercase())
                if (listId != null) put("list_id", Ids.wire(listId))
            }
        bestEffort { request("/rest/v1/recipe_imports", "POST", body, MINIMAL) }
    }

    // Helpers

    private fun myUserId(): String = auth.currentUserId?.lowercase() ?: throw SupabaseError.NotAuthenticated()

    private fun memberPath(
        listId: UUID,
        userId: String,
    ) = "/rest/v1/list_shares?list_id=eq.${Ids.wire(listId)}&user_id=eq.$userId"

    private fun nowStamp() = SupabaseTimestamp.format(clock())

    private fun deletedNow() = buildJsonObject { put("deleted_at", nowStamp()) }

    private inline fun bestEffort(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The feed and counters are best effort.
        }
    }

    @Serializable
    private data class DeletedAt(
        @SerialName("deleted_at") val deletedAt: String? = null,
    )

    @Serializable
    private data class Rsvp(
        @SerialName("user_id") val userId: String,
        val status: String,
    )

    @Serializable
    private data class ProfileName(
        @SerialName("display_name") val displayName: String? = null,
    )

    public companion object {
        public const val UPSERT: String = "resolution=merge-duplicates,return=minimal"
        public const val UPSERT_REPRESENTATION: String = "resolution=merge-duplicates,return=representation"
        private val LIST_ROWS = ListSerializer(RemoteList.serializer())

        /** A tree pull's page: a tree holds at most 50 live lists, and only the tombstones of lists this device has are asked for. */
        public const val TREE_PAGE_LIMIT: Int = 2 * TripLayout.MAX_LISTS

        /**
         * `fetchTree`'s request (iOS `TripTreeSync.treePath`, ServicesTripTreeSync.swift:303-311): the live rows below
         * [rootId], plus the tombstones of [knownIds] (lowercase, sorted, the root left out), ordered by id, one page.
         */
        public fun treePath(
            rootId: UUID,
            knownIds: List<UUID>,
        ): String {
            val root = Ids.wire(rootId)
            val known = (knownIds.map(Ids::wire).toSortedSet() - root)
            val rows = if (known.isEmpty()) "deleted_at=is.null" else "or=(deleted_at.is.null,id.in.(${known.joinToString(",")}))"
            return "/rest/v1/grocery_lists?root_list_id=eq.$root&$rows&select=*&order=id.asc&limit=$TREE_PAGE_LIMIT"
        }

        /** [fetchGroupLists]' request: the rules of [treePath] with `group_id` for `root_list_id` (§5.23). */
        public fun groupPath(
            groupId: UUID,
            knownIds: List<UUID>,
        ): String {
            val group = Ids.wire(groupId)
            val known = (knownIds.map(Ids::wire).toSortedSet() - group)
            val rows = if (known.isEmpty()) "deleted_at=is.null" else "or=(deleted_at.is.null,id.in.(${known.joinToString(",")}))"
            return "/rest/v1/grocery_lists?group_id=eq.$group&$rows&select=*&order=id.asc&limit=$TREE_PAGE_LIMIT"
        }

        /** Whether a pull's rows are the whole answer: a full page may have cut some off (iOS `isCompletePull`, :301-303). */
        public fun isCompletePull(rowCount: Int): Boolean = rowCount < TREE_PAGE_LIMIT

        /** The bills availability probe: an id no bill has (M7 §7.1, review S2). */
        public const val BILLS_PROBE_PATH: String = "/rest/v1/bills?select=id&id=eq.00000000-0000-0000-0000-000000000000"

        /** The balances availability probe (M8 §8.1): an id no template has. */
        public const val BALANCES_PROBE_PATH: String =
            "/rest/v1/bill_recurrences?select=id&id=eq.00000000-0000-0000-0000-000000000000"

        /** The extras probe (M9d §1.6.3): the same primary-key miss, naming the column `20261107200000` adds. */
        public const val EXTRAS_PROBE_PATH: String = "/rest/v1/bills?select=receipt_id&id=eq.00000000-0000-0000-0000-000000000000"

        /** The ids one [itemAdders] request asks about. */
        public const val ITEM_ADDERS_PER_REQUEST: Int = 50

        /** iOS `sharingRequest(…, timeout: 10)`. */
        public val ITEM_ADDERS_TIMEOUT: Duration = 10.seconds

        public const val REPRESENTATION: String = "return=representation"
        public const val MINIMAL: String = "return=minimal"
        private const val INVITE_LIFETIME_SECONDS = 7L * 24 * 3600
        private val random = SecureRandom()
        private val NON_FINITE = setOf("NaN", "Infinity", "-Infinity")

        /** 128 bits from the CSPRNG as 32 lowercase hex characters, so the server never uses its own default. */
        internal fun newInviteToken(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        /** [body] decoded, or [SupabaseError.DecodingFailed] (also SupabaseRpc's). */
        internal fun <T> decode(
            body: String,
            decoder: DeserializationStrategy<T>,
        ): T =
            try {
                SyncJson.decodeFromString(decoder, body)
            } catch (e: IllegalArgumentException) {
                throw SupabaseError.DecodingFailed(e.message ?: "unexpected response")
            }

        /** A `return=representation` reply names at least one row. Anything unreadable counts as none. */
        private fun matchedAny(body: String): Boolean =
            try {
                (Json.parseToJsonElement(body) as? JsonArray)?.isNotEmpty() == true
            } catch (_: IllegalArgumentException) {
                false
            }

        /** NaN and infinity would encode as invalid JSON: refuse before sending (iOS `jsonBody`). */
        internal fun requireFinite(element: JsonElement) {
            when (element) {
                is JsonObject -> element.values.forEach(::requireFinite)
                is JsonArray -> element.forEach(::requireFinite)
                JsonNull -> Unit
                is JsonPrimitive ->
                    if (!element.isString && element.content in NON_FINITE) throw SupabaseError.EncodingFailed()
            }
        }
    }
}

/** A tree pull's rows, and whether they're the whole answer (`fetchTree`). */
public data class TreeRows(
    val rows: List<RemoteList>,
    val complete: Boolean,
)

/** How the server answered a removal asked back with `select=id,deleted_at` (docs/groups/DESIGN.md §5.7). */
public enum class ItemRemoval {
    /** The tombstone was stored. */
    REMOVED,

    /** The request was accepted but the removal wasn't applied: the row is still live. Restore the item locally. */
    REFUSED,

    /** No row matched: never uploaded, or access lost. */
    NO_ROW,
}

/** The stored state of an item after a tick PATCH (docs/groups/DESIGN.md §5.3). */
@Serializable
public data class StoredTick(
    val id: String,
    @SerialName("is_checked") val isChecked: Boolean = false,
    @SerialName("tick_pending_by") val tickPendingBy: String? = null,
    @SerialName("crossed_out_at") val crossedOutAt: String? = null,
)
