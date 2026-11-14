package com.mwbm.clearlist.core.network

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Shared bills' rows as API_CONTRACT §5.20 writes them (holiday plan M7 §7.2, §8.3; iOS `BillWire`,
 * ServicesSharedBills.swift:249-282): exactly the contract's keys, optional columns only once set, never a server-owned
 * column, every id lowercase.
 */
class BillRowsTest {
    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun `rows encode as the contract says`() {
        val bill = "0e8d2c4a-0000-4000-8000-0000000000b1"
        val list = "0e8d2c4a-0000-4000-8000-0000000000a1"
        val insert =
            BillInsertRow(
                id = bill,
                listId = list,
                source = "scan",
                mode = "one_paid",
                currency = "GBP",
                serviceMinor = 1230,
                serviceSplit = "pro_rata",
                tipMinor = 0,
                tipSplit = "pro_rata",
                taxMinor = 0,
                taxSplit = "equal",
                discountMinor = 0,
                discountSplit = "pro_rata",
                status = "open",
            )
        // Merchant, date and the printed total stay out until they're set; never the payer.
        assertEquals(
            json(
                """{"id":"$bill","list_id":"$list","source":"scan","mode":"one_paid","currency":"GBP","service_minor":1230,
                "service_split":"pro_rata","tip_minor":0,"tip_split":"pro_rata","tax_minor":0,"tax_split":"equal",
                "discount_minor":0,"discount_split":"pro_rata","status":"open"}""",
            ),
            BillRows.encode(insert),
        )
        assertEquals(
            json(
                """{"id":"$bill","list_id":"$list","source":"scan","mode":"one_paid","currency":"GBP","service_minor":1230,
                "service_split":"pro_rata","tip_minor":0,"tip_split":"pro_rata","tax_minor":0,"tax_split":"equal",
                "discount_minor":0,"discount_split":"pro_rata","status":"open","merchant":"Dishoom","bill_date":"2026-11-07",
                "receipt_total_minor":11070}""",
            ),
            BillRows.encode(insert.copy(merchant = "Dishoom", billDate = "2026-11-07", receiptTotalMinor = 11070)),
        )
        // A grocery split's receipt (M9d) goes out only when set.
        assertEquals(
            json(
                """{"id":"$bill","list_id":"$list","source":"scan","mode":"one_paid","currency":"GBP","service_minor":1230,
                "service_split":"pro_rata","tip_minor":0,"tip_split":"pro_rata","tax_minor":0,"tax_split":"equal",
                "discount_minor":0,"discount_split":"pro_rata","status":"open","receipt_id":"0e8d2c4a-0000-4000-8000-0000000000f1"}""",
            ),
            BillRows.encode(insert.copy(receiptId = "0e8d2c4a-0000-4000-8000-0000000000f1")),
        )

        // A member names no one (the server stamps the profile's name); a guest has no account.
        val place = "0e8d2c4a-0000-4000-8000-0000000000c1"
        assertEquals(
            json("""{"id":"$place","bill_id":"$bill","user_id":"0e8d2c4a-0000-4000-8000-0000000000e1","position":0}"""),
            BillRows.encode(BillParticipantInsertRow(place, bill, userId = "0e8d2c4a-0000-4000-8000-0000000000e1", position = 0)),
        )
        assertEquals(
            json("""{"id":"$place","bill_id":"$bill","name":"Jo","position":2}"""),
            BillRows.encode(BillParticipantInsertRow(place, bill, name = "Jo", position = 2)),
        )

        val line = "0e8d2c4a-0000-4000-8000-0000000000d1"
        assertEquals(
            json("""{"id":"$line","bill_id":"$bill","name":"Dal","quantity":1,"total_minor":895,"position":1}"""),
            BillRows.encode(BillLineInsertRow(line, bill, "Dal", 1, 895, 1)),
        )
        assertEquals(
            json(
                """{"id":"$line","bill_id":"$bill","name":"Peroni","quantity":3,"total_minor":1650,"position":0,"unit_price_minor":550}""",
            ),
            BillRows.encode(BillLineInsertRow(line, bill, "Peroni", 3, 1650, 0, unitPriceMinor = 550)),
        )

        // A claim is exactly its key and its absolute parts: never bill_id or list_id.
        assertEquals(
            json("""{"line_id":"$line","participant_id":"$place","parts":1441440}"""),
            BillRows.encode(BillClaimRow(line, place, 2 * 720_720)),
        )

        val settlement = "0e8d2c4a-0000-4000-8000-0000000000f1"
        assertEquals(
            json(
                """{"id":"$settlement","list_id":"$list","amount_minor":1200,"currency":"GBP",
                "from_user_id":"0e8d2c4a-0000-4000-8000-0000000000e1","to_guest":"Jo","bill_id":"$bill"}""",
            ),
            BillRows.encode(
                BillSettlementInsertRow(
                    settlement,
                    list,
                    1200,
                    "GBP",
                    fromUserId = "0e8d2c4a-0000-4000-8000-0000000000e1",
                    toGuest = "Jo",
                    billId = bill,
                ),
            ),
        )

        assertEquals(listOf("bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements"), BillRows.TABLES)
        // Every write asks for its stored row back, with the server's stamp (M7 review S2; API_CONTRACT §5.20).
        assertEquals("resolution=ignore-duplicates,return=representation", BillRows.INSERT_PREFER)
        assertEquals("resolution=merge-duplicates,return=representation", BillRows.CLAIM_PREFER)
        assertEquals("on_conflict=line_id,participant_id", BillRows.CLAIM_CONFLICT)
        assertEquals("return=representation", BillRows.PATCH_PREFER)
    }

