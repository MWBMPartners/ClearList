package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.GrocerySplit.Candidate
import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.ReceiptParser
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val london: ZoneId = ZoneId.of("Europe/London")

private fun date(
    year: Int,
    month: Int,
    day: Int,
    hour: Int = 0,
    minute: Int = 0,
    second: Int = 0,
): Instant = ZonedDateTime.of(year, month, day, hour, minute, second, 0, london).toInstant()

private fun item(
    name: String,
    normalized: String? = null,
    quantity: Int = 1,
    unit: Double? = null,
    total: Double,
): GrocerySplit.Receipt.Item =
    GrocerySplit.Receipt.Item(UUID.randomUUID(), name, normalized ?: name.lowercase(), quantity, unit ?: total, total)

private fun receipt(
    items: List<GrocerySplit.Receipt.Item>,
    currency: String = "GBP",
    total: Double,
    tax: Double? = null,
    store: String = "Tesco",
    on: Instant = date(2026, 11, 12, 10, 30),
): GrocerySplit.Receipt = GrocerySplit.Receipt(UUID.randomUUID(), store, on, currency, total, tax, items)

private fun draftOf(
    receipt: GrocerySplit.Receipt,
    device: String = "GBP",
): GrocerySplit.Draft = GrocerySplit.draft(receipt, device, london)

/** A draft line as the vectors read it. */
private data class Row(
    val name: String,
    val quantity: Long = 1,
    val unit: Long? = null,
    val total: Long,
)

private fun rows(draft: GrocerySplit.Draft): List<Row> =
    draft.bill.lines.map { Row(it.name, it.quantity, it.unitPriceMinor, it.totalMinor) }

/** The draft as the maths sees it, nobody on it yet. */
private fun input(
    draft: BillDraft,
    billId: UUID = UUID.randomUUID(),
    participants: List<UUID> = emptyList(),
): BillMath.Input =
    BillMath.Input(
        billId,
        participants,
        draft.lines.mapIndexed { index, line -> BillMath.Line(line.id, index, line.quantity, line.totalMinor) },
        emptyList(),
        draft.service,
        draft.tip,
        draft.tax,
        draft.discount,
        draft.receiptTotalMinor,
    )

// The members of §1.4's vectors: me (A), Sam (B) and Jo (C).
private const val ME_ID = "00000000-0000-4000-8000-0000000000a1"
private const val SAM_ID = "00000000-0000-4000-8000-0000000000a2"
private const val JO_ID = "00000000-0000-4000-8000-0000000000a3"
private val members =
    listOf(GrocerySplit.Member(ME_ID, "Xav"), GrocerySplit.Member(SAM_ID, "Sam"), GrocerySplit.Member(JO_ID, "Jo"))
private val sam = BillPerson.Member(SAM_ID)
private val jo = BillPerson.Member(JO_ID)

private fun line(
    name: String,
    normalized: String,
): GrocerySplit.LineNames = GrocerySplit.LineNames(UUID.randomUUID(), name, normalized)

private fun candidate(
    name: String,
    order: Int = 0,
    checkedAt: Instant? = null,
    checked: Boolean? = null,
    assignedTo: String? = null,
    account: String? = null,
    addedBy: String? = null,
    id: UUID = UUID.randomUUID(),
): Candidate = Candidate(id, name, order, checked ?: (checkedAt != null), checkedAt, assignedTo, account, addedBy)

private val receiptDay = date(2026, 11, 12, 10, 30)

private fun claimants(
    lines: List<GrocerySplit.LineNames>,
    candidates: List<Candidate>,
    members: List<GrocerySplit.Member> = com.mwbm.clearlist.core.data.members,
    adders: Map<UUID, String>?,
    on: Instant = receiptDay,
): Map<UUID, List<BillPerson>> = GrocerySplit.claimants(lines, candidates, members, ME_ID, adders, on, london)

/**
 * Ports of iOS GrocerySplitTests' pure half (ClearlistTests/GrocerySplitTests.swift): a saved receipt becomes a bill draft in
 * minor units (vectors R1-R6), each line goes to whoever its matched list items are for, and the pre-filled claims add up
 * exactly. Runs on ART too, through :compat:device: the cutoff's DST case needs java.time's zone rules there.
 */
class GrocerySplitTest {
    // Receipt to bill draft (§1.3)

