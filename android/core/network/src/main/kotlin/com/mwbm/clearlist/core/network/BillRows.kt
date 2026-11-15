package com.mwbm.clearlist.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Shared-list bills' rows as the apps write them (holiday plan M7 §7.2; API_CONTRACT §2.11, §5.20): iOS builds them in
 * `BillWire` (ServicesSharedBills.swift:364-400) as dictionaries; here they're `@Serializable`, snake_case, and encoded
 * without nulls, so an optional column (a bill's `merchant`, `bill_date`, `receipt_total_minor`; a line's
 * `unit_price_minor`; a participant's `user_id` or `name`) is left out until it's set. Never a server-owned column:
 * `created_by`, `created_at`, `updated_at`, `last_modified_by`, `closed_at`, `closed_by`, `notified_at`, `kind`, the
 * children's `list_id`, `bill_id` on claims, nor a bill's payer at insert (it's PATCHed after its participant).
 * Every id is lowercase.
 */
public object BillRows {
    /** The five tables, in the order the pull, the cache and the bindings list them (iOS `BillTables.names`, :95). */
    public val TABLES: List<String> = listOf("bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements")

    /** M8's templates (iOS `BillTables.recurrences`): held and cached with the bills, bound and pulled only once the balances probe says yes. */
    public const val RECURRENCES: String = "bill_recurrences"

    /** Every table a bill outbox op may name (iOS `BillTables.allNames`). */
    public val ALL_TABLES: List<String> = TABLES + RECURRENCES

    // Every write asks for the stored row back (`return=representation`), so the device holds the server's stamp of what it
    // wrote (its `updated_at`, the echo rule; SYNC_SPEC §12.6; iOS `send`, ServicesSharedBills.swift:1067-1105). The
    // member-read policy lets every writer read it: each write needs a role on the list.

    /** Inserts are idempotent and never overwrite: a retry after a lost reply does nothing, and returns no row for it. */
    public const val INSERT_PREFER: String = "resolution=ignore-duplicates,return=representation"

    /** A claim is an absolute upsert keyed on (`line_id`, `participant_id`). */
    public const val CLAIM_PREFER: String = "resolution=merge-duplicates,return=representation"
    public const val CLAIM_CONFLICT: String = "on_conflict=line_id,participant_id"

    /** Edits, the payer, close/reopen and tombstones: an empty array back means RLS refused the row. */
    public const val PATCH_PREFER: String = "return=representation"

    private val json =
        Json {
            explicitNulls = false
            encodeDefaults = true
        }

    public fun encode(row: BillInsertRow): JsonObject = json.encodeToJsonElement(BillInsertRow.serializer(), row).jsonObject

    public fun encode(row: BillParticipantInsertRow): JsonObject =
        json.encodeToJsonElement(BillParticipantInsertRow.serializer(), row).jsonObject

    public fun encode(row: BillLineInsertRow): JsonObject = json.encodeToJsonElement(BillLineInsertRow.serializer(), row).jsonObject

    public fun encode(row: BillClaimRow): JsonObject = json.encodeToJsonElement(BillClaimRow.serializer(), row).jsonObject

    public fun encode(row: BillSettlementInsertRow): JsonObject =
        json.encodeToJsonElement(BillSettlementInsertRow.serializer(), row).jsonObject

    /**
     * A row of a payment's group (M8 §8.4; iOS `record`, ServicesSharedBills.swift:489-499): every row of the group's one
     * POST has the same keys, so all four party columns are sent, `null` where unset (PostgREST refuses an array whose
     * objects differ, API_CONTRACT §10.15), with the group id and, for a converted settle-up, the paid fields all together.
     */
    public fun encode(row: BillSettlementGroupRow): JsonObject =
        buildJsonObject {
            put("id", row.id)
            put("list_id", row.listId)
            put("amount_minor", row.amountMinor)
            put("currency", row.currency)
            put("settled_at", row.settledAt)
            put("group_id", row.groupId)
            put("from_user_id", row.fromUserId)
            put("from_guest", row.fromGuest)
            put("to_user_id", row.toUserId)
            put("to_guest", row.toGuest)
            if (row.paidMinor != null && row.paidCurrency != null && row.fxDate != null) {
                put("paid_minor", row.paidMinor)
                put("paid_currency", row.paidCurrency)
                put("fx_date", row.fxDate)
            }
        }

    public fun encode(row: BillRecurrenceInsertRow): JsonObject =
        json.encodeToJsonElement(BillRecurrenceInsertRow.serializer(), row).jsonObject
}

/**
 * A new bill (`POST /rest/v1/bills`, [BillRows.INSERT_PREFER]): the required columns, plus [merchant], [billDate]
 * (`"yyyy-MM-dd"`), [receiptTotalMinor] and a grocery split's [receiptId] only when set (iOS `BillWire.billInsert`, ServicesSharedBills.swift:366-381).
 */
@Serializable
public data class BillInsertRow(
    val id: String,
    @SerialName("list_id") val listId: String,
    val source: String,
    val mode: String,
    val currency: String,
    @SerialName("service_minor") val serviceMinor: Long,
    @SerialName("service_split") val serviceSplit: String,
    @SerialName("tip_minor") val tipMinor: Long,
    @SerialName("tip_split") val tipSplit: String,
    @SerialName("tax_minor") val taxMinor: Long,
    @SerialName("tax_split") val taxSplit: String,
    @SerialName("discount_minor") val discountMinor: Long,
    @SerialName("discount_split") val discountSplit: String,
    val status: String,
    val merchant: String? = null,
    @SerialName("bill_date") val billDate: String? = null,
    @SerialName("receipt_total_minor") val receiptTotalMinor: Long? = null,
    /** A grocery split's receipt (M9.9 §1.5): fixed by the insert, so no PATCH or later row carries it (iOS `billInsert`). */
    @SerialName("receipt_id") val receiptId: String? = null,
)

/**
 * A place on a bill: a member is `{id, bill_id, user_id, position}` (the server names them from their profile), a guest
 * `{id, bill_id, name, position}` (iOS `participantInsert`, :383-388). Never `list_id` or `kind`.
 */
@Serializable
public data class BillParticipantInsertRow(
    val id: String,
    @SerialName("bill_id") val billId: String,
    @SerialName("user_id") val userId: String? = null,
    val name: String? = null,
    val position: Int,
)

/** `{id, bill_id, name, quantity, total_minor, position}`, plus `unit_price_minor` when set (iOS `lineInsert`, :390-395). */
@Serializable
public data class BillLineInsertRow(
    val id: String,
    @SerialName("bill_id") val billId: String,
    val name: String,
    val quantity: Long,
    @SerialName("total_minor") val totalMinor: Long,
    val position: Int,
    @SerialName("unit_price_minor") val unitPriceMinor: Long? = null,
)

/**
 * A claim (`POST /rest/v1/bill_claims?on_conflict=line_id,participant_id`, [BillRows.CLAIM_PREFER]): exactly
 * `{line_id, participant_id, parts}`, absolute, never negative; `parts: 0` unclaims (iOS `claimBody`, :397-400).
 */
@Serializable
public data class BillClaimRow(
    @SerialName("line_id") val lineId: String,
    @SerialName("participant_id") val participantId: String,
    val parts: Long,
)

/**
 * Who paid whom on a list (`POST /rest/v1/bill_settlements`; M8 builds the UI): `{id, list_id, amount_minor, currency}`
 * plus one party column of each side, and `bill_id` and `settled_at` only when set (iOS `record(_:listID:)`, ServicesSharedBills.swift:1123).
 */
@Serializable
public data class BillSettlementInsertRow(
    val id: String,
    @SerialName("list_id") val listId: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    @SerialName("from_user_id") val fromUserId: String? = null,
    @SerialName("from_guest") val fromGuest: String? = null,
    @SerialName("to_user_id") val toUserId: String? = null,
    @SerialName("to_guest") val toGuest: String? = null,
    @SerialName("bill_id") val billId: String? = null,
    @SerialName("settled_at") val settledAt: String? = null,
)

/**
 * A row of a payment's group ([BillRows.encode]): the paid fields only for a converted settle-up, all three together. A single
 * payment is a [BillSettlementInsertRow] (no group, nothing unset).
 */
public data class BillSettlementGroupRow(
    val id: String,
    val listId: String,
    val amountMinor: Long,
    val currency: String,
    val settledAt: String,
    val groupId: String,
    val fromUserId: String? = null,
    val fromGuest: String? = null,
    val toUserId: String? = null,
    val toGuest: String? = null,
    val paidMinor: Long? = null,
    val paidCurrency: String? = null,
    val fxDate: String? = null,
)

/** One share of a template: a member `{user_id, weight, parts}` or a guest `{name, weight, parts}` (iOS `recurrenceColumns`, :583-593). */
@Serializable
public data class BillRecurrenceShareRow(
    @SerialName("user_id") val userId: String? = null,
    val name: String? = null,
    val weight: Long,
    val parts: Long,
)

/**
 * A new template (`POST /rest/v1/bill_recurrences`, [BillRows.INSERT_PREFER]; API_CONTRACT §2.12): never `created_by`,
 * `next_index`, `next_due` or `last_bill_id`; the payer is one column ([payerUserId] or [payerGuest]) or none while paused.
 */
@Serializable
public data class BillRecurrenceInsertRow(
    val id: String,
    @SerialName("list_id") val listId: String,
    val name: String,
    val currency: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val repeats: String,
    @SerialName("anchor_date") val anchorDate: String,
    val shares: List<BillRecurrenceShareRow>,
    val paused: Boolean,
    @SerialName("payer_user_id") val payerUserId: String? = null,
    @SerialName("payer_guest") val payerGuest: String? = null,
)