    /**
     * M8's rows (docs/plans/designs/M8-balances.md §8.4; API_CONTRACT §2.11, §2.12): a payment's group goes in one POST whose
     * rows all have the same keys (every party column, `null` where unset), the paid fields all together and only for a
     * converted settle-up; a template's insert has its own columns and the payer's one column, never a server-owned one.
     */
    @Test
    fun `settlement and recurrence rows encode as the contract says`() {
        val list = "0e8d2c4a-0000-4000-8000-0000000000a1"
        val group = "0e8d2c4a-0000-4000-8000-0000000000b9"
        val me = "0e8d2c4a-0000-4000-8000-0000000000e1"
        val sam = "0e8d2c4a-0000-4000-8000-0000000000e2"
        val one = "0e8d2c4a-0000-4000-8000-0000000000f1"
        val two = "0e8d2c4a-0000-4000-8000-0000000000f2"

        // One row: a settlement with the settled-at stamp and nothing unset.
        assertEquals(
            json(
                """{"id":"$one","list_id":"$list","amount_minor":2340,"currency":"GBP","from_user_id":"$me","to_user_id":"$sam",
                "settled_at":"2026-11-12T10:00:00Z"}""",
            ),
            BillRows.encode(
                BillSettlementInsertRow(one, list, 2340, "GBP", fromUserId = me, toUserId = sam, settledAt = "2026-11-12T10:00:00Z"),
            ),
        )
        // A converted settle-up's rows: the same keys on each, nulls explicit, the paid fields together.
        val first =
            BillRows.encode(
                BillSettlementGroupRow(
                    one,
                    list,
                    2340,
                    "GBP",
                    "2026-11-12T10:00:00Z",
                    group,
                    fromUserId = me,
                    toUserId = sam,
                    paidMinor = 1504,
                    paidCurrency = "GBP",
                    fxDate = "2026-11-12",
                ),
            )
        val second =
            BillRows.encode(
                BillSettlementGroupRow(
                    two,
                    list,
                    1000,
                    "EUR",
                    "2026-11-12T10:00:00Z",
                    group,
                    fromUserId = sam,
                    toUserId = me,
                    paidMinor = 1504,
                    paidCurrency = "GBP",
                    fxDate = "2026-11-12",
                ),
            )
        assertEquals(
            json(
                """{"id":"$one","list_id":"$list","amount_minor":2340,"currency":"GBP","settled_at":"2026-11-12T10:00:00Z",
                "group_id":"$group","from_user_id":"$me","from_guest":null,"to_user_id":"$sam","to_guest":null,
                "paid_minor":1504,"paid_currency":"GBP","fx_date":"2026-11-12"}""",
            ),
            first,
        )
        assertEquals(first.keys, second.keys, "One shape for PostgREST")
        // Chunks of one payment: the group, no paid fields (guest on one side).
        val chunk =
            BillRows.encode(
                BillSettlementGroupRow(one, list, 1_000_000_000, "GBP", "2026-11-12T10:00:00Z", group, fromUserId = me, toGuest = "Jo"),
            )
        assertEquals(
            setOf(
                "id",
                "list_id",
                "amount_minor",
                "currency",
                "settled_at",
                "group_id",
                "from_user_id",
                "from_guest",
                "to_user_id",
                "to_guest",
            ),
            chunk.keys,
        )
        assertEquals(kotlinx.serialization.json.JsonNull, chunk["from_guest"])
        assertEquals(kotlinx.serialization.json.JsonNull, chunk["to_user_id"])

        // A template: its own columns and one payer column; never created_by, next_index, next_due or last_bill_id.
        val template = "0e8d2c4a-0000-4000-8000-0000000000c1"
        val rent =
            BillRecurrenceInsertRow(
                id = template,
                listId = list,
                name = "Rent",
                currency = "GBP",
                amountMinor = 120_000,
                repeats = "monthly",
                anchorDate = "2026-11-30",
                shares =
                    listOf(
                        BillRecurrenceShareRow(userId = me, weight = 2, parts = 360_360),
                        BillRecurrenceShareRow(name = "Jo", weight = 1, parts = 180_180),
                    ),
                paused = false,
                payerUserId = me,
            )
        assertEquals(
            json(
                """{"id":"$template","list_id":"$list","name":"Rent","currency":"GBP","amount_minor":120000,"repeats":"monthly",
                "anchor_date":"2026-11-30","shares":[{"user_id":"$me","weight":2,"parts":360360},{"name":"Jo","weight":1,"parts":180180}],
                "paused":false,"payer_user_id":"$me"}""",
            ),
            BillRows.encode(rent),
        )
        assertEquals(
            setOf("payer_guest"),
            BillRows.encode(rent.copy(payerUserId = null, payerGuest = "Jo")).keys - BillRows.encode(rent).keys,
        )
        assertEquals(BillRows.TABLES + "bill_recurrences", BillRows.ALL_TABLES)
    }
}