    /** iOS GrocerySplitTests.receiptLinesBecomeBillLinesInMinorUnits. */
    @Test
    fun `receipt lines become bill lines in minor units`() {
        // R1 (GBP, VAT included).
        val r1 =
            receipt(
                listOf(
                    item("Milk", total = 1.75),
                    item("Bread", quantity = 2, unit = 1.40, total = 2.80),
                    item("Clubcard Price Saving", total = -0.50),
                    item("Bag for life", total = 0.00),
                    item("Eggs", total = 3.25),
                ),
                total = 7.30,
                tax = 0.83,
                store = "  Tesco Extra ",
            )
        val draft = draftOf(r1, "EUR")
        assertEquals(listOf(Row("Milk", total = 175), Row("Bread", 2, 140, 280), Row("Eggs", total = 325)), rows(draft))
        assertEquals(BillMath.Extra(50, BillSplit.PRO_RATA), draft.bill.discount)
        assertEquals(83L, draft.bill.taxIncludedMinor)
        assertEquals(BillMath.Extra.ZERO, draft.bill.tax)
        assertTrue(draft.bill.service == BillMath.Extra.ZERO && draft.bill.tip == BillMath.Extra.ZERO)
        assertEquals(730L, draft.bill.receiptTotalMinor)
        assertEquals(730L, BillMath.billTotal(input(draft.bill)))
        assertEquals(listOf(BillMath.Problem.NoParticipants), BillMath.problems(input(draft.bill)), "No mismatch")
        // The receipt's currency, which it was reviewed in; the scan, its id, the store and its day.
        assertTrue(draft.bill.currency == "GBP" && draft.bill.currencyFromReceipt)
        assertTrue(draft.bill.source == BillSource.SCAN && draft.bill.receiptId == r1.id)
        assertEquals("Tesco Extra", draft.bill.merchant)
        assertEquals("2026-11-12", draft.bill.billDate)
        assertEquals(BillDates.string(r1.receiptDate.atZone(london).toLocalDate()), draft.bill.billDate)
        assertEquals(draft.bill.bounded(), draft.bill)
        // The names behind each line, for the matching, line for line.
        assertEquals(draft.bill.lines.map { it.id }, draft.lines.map { it.lineId })
        assertEquals(listOf("Milk", "Bread", "Eggs"), draft.lines.map { it.name })
        assertEquals(listOf("milk", "bread", "eggs"), draft.lines.map { it.normalizedName })
        assertTrue(draft.bill.lines.all { it.claimants.isEmpty() })

        // R4 (JPY, no minor unit).
        val r4 = draftOf(receipt(listOf(item("卵", total = 298.0)), currency = "JPY", total = 298.0), "GBP")
        assertEquals("JPY", r4.bill.currency)
        assertEquals(listOf(Row("卵", total = 298)), rows(r4))
        assertEquals(298L, r4.bill.receiptTotalMinor)

        // R6: an absurd quantity is 999, and a unit price that no longer multiplies out is dropped.
        val r6 = draftOf(receipt(listOf(item("Pegs", quantity = 5000, unit = 0.10, total = 500.0)), total = 500.0))
        assertEquals(listOf(Row("Pegs", quantity = 999, unit = null, total = 50000)), rows(r6))
        // A unit price that doesn't make the total is dropped too; one item has none.
        val odd =
            draftOf(receipt(listOf(item("Wine", quantity = 2, unit = 7.00, total = 13.00), item("Cheese", total = 4.00)), total = 17.00))
        assertEquals(listOf(Row("Wine", 2, null, 1300), Row("Cheese", total = 400)), rows(odd))
    }

    /** iOS GrocerySplitTests.negativeLinesBecomeTheDiscountAndZeroLinesGo. */
    @Test
    fun `negative lines become the discount and zero lines go`() {
        val draft =
            draftOf(
                receipt(
                    listOf(
                        item("Milk", total = 1.75),
                        item("Saving", total = -0.50),
                        item("Bag", total = 0.00),
                        item("Coupon", total = -1.25),
                        item("Points", total = 0.004),
                        item("Bread", total = 1.45),
                        item("Misread", total = Double.NaN),
                        item("Huge", total = Double.POSITIVE_INFINITY),
                    ),
                    total = 1.45,
                ),
            )
        // Every saving (and coupon) is the bill's discount, shared by what each person had; nothing to owe is dropped.
        assertEquals(listOf(Row("Milk", total = 175), Row("Bread", total = 145)), rows(draft))
        assertEquals(BillMath.Extra(175, BillSplit.PRO_RATA), draft.bill.discount)
        assertTrue(draft.bill.lines.all { it.totalMinor > 0 })
        assertEquals(145L, BillMath.billTotal(input(draft.bill)))
        // No savings: no discount.
        val plain = draftOf(receipt(listOf(item("Milk", total = 1.75)), total = 1.75))
        assertEquals(BillMath.Extra.ZERO, plain.bill.discount)
        // A saving larger than the lines is kept as read; the maths takes off at most the lines (M7 §2.2).
        val big = draftOf(receipt(listOf(item("Milk", total = 1.00), item("Voucher", total = -5.00)), total = 0.0))
        assertEquals(500L, big.bill.discount.amountMinor)
        assertEquals(0L, BillMath.billTotal(input(big.bill)))
    }

