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
}
