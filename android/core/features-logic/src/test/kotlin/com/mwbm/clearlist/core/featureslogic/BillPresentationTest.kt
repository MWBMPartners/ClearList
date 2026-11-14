package com.mwbm.clearlist.core.featureslogic

import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val U: Long = BillMath.PARTS_PER_UNIT

/**
 * What the bill screens' rules say (holiday plan M7, docs/plans/designs/M7-bills.md §5.5, §5.7, §8.3): names, who has what on a
 * line, the claims index against the per-row computation, the day, and the pick banner's bill. Ports of iOS
 * `BillPresentationTests` (ClearlistTests/BillPresentationTests.swift) and `BillEditorFormTests`, under the same names; the
 * sentences these feed are `:feature:bills`' `BillSentencesTest`.
 */
class BillPresentationTest {
    private val gb = Locale.UK
    private val sam = UUID.randomUUID()
    private val me = UUID.randomUUID()
    private val jo = UUID.randomUUID()
    private val pasta = UUID.randomUUID()
    private val wine = UUID.randomUUID()
    private val cake = UUID.randomUUID()

    /** Dishoom, 7 Nov 2026: Pasta £30.00 (Sam), 2 × Wine £20.00 (You have one, one unclaimed), Cake £10.00 (unclaimed). Sam paid. */
    private fun bill(
        mode: BillMode = BillMode.ONE_PAID,
        payer: UUID? = null,
    ): BillSnapshot =
        BillSnapshot(
            id = UUID.randomUUID(),
            merchant = "Dishoom",
            billDate = "2026-11-07",
            currency = "GBP",
            mode = mode,
            payerParticipantId = payer ?: sam,
            createdAt = Instant.ofEpochSecond(1_800_000_000),
            participants =
                listOf(
                    BillSnapshot.Participant(sam, BillSnapshot.Participant.Kind.Member("sam-id"), "Samuel", 0),
                    BillSnapshot.Participant(me, BillSnapshot.Participant.Kind.Me, null, 1),
                    BillSnapshot.Participant(jo, BillSnapshot.Participant.Kind.Guest, "Jo", 2),
                ),
            lines =
                listOf(
                    BillSnapshot.Line(pasta, "Pasta", 1, null, 3000, 0),
                    BillSnapshot.Line(wine, "Wine", 2, 1000, 2000, 1),
                    BillSnapshot.Line(cake, "Cake", 1, null, 1000, 2),
                ),
            claims = listOf(BillMath.Claim(pasta, sam, U), BillMath.Claim(wine, me, U)),
        )

    private val names get() = BillNames(mapOf("SAM-ID" to "Sam"), null)