    /** iOS GrocerySplitTests.taxIsAddedOnTopOnlyWhenTheTotalSaysSo. */
    @Test
    fun `tax is added on top only when the total says so`() {
        val items = listOf(item("Milk", total = 3.49), item("Bread", total = 2.99))

        fun draft(
            total: Double,
            tax: Double?,
        ): BillDraft = draftOf(receipt(items, currency = "USD", total = total, tax = tax)).bill
        // R2 (USD, sales tax on top): the total is the lines plus the tax.
        val r2 = draft(7.00, 0.52)
        assertEquals(listOf(349L, 299L), r2.lines.map { it.totalMinor })
        assertTrue(r2.tax == BillMath.Extra(52, BillSplit.PRO_RATA) && r2.taxIncludedMinor == null)
        assertEquals(700L, BillMath.billTotal(input(r2)))
        assertEquals(listOf(BillMath.Problem.NoParticipants), BillMath.problems(input(r2)))
        // R3 (a misread total): the tax is taken as included, and the editor flags the total.
        val r3 = draft(9.99, 0.52)
        assertTrue(r3.tax == BillMath.Extra.ZERO && r3.taxIncludedMinor == 52L)
        assertEquals(listOf(BillMath.Problem.TotalMismatch(999, 648), BillMath.Problem.NoParticipants), BillMath.problems(input(r3)))
        // Within one minor unit counts; two doesn't.
        assertEquals(52L, draft(6.99, 0.52).tax.amountMinor)
        assertEquals(52L, draft(7.01, 0.52).tax.amountMinor)
        assertEquals(BillMath.Extra.ZERO, draft(6.98, 0.52).tax)
        assertEquals(52L, draft(7.02, 0.52).taxIncludedMinor)
        // When the lines alone already make the total (to within one), it's VAT in the prices.
        val included = draft(6.49, 0.01)
        assertTrue(included.tax == BillMath.Extra.ZERO && included.taxIncludedMinor == 1L)
        assertEquals(52L, draft(6.48, 0.52).taxIncludedMinor)
        // The savings come off before comparing.
        val saved = draftOf(receipt(items + item("Saving", total = -0.48), currency = "USD", total = 6.52, tax = 0.52)).bill
        assertTrue(saved.tax.amountMinor == 52L && saved.discount.amountMinor == 48L)
        // No tax, a tax of 0, or no printed total: nothing is added.
        assertTrue(draft(6.48, null).tax == BillMath.Extra.ZERO && draft(6.48, null).taxIncludedMinor == null)
        assertNull(draft(6.48, 0.0).taxIncludedMinor)
        val unprinted = draft(-1.0, 0.52)
        assertTrue(unprinted.receiptTotalMinor == null && unprinted.tax == BillMath.Extra.ZERO && unprinted.taxIncludedMinor == 52L)
    }

    /** iOS GrocerySplitTests.onlySavingsIsNothingToSplit. */
    @Test
    fun `only savings is nothing to split`() {
        // R5: a receipt of savings only has no lines (so there's no split to offer).
        val r5 = draftOf(receipt(listOf(item("Saving", total = -0.50)), total = 0.0))
        assertTrue(r5.bill.lines.isEmpty() && r5.lines.isEmpty())
        assertEquals(50L, r5.bill.discount.amountMinor)
        for (items in listOf(
            listOf(item("Bag for life", total = 0.0)),
            emptyList(),
            listOf(item("   ", total = 2.00)),
            listOf(item("Misread", total = Double.NaN)),
        )) {
            val draft = draftOf(receipt(items, total = 2.00))
            assertTrue(draft.bill.lines.isEmpty() && draft.lines.isEmpty(), items.map { it.name }.toString())
        }
    }

    /** iOS GrocerySplitTests.theCurrencyTheMerchantAndTheDayComeFromTheReceipt. */
    @Test
    fun `the currency, the merchant and the day come from the receipt`() {
        val milk = listOf(item("Milk", total = 1.00))
        assertEquals("EUR", draftOf(receipt(milk, currency = "eur", total = 1.0)).bill.currency)
        val guessed = draftOf(receipt(milk, currency = "", total = 1.0), "usd").bill
        assertTrue(guessed.currency == "USD" && guessed.currencyFromReceipt)
        assertEquals("GBP", draftOf(receipt(milk, currency = "€", total = 1.0), "pounds").bill.currency)
        // Minor units follow the receipt's currency's exponent (KWD 3).
        assertEquals(
            1235L,
            draftOf(receipt(listOf(item("Milk", total = 1.2346)), currency = "KWD", total = 1.2346))
                .bill.lines
                .first()
                .totalMinor,
        )
        for (store in listOf("Unknown Store", "  ", "", " Unknown Store ")) {
            assertNull(draftOf(receipt(milk, total = 1.0, store = store)).bill.merchant, store)
        }
        val long = "S".repeat(250)
        assertEquals(ServerBounds.BILL_MERCHANT_LENGTH, draftOf(receipt(milk, total = 1.0, store = long)).bill.merchant?.length)
        assertEquals("2026-11-12", draftOf(receipt(milk, total = 1.0, on = date(2026, 11, 12, 23, 59))).bill.billDate)
        // The day is the device's: 00:30 on 12 July in London is still the 11th in UTC.
        val early = receipt(milk, total = 1.0, on = date(2026, 7, 12, 0, 30))
        assertEquals("2026-07-12", GrocerySplit.draft(early, "GBP", london).bill.billDate)
        assertEquals("2026-07-11", GrocerySplit.draft(early, "GBP", ZoneOffset.UTC).bill.billDate)
        // The receipt's day where the phone is, not in UTC (iOS's review vectors): half past eleven at night in Los Angeles is
        // already the 13th in UTC, and seven in the morning in Tokyo still the 11th.
        val losAngeles = ZoneId.of("America/Los_Angeles")
        val tokyo = ZoneId.of("Asia/Tokyo")
        val evening = ZonedDateTime.of(2026, 11, 12, 23, 30, 0, 0, losAngeles).toInstant()
        val morning = ZonedDateTime.of(2026, 11, 12, 7, 0, 0, 0, tokyo).toInstant()
        assertEquals("2026-11-12", GrocerySplit.draft(receipt(milk, total = 1.0, on = evening), "USD", losAngeles).bill.billDate)
        assertEquals("2026-11-12", GrocerySplit.draft(receipt(milk, total = 1.0, on = morning), "JPY", tokyo).bill.billDate)
    }

