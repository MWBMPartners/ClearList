package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.network.BillRows
import com.mwbm.clearlist.core.network.BillScanError
import com.mwbm.clearlist.core.network.PagedPull
import com.mwbm.clearlist.core.network.SupabaseRest
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Reads iOS's bill stores (ios/Clearlist/ServicesBillStore.swift, ServicesSharedBills.swift, ServicesBillScanService.swift,
 * the outbox runner in ServicesOutbox.swift and the bounds in ServicesSharedListItemMerge.swift, in this repository) and checks Android's against them (holiday plan
 * M7): every refusal's words and the guard messages that tell them apart, the bounds, the outbox's backoff, Prefer
 * headers and the announcement's wait, its file and the cache's folder. A change there fails this test until Android follows it. Runs on the JDK only (`JvmTests.buildOnly`).
 */
class IosBillSourcesTest {
    private fun swift(name: String): String {
        val directory =
            System.getProperty("clearlist.iosSources")?.let(::File)
                ?: fail("clearlist.iosSources isn't set (core/data/build.gradle.kts sets it)")
        return File(directory, name).readText()
    }

    private val store by lazy { swift("ServicesBillStore.swift") }
    private val shared by lazy { swift("ServicesSharedBills.swift") }

    @Test
    fun `the refusals read as iOS words them`() {
        for (error in listOf(
            BillStoreError.Closed(),
            BillStoreError.Forbidden(),
            BillStoreError.NotFound(),
            BillStoreError.TooLarge(),
            BillStoreError.ChoosePayerFirst(),
            BillStoreError.Unavailable(),
        )) {
            assertTrue("return \"${error.message}\"" in store, error.message)
        }
        assertTrue("return \"Someone already claimed the rest of \\(line).\"" in store)
        assertEquals("Someone already claimed the rest of Dal.", BillStoreError.Claimed("Dal").message)
        assertTrue("return \"Unclaim some of \\(line) first.\"" in store)
        assertEquals("Unclaim some of Wine first.", BillStoreError.UnclaimFirst("Wine").message)
        // A claim on a line a manager removed meanwhile (M7 review N1; ServicesBillStore.swift:57).
        assertTrue("case .lineRemoved(let line): return \"\\(line) was removed from the bill.\"" in store)
        assertEquals("Dal was removed from the bill.", BillStoreError.LineRemoved("Dal").message)
        assertTrue("return \"A bill can have at most \\(ServerBounds.billMaxLines) lines.\"" in store)
        assertEquals("A bill can have at most 300 lines.", BillStoreError.TooManyLines().message)
        assertTrue("return \"A bill can have at most \\(ServerBounds.billMaxPeople) people.\"" in store)
        assertEquals("A bill can have at most 50 people.", BillStoreError.TooManyPeople().message)
        // A claim refused for a line iOS can't name says "this line" (ServicesBillStore.swift's applyingClaims, refuse).
        assertTrue("?? \"this line\"" in store && "lineName ?? \"this line\"" in shared)
        // …and a removed line it can't name, "This line" (it starts the sentence; ServicesSharedBills.swift:1256).
        assertTrue("error = .lineRemoved(line: lineName ?? \"This line\")" in shared)
        assertTrue("return \"${BillScanError.Unavailable().message}\"" in swift("ServicesBillScanService.swift"))
    }

    /**
     * The outbox tells the guards' refusals apart by their messages, as iOS does (ServicesSharedBills.swift:1219-1222), and
     * every write asks for its stored row back with iOS's Prefer headers (:1073-1098; M7 review S2).
     */
    @Test
    fun `the refusals and writes follow iOS's sync`() {
        assertTrue("static let lineRemovedRefusal = \"${SharedBills.LINE_REMOVED_REFUSAL}\"" in shared)
        assertTrue("static let claimedRefusal = \"${SharedBills.CLAIMED_REFUSAL}\"" in shared)
        assertTrue("static let quantityBelowClaimsRefusal = \"${SharedBills.QUANTITY_BELOW_CLAIMS_REFUSAL}\"" in shared)
        val send = shared.substringAfter("private func send(_ op: BillOp) async -> Sent {").substringBefore("private func sendNotify")
        assertEquals(2, send.split("prefer: \"${BillRows.INSERT_PREFER}\"").size - 1, "The insert and each column group's")
        assertTrue("prefer: \"${BillRows.PATCH_PREFER}\"" in send)
        assertTrue("prefer: \"${BillRows.CLAIM_PREFER}\"" in send)
        assertTrue("return=minimal" !in send)
        // The barrier and the pull mark the engine shares with the screens.
        assertTrue("return body[\"status\"] != nil || body[\"deleted_at\"] != nil" in shared)
        assertTrue("func pullMark() -> Int { pullCount }" in shared)
        assertTrue("func forget(listIDs: [UUID]) {" in shared)
    }