    @Test
    fun `names follow the rules`() {
        val bill = bill()
        assertEquals("Sam", names.name(bill.participants[0]), "the list's name beats the stamped one, ids compare in lowercase")
        assertEquals("You", names.name(bill.participants[1]))
        assertEquals("Jo", names.name(bill.participants[2]))
        assertEquals("Samuel", BillNames(emptyMap(), null).name(bill.participants[0]), "without a list name, the stamped one")
        val former = BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Former, "Gone", 3)
        assertEquals("Former member", names.name(former))
        val asSam = BillNames(emptyMap(), "Sam-ID")
        assertEquals("You", asSam.name(bill.participants[0]), "a member whose id is the device user's is You")
        assertEquals(sam, asSam.ordered(bill).first().id, "the device user's place is listed first")
        assertEquals(
            "Guest",
            names.name(BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Guest, "  ", 4)),
            "a guest with no name",
        )
    }

    @Test
    fun `claimers and unclaimed read for the row`() {
        val bill = bill().let { it.copy(claims = it.claims + BillMath.Claim(wine, sam, U / 2)) }
        val context = BillRowContext(bill, names, gb)
        assertEquals("You 1 · Sam ½", context.claimers(wine), "you first, as the design shows it")
        assertEquals(U / 2, context.unclaimedParts(wine))
        assertEquals("½", BillText.units(context.unclaimedParts(wine), gb))
        assertEquals(0L, context.unclaimedParts(pasta))
        assertEquals(U, context.unclaimedParts(cake))
        assertTrue(context.claimers(cake).isEmpty())
    }

    /**
     * iOS's `.abbreviated` date (the yMMMd skeleton), not java's numeric MEDIUM ("07.11.2026"). Pinned here for the JVM; ART
     * (API 26+) builds the same text from the same `getLocalizedDateTimePattern`, which `:compat:device` runs this test against.
     */
    @Test
    fun `the date is abbreviated as iOS writes it in each language`() {
        assertEquals("7 Nov 2026", BillDates.text("2026-11-07", Locale.UK))
        assertEquals("Nov 7, 2026", BillDates.text("2026-11-07", Locale.US))
        assertEquals("7. Nov. 2026", BillDates.text("2026-11-07", Locale.GERMANY))
        assertEquals("7 nov. 2026", BillDates.text("2026-11-07", Locale.FRANCE))
        assertEquals("2026年11月7日", BillDates.text("2026-11-07", Locale.JAPAN))
    }

    @Test
    fun `the date round trips as a calendar day`() {
        assertEquals(LocalDate.of(2026, 11, 7), BillDates.date("2026-11-07"))
        assertEquals("2026-11-07", BillDates.string(LocalDate.of(2026, 11, 7)))
        assertEquals("7 Nov 2026", BillDates.text("2026-11-07", gb))
        assertNull(BillDates.text(null, gb))
        assertNull(BillDates.date("2026-02-30"), "not a real day")
        assertNull(BillDates.string(LocalDate.of(1969, 12, 31)), "before the first day a bill can have")
        assertEquals("1970-01-01", BillDates.string(BillDates.EARLIEST))
    }

    @Test
    fun `the pick banner shows the newest unpicked open bill`() {
        val old = bill().copy(claims = emptyList(), createdAt = Instant.ofEpochSecond(1_700_000_000))
        val new = old.copy(id = UUID.randomUUID(), createdAt = Instant.ofEpochSecond(1_800_000_000))
        assertEquals(new.id, BillText.billToPick(listOf(old, new), null, emptySet())?.id, "the newest")
        assertEquals(old.id, BillText.billToPick(listOf(old, new), null, setOf(new.id))?.id, "a dismissed one is skipped")
        val picked = new.copy(claims = listOf(BillMath.Claim(pasta, me, U)))
        assertNull(BillText.billToPick(listOf(picked), null, emptySet()), "once you've picked something")
        assertNull(BillText.billToPick(listOf(new.copy(status = BillStatus.CLOSED)), null, emptySet()))
        val notOn = new.copy(participants = new.participants.filter { it.id != me })
        assertNull(BillText.billToPick(listOf(notOn), null, emptySet()), "not on the bill")
        assertEquals(notOn.id, BillText.billToPick(listOf(notOn), "SAM-ID", emptySet())?.id, "a member, by lowercase id")
        assertNull(BillText.billToPick(listOf(new.copy(lines = emptyList())), null, emptySet()), "a bill with no lines has nothing to pick")
    }

    // M9.10: "I didn't have any" (docs/plans/designs/M9d-grocery-splits-optout-price.md §2.5). iOS: BillPresentationTests.swift:196-325 (hadNoneShowsOnTheRowAndInVoiceOver,
    // nobodyHadThisWhenEveryoneSaysSo, theNoneControlShowsOnlyForPlacesYouMayMark, pickBannerHidesOnceYouSayYouHadNone,
    // splitRestMessageSaysWhoIsLeftOutAndWhatStays, splitTheRestHidesWhenItWouldChangeNothing); the words are BillSentencesTest's.

    private fun BillSnapshot.marking(
        line: UUID,
        vararg people: UUID,
    ): BillSnapshot = copy(hadNone = hadNone + people.map { BillMath.LinePerson(line, it) })

    @Test
    fun `had none shows on the row and in TalkBack`() {
        // Cake: Jo and You said so. Wine: a stale mark of yours beside your share, which a claim voids.
        val bill = bill().marking(cake, jo, me).marking(wine, me)
        val context = BillRowContext(bill, names, gb)
        assertEquals(listOf("You", "Jo"), context.hadNoneNames(cake), "names.ordered order: you first, then by position")
        assertEquals(HadNoneCaption(listOf("You", "Jo"), nobodyHadThis = false), context.hadNoneCaption(cake))
        assertTrue(context.hadNoneNames(wine).isEmpty(), "a claim voids the mark")
        assertNull(context.hadNoneCaption(wine))
        assertNull(context.hadNoneCaption(pasta))
        assertTrue(context.isMarked(me, cake))
        assertTrue(!context.isMarked(sam, cake))
        val gone = bill.copy(participants = bill.participants.filter { it.id != jo })
        assertEquals(listOf("You"), BillRowContext(gone, names, gb).hadNoneNames(cake), "a mark by someone who left is ignored")
    }

    @Test
    fun `nobody had this when everyone says so`() {
        var bill = bill().marking(cake, sam, me)
        val some = BillRowContext(bill, names, gb)
        assertTrue(!some.allHadNone(cake))
        assertEquals(HadNoneCaption(listOf("You", "Sam"), nobodyHadThis = false), some.hadNoneCaption(cake))
        bill = bill.marking(cake, jo)
        val all = BillRowContext(bill, names, gb)
        assertTrue(all.allHadNone(cake))
        assertEquals(HadNoneCaption(listOf("You", "Sam", "Jo"), nobodyHadThis = true), all.hadNoneCaption(cake))
        assertTrue(!all.allHadNone(wine), "no marks on the wine")
        // A line with nothing to take (no valid quantity) has no parts left, so there is no "nobody had this" to warn about.
        val blank = UUID.randomUUID()
        bill = bill.copy(lines = bill.lines + BillSnapshot.Line(blank, "Blank", 0, null, 0, 3)).marking(blank, sam, me, jo)
        assertEquals(
            HadNoneCaption(listOf("You", "Sam", "Jo"), nobodyHadThis = false),
            BillRowContext(bill, names, gb).hadNoneCaption(blank),
        )
        assertTrue(
            !BillRowContext(bill.copy(participants = emptyList()), names, gb).allHadNone(cake),
            "nobody on the bill is not everybody",
        )
    }

    @Test
    fun `the None control shows only for places you may mark`() {
        var bill = bill()
        val context = BillRowContext(bill, names, gb)
        val pastaLine = bill.lines[0]
        val wineLine = bill.lines[1]
        val cakeLine = bill.lines[2]
        // Parts left: the capsule and the menu.
        assertEquals(NoneState(isOn = false, showsCapsule = true, name = null), context.noneState(cakeLine, me, canMark = true))
        assertEquals("Jo", context.noneState(cakeLine, jo, canMark = true)?.name, "a manager marking a guest")
        assertNull(context.noneState(cakeLine, null, canMark = true)?.name, "not on the bill yet: their own")
        assertNotNull(context.noneState(cakeLine, null, canMark = true))
        // Not markable by me (a member, the extras probe, a closed bill's store): nothing.
        assertNull(context.noneState(cakeLine, sam, canMark = false))
        // Fully claimed by someone else: the menu entry only.
        assertEquals(NoneState(isOn = false, showsCapsule = false, name = null), context.noneState(pastaLine, me, canMark = true))
        // Holding parts of the line: nothing (the tap already says what you had).
        assertNull(context.noneState(wineLine, me, canMark = true))
        assertNull(context.noneState(pastaLine, sam, canMark = true))
        // Marked: on, and the capsule stays even with nothing left to take.
        bill = bill.marking(pastaLine.id, me)
        val marked = BillRowContext(bill, names, gb)
        assertEquals(NoneState(isOn = true, showsCapsule = true, name = null), marked.noneState(pastaLine, me, canMark = true))
        assertEquals(false, marked.noneState(pastaLine, jo, canMark = true)?.isOn)
        // A closed bill is read-only; captions still show.
        val closed = BillRowContext(bill.copy(status = BillStatus.CLOSED), names, gb)
        assertNull(closed.noneState(cakeLine, me, canMark = true))
        assertEquals(listOf("You"), closed.hadNoneCaption(pastaLine.id)?.names, "captions still show")
    }

    @Test
    fun `the pick banner hides once you say you had none`() {
        val bill = bill().copy(claims = emptyList())
        assertEquals(bill.id, BillText.billToPick(listOf(bill), null, emptySet())?.id)
        assertEquals(
            bill.id,
            BillText.billToPick(listOf(bill.marking(cake, jo)), null, emptySet())?.id,
            "someone else's mark doesn't count",
        )
        val mine = bill.marking(cake, me)
        assertNull(BillText.billToPick(listOf(mine), null, emptySet()), "saying you had none counts as having looked")
        val gone = mine.copy(lines = mine.lines.filter { it.id != cake })
        assertEquals(bill.id, BillText.billToPick(listOf(gone), null, emptySet())?.id, "a mark on a removed line counts for nothing")
        val voided = bill.copy(claims = listOf(BillMath.Claim(cake, me, U))).marking(cake, me)
        assertNull(BillText.billToPick(listOf(voided), null, emptySet()), "a claim beats the mark, and is itself a pick")
    }

    @Test
    fun `the split the rest message says who is left out and what stays`() {
        // £10.00 of wine and £10.00 of cake unclaimed.
        fun facts(bill: BillSnapshot) = BillText.splitRestFacts(bill, bill.result)
        var bill = bill()
        assertEquals(SplitRestFacts(shared = 2000, leavesOut = false, stillUnclaimed = 0), facts(bill))
        bill = bill.marking(pasta, me) // the pasta is fully claimed: this mark leaves nobody out of anything
        assertEquals(SplitRestFacts(2000, leavesOut = false, stillUnclaimed = 0), facts(bill), "a mark on a taken line says nothing")
        bill = bill.marking(cake, me)
        assertEquals(SplitRestFacts(2000, leavesOut = true, stillUnclaimed = 0), facts(bill))
        bill = bill.marking(cake, sam, jo)
        assertEquals(
            SplitRestFacts(1000, leavesOut = true, stillUnclaimed = 1000),
            facts(bill),
            "the cake nobody had stays, the wine is shared",
        )
        val stale = bill().marking(wine, me) // you hold a share of the wine: the mark is void
        assertEquals(SplitRestFacts(2000, leavesOut = false, stillUnclaimed = 0), facts(stale), "only counted marks change the words")
    }

    @Test
    fun `split the rest hides when it would change nothing`() {
        var bill = bill()
        assertTrue(BillText.offersSplitTheRest(bill, manages = true))
        assertTrue(!BillText.offersSplitTheRest(bill, manages = false), "managers only")
        assertTrue(!BillText.offersSplitTheRest(bill.copy(status = BillStatus.CLOSED), manages = true))
        val settled = bill.copy(claims = bill.claims + BillMath.Claim(wine, sam, U) + BillMath.Claim(cake, sam, U))
        assertTrue(!BillText.offersSplitTheRest(settled, manages = true), "nothing unclaimed")
        // You hold a share of the wine, so your own mark is void: you can still take the rest.
        bill = bill.marking(wine, me, sam, jo).marking(cake, me, sam, jo)
        assertTrue(BillText.offersSplitTheRest(bill, manages = true), "the rest of the wine is still yours to take")
        bill = bill.copy(claims = bill.claims.filter { it.lineId != wine })
        assertTrue(!BillText.offersSplitTheRest(bill, manages = true), "parts are left but everyone had none: nothing would change")
        bill = bill.marking(wine, jo).copy(hadNone = bill.hadNone - BillMath.LinePerson(cake, jo))
        assertTrue(BillText.offersSplitTheRest(bill, manages = true), "one person didn't say so: the cake is shared again")
    }

    // S5: the rows, from one pass

    /** The per-row computation the screen used before the index, kept as the reference. */
    private fun referenceUnclaimed(
        bill: BillSnapshot,
        line: UUID,
    ): Long {
        if (bill.problems.any { it is BillMath.Problem.Overclaimed && it.lineId == line }) {
            return bill.line(line)?.let { it.quantity * U } ?: 0L
        }
        return BillMath.available(UUID.randomUUID(), line, bill.input)
    }

    private fun referenceClaimers(
        bill: BillSnapshot,
        line: UUID,
        names: BillNames,
    ): String =
        names
            .ordered(bill)
            .mapNotNull { person ->
                val parts = bill.parts(person.id, line)
                if (parts > 0) "${names.name(person)} ${BillText.units(parts, gb)}" else null
            }.joinToString(" · ")

    @Test
    fun `the rows from one pass match the per row computation on random bills`() {
        var seed = -7046029254386353131L

        fun next(bound: Int): Int {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 33) % bound).toInt()
        }
        for (round in 0 until 60) {
            val participants =
                (0 until 1 + next(7)).map { i ->
                    val kind =
                        when {
                            i == 0 -> BillSnapshot.Participant.Kind.Me
                            i % 3 == 0 -> BillSnapshot.Participant.Kind.Guest
                            else -> BillSnapshot.Participant.Kind.Member("u$i")
                        }
                    BillSnapshot.Participant(UUID.randomUUID(), kind, "P$i", next(5))
                }
            val lines =
                (0 until 1 + next(9)).map { i ->
                    BillSnapshot.Line(
                        UUID.randomUUID(),
                        "L$i",
                        longArrayOf(1, 1, 2, 3, 5, 0, 1000)[next(7)],
                        null,
                        100L * (1 + next(30)),
                        next(4),
                    )
                }
            val claims =
                (0 until next(40)).map {
                    val line = if (next(12) == 0) UUID.randomUUID() else lines[next(lines.size)].id
                    val who = if (next(12) == 0) UUID.randomUUID() else participants[next(participants.size)].id
                    BillMath.Claim(line, who, longArrayOf(0, -5, U, U / 2, U / 3, 2 * U, 3 * U)[next(7)])
                }
            val bill = BillSnapshot(id = UUID.randomUUID(), participants = participants, lines = lines, claims = claims)
            val names = BillNames(mapOf("u1" to "Una", "u2" to "Ed"), if (round % 2 == 0) "u1" else null)
            val context = BillRowContext(bill, names, gb)
            val target = participants[next(participants.size)].id
            for (line in lines) {
                assertEquals(referenceUnclaimed(bill, line.id), context.unclaimedParts(line.id), "round $round unclaimed")
                assertEquals(referenceClaimers(bill, line.id, names), context.claimers(line.id), "round $round claimers")
                assertEquals(bill.parts(target, line.id), context.parts(target, line.id), "round $round parts")
            }
        }
    }

    @Test
    fun `a full redraws row data at the caps takes well under a second`() {
        val participants = (0 until 50).map { BillSnapshot.Participant(UUID.randomUUID(), BillSnapshot.Participant.Kind.Guest, "G$it", it) }
        val lines = (0 until 300).map { BillSnapshot.Line(UUID.randomUUID(), "L$it", 50, null, 1000, it) }
        val claims = lines.flatMap { line -> participants.map { BillMath.Claim(line.id, it.id, U) } }
        val bill = BillSnapshot(id = UUID.randomUUID(), participants = participants, lines = lines, claims = claims)
        assertEquals(15_000, bill.claims.size)
        val target = participants[0].id
        val start = System.nanoTime()
        var sink = 0
        val context = BillRowContext(bill, BillNames(), gb)
        for (line in lines) {
            sink += if (context.unclaimedParts(line.id) > 0) 1 else 0
            sink += context.claimers(line.id).length
            sink += context.parts(target, line.id).toInt()
        }
        val elapsedMillis = (System.nanoTime() - start) / 1_000_000
        assertTrue(elapsedMillis < 500, "took $elapsedMillis ms ($sink)")
        assertNotNull(context)
    }
}