    // Matched items to people (§1.4)

    /** iOS GrocerySplitTests.assigneesWinThenAddersThenNobody. */
    @Test
    fun `assignees win, then adders, then nobody`() {
        val milk = line("Milk", "milk")
        val bread = line("Hovis White Bread", "white bread")
        val eggs = line("Free Range Eggs", "free range eggs")
        val bananas = line("Bananas", "bananas")
        val yogurt = line("Greek Yogurt", "greek yogurt")
        val cheese = line("Cathedral City Cheddar", "cheddar")
        val ham = line("Ham", "ham")
        val apples = line("Apples", "apples")
        val lines = listOf(milk, bread, eggs, bananas, yogurt, cheese, ham, apples)
        val milkItem = candidate("Milk", order = 0, assignedTo = "Sam", account = SAM_ID.uppercase())
        val breadItem = candidate("white bread", order = 1)
        val eggsSam = candidate("free range eggs", order = 2, assignedTo = "Sam", account = SAM_ID)
        val eggsJo = candidate("free range eggs", order = 3, addedBy = "Jo")
        val yogurtItem = candidate("greek yogurt", order = 4, assignedTo = "Tom")
        val cheeseItem = candidate("cheddar", order = 5, assignedTo = "jo")
        val hamItem = candidate("ham", order = 6, checkedAt = date(2026, 11, 9, 18))
        val appleItem = candidate("apples", order = 7)
        val unrelated = candidate("washing up liquid", order = 8, assignedTo = "Sam", account = SAM_ID)
        val candidates = listOf(milkItem, breadItem, eggsSam, eggsJo, yogurtItem, cheeseItem, hamItem, appleItem, unrelated)
        // The server's adders. Milk's and the yogurt's are there too, to show an assignee beats an adder; the apples have no row yet.
        val adders = mapOf(breadItem.id to ME_ID, eggsJo.id to JO_ID, milkItem.id to ME_ID, yogurtItem.id to SAM_ID, hamItem.id to SAM_ID)

        val result = claimants(lines, candidates, adders = adders)
        assertEquals(listOf(sam), result[milk.lineId], "Assignee with an account")
        assertEquals(listOf(BillPerson.Me), result[bread.lineId], "Adder: me, on the server")
        assertEquals(listOf(sam, jo), result[eggs.lineId], "Two items: the assignee, then the adder")
        assertEquals(emptyList(), result[bananas.lineId], "No list item")
        assertEquals(listOf<BillPerson>(BillPerson.Guest("Tom")), result[yogurt.lineId], "An assignee by name only, who isn't a member")
        assertEquals(listOf(jo), result[cheese.lineId], "An assignee by name, who is the one member called that")
        assertEquals(emptyList(), result[ham.lineId], "Ticked before the cutoff")
        assertEquals(listOf(BillPerson.Me), result[apples.lineId], "Not uploaded yet")
        assertEquals(lines.map { it.lineId }.toSet(), result.keys)

        // Only the items the assignee rules leave open need their adders, each once, in line then list order.
        assertEquals(
            listOf(breadItem.id, eggsJo.id, appleItem.id),
            GrocerySplit.itemsNeedingAdders(lines + bread, candidates, members, ME_ID, receiptDay, london),
        )
        // The bill's people: me, every other member, then the guests.
        assertEquals(listOf(BillPerson.Me, sam, jo, BillPerson.Guest("Tom")), GrocerySplit.people(members, ME_ID, lines, result))
        // Six of the eight lines matched the list.
        val matched = GrocerySplit.matches(lines, candidates, receiptDay, london)
        assertEquals(6, lines.count { matched[it.lineId].orEmpty().isNotEmpty() })
        assertEquals(listOf(eggsSam.id, eggsJo.id), matched[eggs.lineId]?.map { it.id })

        // The draft carries each line's people.
        val bill =
            BillDraft(
                currency = "GBP",
                source = BillSource.SCAN,
                lines = lines.map { BillDraft.Line(it.lineId, it.name, totalMinor = 100) },
            )
        val prefilled = GrocerySplit.Draft(bill, lines).prefilled(result)
        assertEquals(lines.map { result[it.lineId].orEmpty() }, prefilled.lines.map { it.claimants })
        assertEquals(bill.lines.map { it.id }, prefilled.lines.map { it.id })
    }