    /**
     * M9d's words, paths and numbers (b4d4d18f; docs/plans/designs/M9d-grocery-splits-optout-price.md §1.6, §2.4): the "already split"
     * refusal's text, the extras probe's path and what it answers, the mark's body, `receipt_id` read and sent, and `itemAdders`' 50
     * ids and 10 s. Every other new iOS string in that commit is a Swift identifier (`alreadySplit`, `hadNone`, `extrasAvailable`),
     * not text a user reads.
     */
    @Test
    fun `M9d's refusal, probe, mark body and item adders follow iOS`() {
        assertTrue("case .alreadySplit: return \"${BillStoreError.AlreadySplit().message}\"" in store)
        assertTrue("nonisolated static let extrasProbePath = \"${BillWire.EXTRAS_PROBE_PATH}\"" in shared)
        assertTrue("if status == 400, errorCode(data) == \"42703\" { return false }" in shared)
        assertTrue("[\"line_id\": lower(line), \"participant_id\": lower(participant), \"parts\": 0, \"had_none\": hadNone]" in shared)
        assertTrue("if let receipt = bill.receiptID { row[\"receipt_id\"] = lower(receipt) }" in shared)
        assertTrue(
            "op.kind == .insert, op.table == \"bills\", code == \"23505\", (op.body as? [String: Any])?[\"receipt_id\"] != nil" in shared,
        )
        assertTrue("async let claims = fetchAll(\"bill_claims\", where: \"list_id=\\(filter)\")" in shared)
        val manager = swift("ServicesSupabaseManager.swift")
        assertTrue("static let itemAddersPerRequest = ${SupabaseRest.ITEM_ADDERS_PER_REQUEST}" in manager)
        assertTrue("method: \"GET\", timeout: ${SupabaseRest.ITEM_ADDERS_TIMEOUT.inWholeSeconds})" in manager)
        assertTrue("/rest/v1/list_items?select=id,user_id&list_id=eq." in manager)
    }

    @Test
    fun `the bounds are iOS's`() {
        val merge = swift("ServicesSharedListItemMerge.swift")
        assertTrue("static let billMerchantLength = ${ServerBounds.BILL_MERCHANT_LENGTH}" in merge)
        assertTrue("static let billLineNameLength = ${ServerBounds.BILL_LINE_NAME_LENGTH}" in merge)
        assertTrue("static let billGuestNameLength = ${ServerBounds.BILL_GUEST_NAME_LENGTH}" in merge)
        assertTrue("static let billMaxMinor: Int64 = 1_000_000_000" in merge && ServerBounds.BILL_MAX_MINOR == 1_000_000_000L)
        assertTrue("static let billMaxQuantity: Int64 = ${ServerBounds.BILL_MAX_QUANTITY}" in merge)
        assertTrue("static let billMaxLines = ${ServerBounds.BILL_MAX_LINES}" in merge)
        assertTrue("static let billMaxPeople = ${ServerBounds.BILL_MAX_PEOPLE}" in merge)
        // A new line or person goes last, at most at 10,000.
        assertTrue("min((positions.max() ?? -1) + 1, 10_000)" in store)
        assertEquals(10_000, BillRules.nextPosition(listOf(20_000)))
        assertEquals(0, BillRules.nextPosition(emptyList()))
    }

    @Test
    fun `the outbox, cache and announcement follow iOS's timings and files`() {
        // The backoff is the outbox runner's (ServicesOutbox.swift, shared with the votes since the B2 simplification),
        // which the bill store's send loop backs off through.
        assertTrue("let delays: [Double] = [1, 2, 4, 8, 16, 30]" in swift("ServicesOutbox.swift"))
        assertTrue("runner.backOff()" in shared)
        assertTrue("min(max(Double(BillWire.int64(object?[\"retryAfter\"]) ?? 60), 1), 120)" in shared)
        assertTrue("case 401, 408, 425, 429, 500...599: return .later" in shared)
        // The availability probe: a primary-key lookup that matches nothing (M7 backend review S2).
        assertTrue("static let probePath = \"${SupabaseRest.BILLS_PROBE_PATH}\"" in shared)
        assertTrue("private static let pageSize = SupabaseManager.itemPageSize" in shared && PagedPull.ITEM_PAGE_SIZE == 500)
        assertTrue("appendingPathComponent(\"${BillOutbox.FILE_NAME}\")" in shared)
        assertTrue("appendingPathComponent(\"${BillCache.DIRECTORY_NAME}\", isDirectory: true)" in shared)
        assertTrue("[\"v\": 1, \"scope\": scope, \"fetchedAt\": Int(now().timeIntervalSince1970), \"rows\": tables.json]" in shared)
        assertTrue("[\"v\": 1, \"scope\": scope, \"ops\": outbox.map(\\.json)]" in shared)
        // The op's persisted keys.
        val op = BillOp(BillOp.Kind.PATCH, "bills", "x", UUID.randomUUID(), null, kotlinx.serialization.json.JsonObject(emptyMap()))
        for (key in op.json().keys) assertTrue("\"$key\"" in shared, key)
        for (kind in BillOp.Kind.entries) {
            assertTrue(
                kind.raw in shared.substringAfter("enum Kind: String {").substringBefore("}"),
                kind.raw,
            )
        }
    }
}