    /** iOS GrocerySplitTests.nameOnlyAssigneesBecomeGuestsUnlessTheyNameOneMember. */
    @Test
    fun `name-only assignees become guests unless they name one member`() {
        val milk = line("Milk", "milk")

        fun who(
            item: Candidate,
            members: List<GrocerySplit.Member> = com.mwbm.clearlist.core.data.members,
        ): List<BillPerson>? = claimants(listOf(milk), listOf(item), members, adders = emptyMap())[milk.lineId]
        assertEquals(listOf(jo), who(candidate("milk", assignedTo = "jo")))
        assertEquals(listOf(jo), who(candidate("milk", assignedTo = "  JO  ")))
        assertEquals(listOf<BillPerson>(BillPerson.Guest("Tom")), who(candidate("milk", assignedTo = " Tom ")))
        assertEquals(listOf(BillPerson.Me), who(candidate("milk", assignedTo = "xav")), "My own name is me")
        assertEquals(
            listOf(BillPerson.Me),
            who(candidate("milk", assignedTo = "Sam", account = ME_ID)),
            "My account is me, whatever the name",
        )
        // Two members of that name: a guest (rule 3.2's "exactly one").
        val twoSams = members + GrocerySplit.Member("00000000-0000-4000-8000-0000000000a4", " sam")
        assertEquals(listOf<BillPerson>(BillPerson.Guest("Sam")), who(candidate("milk", assignedTo = "Sam"), twoSams))
        // An account that isn't on the list (someone who left) falls back to the name.
        val gone = "00000000-0000-4000-8000-0000000000a9"
        assertEquals(listOf<BillPerson>(BillPerson.Guest("Alex")), who(candidate("milk", assignedTo = "Alex", account = gone)))
        assertEquals(listOf(jo), who(candidate("milk", assignedTo = "Jo", account = gone)))
        // A guest's name is bounded as a guest's is (60 characters).
        val long = "T".repeat(70)
        assertEquals(
            listOf<BillPerson>(BillPerson.Guest("T".repeat(ServerBounds.BILL_GUEST_NAME_LENGTH))),
            who(candidate("milk", assignedTo = long)),
        )
        // A blank assignee isn't one: the adder decides.
        assertEquals(listOf(BillPerson.Me), who(candidate("milk", assignedTo = "   ")))
        assertEquals(
            listOf(BillPerson.Me, sam, jo, BillPerson.Guest("Tom")),
            GrocerySplit.people(members, ME_ID, listOf(milk), mapOf(milk.lineId to listOf<BillPerson>(BillPerson.Guest("Tom")))),
        )
    }

    /** iOS GrocerySplitTests.severalPeopleOnOneLineShareIt. */
    @Test
    fun `several people on one line share it`() {
        val eggs = line("Eggs", "eggs")
        val milk = line("Milk", "milk")
        val first = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val second = UUID.fromString("00000000-0000-4000-8000-000000000002")
        // In list order (sortOrder, then lowercase id), each person once.
        val candidates =
            listOf(
                candidate("eggs", order = 5, assignedTo = "Jo", account = JO_ID),
                candidate("eggs", order = 1, assignedTo = "Tom", id = second),
                candidate("eggs", order = 1, assignedTo = "Sam", account = SAM_ID, id = first),
                candidate("eggs", order = 2, assignedTo = "tom"),
                candidate("eggs", order = 3, assignedTo = "Sam", account = SAM_ID),
                candidate("milk", order = 0, assignedTo = "TOM"),
            )
        val result = claimants(listOf(eggs, milk), candidates, adders = emptyMap())
        assertEquals(listOf(sam, BillPerson.Guest("Tom"), jo), result[eggs.lineId], "Guests are one person by name, first spelling kept")
        assertEquals(listOf<BillPerson>(BillPerson.Guest("Tom")), result[milk.lineId], "The same guest on another line")
        assertEquals(
            listOf(BillPerson.Me, sam, jo, BillPerson.Guest("Tom")),
            GrocerySplit.people(members, ME_ID, listOf(eggs, milk), result),
        )
    }

    /** iOS GrocerySplitTests.oldTicksDontMatchButLastNightsDo. */
    @Test
    fun `old ticks don't match but last night's do`() {
        // Receipt 2026-11-12: the cutoff is 2026-11-11 00:00 in the device's zone.
        assertEquals(date(2026, 11, 11), GrocerySplit.cutoff(receiptDay, london))
        assertEquals(date(2026, 11, 11), GrocerySplit.cutoff(date(2026, 11, 12, 0, 0), london))
        assertEquals(date(2026, 11, 11), GrocerySplit.cutoff(date(2026, 11, 12, 23, 59, 59), london))
        // Across the clocks going forward (29 March 2026 in London): a calendar day, not 24 hours.
        assertEquals(date(2026, 3, 29), GrocerySplit.cutoff(date(2026, 3, 30, 8), london))
        assertEquals(Instant.ofEpochSecond(1_774_742_400), GrocerySplit.cutoff(date(2026, 3, 30, 8), london), "2026-03-29T00:00:00Z")
        assertEquals(Instant.parse("2026-03-29T00:00:00Z"), GrocerySplit.cutoff(date(2026, 3, 30, 8), london))
        // Shortly after midnight on that day, and across the clocks going back (25 October 2026): still a calendar day.
        assertEquals(Instant.parse("2026-03-29T00:00:00Z"), GrocerySplit.cutoff(date(2026, 3, 30, 0, 30), london))
        assertEquals(Instant.parse("2026-10-24T23:00:00Z"), GrocerySplit.cutoff(date(2026, 10, 26, 8), london))
        assertEquals(Instant.parse("2026-10-24T23:00:00Z"), GrocerySplit.cutoff(date(2026, 10, 26, 0, 30), london))
        // The same instant in the zone the device is in: start of that zone's day, minus a calendar day.
        val newYork = ZoneId.of("America/New_York")
        assertEquals(Instant.parse("2026-11-11T05:00:00Z"), GrocerySplit.cutoff(Instant.parse("2026-11-12T15:30:00Z"), newYork))
        assertEquals(
            ZonedDateTime
                .ofInstant(
                    receiptDay,
                    ZoneId.systemDefault(),
                ).toLocalDate()
                .minusDays(1)
                .atStartOfDay(ZoneId.systemDefault())
                .toInstant(),
            GrocerySplit.cutoff(receiptDay),
        )

        val milk = line("Milk", "milk")

        fun matches(
            item: Candidate,
            on: Instant = receiptDay,
        ): Boolean = GrocerySplit.matches(listOf(milk), listOf(item), on, london)[milk.lineId].orEmpty().isNotEmpty()
        assertTrue(matches(candidate("milk")), "Unticked")
        assertTrue(matches(candidate("milk", checkedAt = date(2026, 11, 11))), "Ticked at the cutoff")
        assertTrue(matches(candidate("milk", checkedAt = date(2026, 11, 11, 21, 40))), "Last night's late shop")
        assertTrue(matches(candidate("milk", checkedAt = date(2026, 11, 12, 10))), "Ticked while shopping")
        assertTrue(!matches(candidate("milk", checkedAt = date(2026, 11, 10, 23, 59, 59))), "A second before")
        assertTrue(!matches(candidate("milk", checkedAt = date(2026, 11, 9, 18))), "Ham, ticked days ago")
        assertTrue(!matches(candidate("milk", checked = true)), "Ticked, and when isn't known")
        assertTrue(matches(candidate("milk", checkedAt = date(2026, 10, 1), checked = false)), "Unticked since")
        assertTrue(!matches(candidate("milk", checkedAt = date(2026, 3, 28, 23, 30)), date(2026, 3, 30, 8)))
        assertTrue(matches(candidate("milk", checkedAt = date(2026, 3, 29, 0, 30)), date(2026, 3, 30, 8)))
        // Matching is by canonical name, as check-off's: the printed name or the parser's.
        assertEquals(
            ReceiptParser.matchKeys("Milk", "milk").contains(ProductName.canonical("Semi Skimmed Milk")),
            matches(candidate("Semi Skimmed Milk")),
        )
        assertTrue(!matches(candidate("bread")))
    }

    /** iOS GrocerySplitTests.offlineAddersFallBackToNames. */
    @Test
    fun `offline adders fall back to names`() {
        val coffee = line("Coffee", "coffee")
        val tea = line("Tea", "tea")
        val bread = line("Bread", "bread")
        val jam = line("Jam", "jam")
        val candidates =
            listOf(
                candidate("coffee", addedBy = "Sam"),
                candidate("tea", addedBy = "Alex"),
                candidate("bread", addedBy = " xav "),
                candidate("jam"),
            )
        val offline = claimants(listOf(coffee, tea, bread, jam), candidates, adders = null)
        assertEquals(listOf(sam), offline[coffee.lineId])
        assertEquals(emptyList(), offline[tea.lineId], "Not a member")
        assertEquals(listOf(BillPerson.Me), offline[bread.lineId])
        assertEquals(emptyList(), offline[jam.lineId], "No adder's name, and offline nothing is known to be mine")
        // Two members of that name: nobody.
        val twoSams = members + GrocerySplit.Member("00000000-0000-4000-8000-0000000000a4", "SAM")
        assertEquals(emptyList(), claimants(listOf(coffee), candidates, twoSams, adders = null)[coffee.lineId])
        // Online, the server's adder counts and the name doesn't.
        val online = claimants(listOf(coffee, tea), candidates, adders = mapOf(candidates[0].id to JO_ID, candidates[1].id to SAM_ID))
        assertTrue(online[coffee.lineId] == listOf<BillPerson>(jo) && online[tea.lineId] == listOf<BillPerson>(sam))
    }

    /** iOS GrocerySplitTests.itemsNotYetUploadedAreMine. */
    @Test
    fun `items not yet uploaded are mine`() {
        val apples = line("Apples", "apples")
        val pears = line("Pears", "pears")
        val plums = line("Plums", "plums")
        val candidates = listOf(candidate("apples", addedBy = "Sam"), candidate("pears"), candidate("plums"))
        val gone = "00000000-0000-4000-8000-0000000000a9"
        val result =
            claimants(
                listOf(apples, pears, plums),
                candidates,
                adders =
                    mapOf(
                        candidates[1].id to gone,
                        candidates[2].id to SAM_ID.uppercase(),
                    ),
            )
        assertEquals(listOf(BillPerson.Me), result[apples.lineId], "No row on the server: added on this device, whatever its name says")
        assertEquals(emptyList(), result[pears.lineId], "Added by someone who's left the list")
        assertEquals(listOf(sam), result[plums.lineId])
        assertEquals(
            candidates.map { it.id },
            GrocerySplit.itemsNeedingAdders(listOf(apples, pears, plums), candidates, members, ME_ID, receiptDay, london),
        )
    }

    /** iOS GrocerySplitTests.prefilledClaimsSplitExactly. */
    @Test
    fun `prefilled claims split exactly`() {
        // The money vector of §1.4: Milk q2 2.50 to Sam; Bread 1.45 to me (the adder); Eggs 3.00 to Sam and Jo; Bananas 0.82 to
        // nobody; a saving of 0.50. Bill b1 with A, B, C as M7 §2.7, so the rank order is B, C, A.
        val shop =
            receipt(
                listOf(
                    item("Milk", quantity = 2, unit = 1.25, total = 2.50),
                    item("Bread", total = 1.45),
                    item("Eggs", total = 3.00),
                    item("Bananas", total = 0.82),
                    item("Saving", total = -0.50),
                ),
                total = 7.27,
            )
        val draft = draftOf(shop)
        val breadItem = candidate("bread", order = 1)
        val candidates =
            listOf(
                candidate("milk", order = 0, assignedTo = "Sam", account = SAM_ID),
                breadItem,
                candidate("eggs", order = 2, assignedTo = "Sam", account = SAM_ID),
                candidate("eggs", order = 3, assignedTo = "Jo", account = JO_ID),
            )
        val people = claimants(draft.lines, candidates, adders = mapOf(breadItem.id to ME_ID))
        assertEquals(
            listOf(listOf(sam), listOf(BillPerson.Me), listOf(sam, jo), emptyList()),
            draft.lines.map { people[it.lineId].orEmpty() },
        )
        val bill = draft.prefilled(people)

        val ids = listOf("a1", "a2", "a3").map { UUID.fromString("00000000-0000-4000-8000-0000000000$it") }
        val participant = mapOf<BillPerson, UUID>(BillPerson.Me to ids[0], sam to ids[1], jo to ids[2])
        val b1 = UUID.fromString("00000000-0000-4000-8000-0000000000b1")
        val base = input(bill, b1, ids)
        val groups = bill.lines.associate { line -> line.id to line.claimants.mapNotNull { participant[it] } }
        val claims = BillMath.prefilledClaims(groups, base)
        val (milk, bread, eggs) = bill.lines.map { it.id }
        assertEquals(
            listOf(
                BillMath.Claim(milk, ids[1], 2 * BillMath.PARTS_PER_UNIT),
                BillMath.Claim(bread, ids[0], BillMath.PARTS_PER_UNIT),
                BillMath.Claim(eggs, ids[1], 360_360),
                BillMath.Claim(eggs, ids[2], 360_360),
            ),
            claims,
        )

        val filled = base.applying(claims)
        assertEquals(emptyList(), BillMath.problems(filled))
        val result = assertNotNull(BillMath.split(filled))
        assertEquals(listOf<Long?>(136, 374, 140), ids.map { result.shares[it]?.total })
        assertEquals(77L, result.unclaimed.total)
        assertEquals(listOf<Long?>(9, 26, 10), ids.map { result.shares[it]?.discount })
        assertTrue(result.unclaimed.discount == 5L && result.unclaimed.items == 82L)
        assertTrue(result.total == 727L && ids.fold(result.unclaimed.total) { sum, id -> sum + (result.shares[id]?.total ?: 0L) } == 727L)
    }

    // The offer and "already split" (§1.2), over the shared store (iOS GrocerySplitTests, "The offer and already split")

    /** A list as the device holds it. */
    private fun groceryList(
        shared: Boolean = true,
        template: Boolean = false,
    ) = ClearList(name = "Groceries", isSharedRemotely = shared, isTemplate = template)

    /** iOS GrocerySplitTests.theOfferNeedsASharedListYouCanBillAndTheExtras. */
    @Test
    fun `the offer needs a shared list you can bill and the extras`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.server.hasExtras = true
                device.start()
                val draft = draftOf(receipt(listOf(item("Milk", total = 1.75)), total = 1.75))
                val shared = groceryList()
                assertTrue(GrocerySplit.canOffer(shared, draft, device.bills))
                // A personal list, a template, no list: no offer.
                assertFalse(GrocerySplit.canOffer(groceryList(shared = false), draft, device.bills))
                assertFalse(GrocerySplit.canOffer(groceryList(template = true), draft, device.bills))
                assertFalse(GrocerySplit.canOffer(null, draft, device.bills))
                // Only savings (R5): nothing to split.
                val savings = draftOf(receipt(listOf(item("Saving", total = -0.50)), total = 0.0))
                assertTrue(savings.bill.lines.isEmpty() && !GrocerySplit.canOffer(shared, savings, device.bills))
                // Viewers can't start bills; editors can.
                device.role = ShareRole.VIEWER
                assertFalse(GrocerySplit.canOffer(shared, draft, device.bills))
                device.role = ShareRole.EDITOR
                assertTrue(GrocerySplit.canOffer(shared, draft, device.bills))
                // A server without the extras, or one that hasn't said yet; signed out (the probe forgotten).
                val old = BillDevice(this)
                try {
                    old.start()
                    assertEquals(false, old.bills.extrasAvailable.value)
                    assertFalse(GrocerySplit.canOffer(shared, draft, old.bills))
                } finally {
                    old.remove()
                }
                val unknown = BillDevice(this)
                try {
                    unknown.server.hasExtras = null
                    unknown.start()
                    assertTrue(unknown.bills.canCreate(shared.id))
                    assertFalse(GrocerySplit.canOffer(shared, draft, unknown.bills))
                } finally {
                    unknown.remove()
                }
                device.bills.resetForAccountTransition()
                assertFalse(GrocerySplit.canOffer(shared, draft, device.bills))
            } finally {
                device.remove()
            }
        }

    /** iOS GrocerySplitTests.aSplitReceiptOpensItsBillInsteadOfASecond. */
    @Test
    fun `a split receipt opens its bill instead of a second`() =
        runTest {
            val device = BillDevice(this)
            try {
                device.server.hasExtras = true
                device.start()
                val list = groceryList()
                val shop = receipt(listOf(item("Milk", total = 1.75), item("Bread", total = 1.40)), total = 3.15)
                val draft = draftOf(shop)
                assertEquals(shop.id, draft.bill.receiptId)
                assertNull(GrocerySplit.existingSplit(shop.id, list, device.bills))
                val split =
                    device.bills.create(
                        draft.prefilled(emptyMap()),
                        list.id,
                        listOf(BillPerson.Me),
                        BillPerson.Me,
                        BillMode.ONE_PAID,
                    )
                device.bills.settle()
                // The offer becomes "already split", whose Open Split opens this bill; a second split is refused.
                assertEquals(split.id, GrocerySplit.existingSplit(shop.id, list, device.bills)?.id)
                assertFailsWith<BillStoreError.AlreadySplit> {
                    device.bills.create(draft.prefilled(emptyMap()), list.id, listOf(BillPerson.Me), BillPerson.Me, BillMode.ONE_PAID)
                }
                // Another phone that hasn't pulled the list yet: the server refuses its split, and its pull shows the one there.
                val phone = BillDevice(this, device.server)
                try {
                    phone.start()
                    val again = draftOf(shop)
                    phone.bills.create(again.prefilled(emptyMap()), list.id, listOf(BillPerson.Me), BillPerson.Me, BillMode.ONE_PAID)
                    phone.bills.settle()
                    assertEquals(
                        "This receipt is already split.",
                        phone.bills.lastError.value
                            ?.message,
                    )
                    assertEquals(split.id, GrocerySplit.existingSplit(shop.id, list, phone.bills)?.id)
                } finally {
                    phone.remove()
                }
                // Not on another list, nor on a personal one; a deleted split frees the receipt.
                assertNull(GrocerySplit.existingSplit(shop.id, groceryList(), device.bills))
                assertNull(GrocerySplit.existingSplit(shop.id, groceryList(shared = false), device.bills))
                // Even a personal copy of the list that holds the split finds none: only shared lists have them.
                assertNull(GrocerySplit.existingSplit(shop.id, list.copy(isSharedRemotely = false), device.bills))
                device.bills.delete(split.id)
                device.bills.settle()
                assertNull(GrocerySplit.existingSplit(shop.id, list, device.bills))
            } finally {
                device.remove()
            }
        }
}
