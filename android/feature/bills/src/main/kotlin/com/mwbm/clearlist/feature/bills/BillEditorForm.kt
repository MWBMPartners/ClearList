package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.data.GrocerySplitPrepared
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillNames
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

// What the bill editor holds while it is open (holiday plan M7, docs/plans/designs/M7-bills.md §5.4): the amounts as the text
// typed, the people as toggles. Pure, so the editor's rules (which amounts parse, the totals under the lines, who is on the bill
// and who paid) are tested without a screen. [draft] turns it back into the [BillDraft] the stores save. A port of iOS
// `BillEditorForm` (UtilitiesBillEditorForm.swift).

/** The Qty field's text (iOS `TextField("Qty", value:)` with `min(max($0, 1), 999)`, ViewsBillEditorView.swift:238-241). */
public object BillQuantity {
    /** The quantity [typed] means, 1…999 (any digits, however many), or null when it is cleared and so unchanged. */
    public fun parse(typed: String): Int? {
        val digits = typed.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        val number = digits.toBigInteger()
        return when {
            number < java.math.BigInteger.ONE -> 1
            number > MAX.toBigInteger() -> MAX
            else -> number.toInt()
        }
    }

    private const val MAX = 999
}

/** Amounts as editable text: the digits and the locale's decimal mark, no grouping (iOS `BillAmountText`, :14-26). */
public object BillAmountText {
    /** [minor] of [code] as typed ("12.50", "1500" for yen); empty for 0 when [blankZero]. */
    public fun plain(
        minor: Long,
        code: String,
        locale: Locale = Locale.getDefault(),
        blankZero: Boolean = false,
    ): String {
        if (minor == 0L && blankZero) return ""
        val places = MinorUnits.exponent(code)
        if (places <= 0) return minor.toString()
        var scale = 1L
        repeat(places) { scale *= 10 }
        val fraction = (minor % scale).toString()
        val padded = "0".repeat(places - fraction.length) + fraction
        return "${minor / scale}${DecimalFormatSymbols.getInstance(locale).decimalSeparator}$padded"
    }
}

public data class BillEditorForm(
    val source: BillSource = BillSource.MANUAL,
    /** The grocery receipt this bill splits (M9.9): the editor then has Who Had What. */
    val receiptId: UUID? = null,
    /** What the grocery split matched to the list (Who Had What's footer); null on any other bill. */
    val grocery: GrocerySplitPrepared.GroceryNote? = null,
    val merchant: String = "",
    val date: LocalDate? = null,
    val currency: String = "GBP",
    val currencyFromReceipt: Boolean = false,
    val lines: List<Line> = emptyList(),
    val serviceText: String = "",
    val tipText: String = "",
    val taxText: String = "",
    val discountText: String = "",
    val serviceSplit: BillSplit = BillSplit.PRO_RATA,
    val tipSplit: BillSplit = BillSplit.PRO_RATA,
    val taxSplit: BillSplit = BillSplit.PRO_RATA,
    val discountSplit: BillSplit = BillSplit.PRO_RATA,
    val taxIncludedMinor: Long? = null,
    val receiptTotalMinor: Long? = null,
    val mode: BillMode = BillMode.ONE_PAID,
    val payer: Person.Key = Person.Key.Me,
    val people: List<Person> = emptyList(),
    /** A saved bill as this form was loaded from it: what "the user's own changes" are measured against. */
    val baseline: Baseline? = null,
) {
    public data class Line(
        val id: UUID = UUID.randomUUID(),
        val name: String = "",
        val quantity: Int = 1,
        val totalText: String = "",
        /** The price of one from the scan, kept while it still agrees with the total. */
        val unitPriceMinor: Long? = null,
        /**
         * Who had it, on a grocery split (Who Had What): kept as chosen, so taking someone off the bill and putting them back brings
         * their lines back; [assignees] is who still counts.
         */
        val assigned: List<Person.Key> = emptyList(),
    )

    /** What a Who Had What row says (iOS `assignmentText`, UtilitiesBillEditorForm.swift:311-319); the screen puts it in words. */
    public sealed interface Assignment {
        public data object Unclaimed : Assignment

        public data class One(
            val name: String,
        ) : Assignment

        public data class Two(
            val first: String,
            val second: String,
        ) : Assignment

        /** Three or more people. */
        public data class Shared(
            val count: Int,
        ) : Assignment
    }

    public data class Person(
        val key: Key,
        val name: String,
        val included: Boolean = true,
        /** The place on the bill, when it is already saved. */
        val participantId: UUID? = null,
        val hasClaims: Boolean = false,
        /** A guest already on the bill: keyed by its place, so two guests with one name stay two people. */
        val isSavedGuest: Boolean = false,
    ) {
        public sealed interface Key {
            public data object Me : Key

            public data class Member(
                val userId: String,
            ) : Key

            public data class Guest(
                val name: String,
            ) : Key

            /** A place already on the bill that has no account any more. */
            public data class Place(
                val id: UUID,
            ) : Key

            public companion object {
                /** The key of a store's person (a grocery draft's claimant; iOS `Key.init(_ person: BillPerson)`, :61-67). */
                public fun of(person: BillPerson): Key =
                    when (person) {
                        BillPerson.Me -> Me
                        is BillPerson.Member -> Member(person.userId.lowercase())
                        is BillPerson.Guest -> Guest(person.name)
                    }
            }
        }

        val isGuest: Boolean get() = key is Key.Guest || isSavedGuest
        val isMe: Boolean get() = key == Key.Me

        /** The store's name for this person; null for a place that no longer has an account. */
        val person: BillPerson?
            get() =
                when (val key = key) {
                    Key.Me -> BillPerson.Me
                    is Key.Member -> BillPerson.Member(key.userId)
                    is Key.Guest -> BillPerson.Guest(key.name)
                    is Key.Place -> null
                }
    }

    public data class Baseline(
        val bill: BillSnapshot,
        /** The key each of the bill's places has in [people]. */
        val keys: Map<UUID, Person.Key>,
        /** Who the form showed as the payer when it was loaded (null: everyone pays at the table). */
        val payerKey: Person.Key?,
    )

    // Amounts

    /** [text] as minor units; empty is 0, and text that is not an amount is null. */
    public fun minor(
        text: String,
        locale: Locale = Locale.getDefault(),
    ): Long? {
        val trimmed = SwiftText.trimmed(text)
        return if (trimmed.isEmpty()) 0L else MinorUnits.parse(trimmed, currency, locale)
    }

    /** Whether every amount typed is an amount. */
    public fun amountsParse(locale: Locale = Locale.getDefault()): Boolean =
        (listOf(serviceText, tipText, taxText, discountText) + lines.map { it.totalText }).all { minor(it, locale) != null }

    /** The lines that count: the ones with a name. */
    val namedLines: List<Line> get() = lines.filter { SwiftText.trimmed(it.name).isNotEmpty() }

    /** The maths' view of the form (nobody on it): for the totals under the lines and their warnings. */
    public fun input(locale: Locale = Locale.getDefault()): BillMath.Input =
        BillMath.Input(
            billId = UUID.randomUUID(),
            participants = emptyList(),
            lines =
                namedLines.mapIndexed { index, line ->
                    BillMath.Line(line.id, index, line.quantity.toLong(), minor(line.totalText, locale) ?: 0L)
                },
            claims = emptyList(),
            service = BillMath.Extra(minor(serviceText, locale) ?: 0L, serviceSplit),
            tip = BillMath.Extra(minor(tipText, locale) ?: 0L, tipSplit),
            tax = BillMath.Extra(minor(taxText, locale) ?: 0L, taxSplit),
            discount = BillMath.Extra(minor(discountText, locale) ?: 0L, discountSplit),
            receiptTotalMinor = receiptTotalMinor,
        )

    /** The problems worth showing in the editor (nobody being on the bill is shown by the people section). */
    public fun problems(locale: Locale = Locale.getDefault()): List<BillMath.Problem> =
        BillMath.problems(input(locale)).filter { it != BillMath.Problem.NoParticipants }

    public fun linesTotal(locale: Locale = Locale.getDefault()): Long = input(locale).lines.sumOf { it.totalMinor }

    /** Σ lines + extras − the discount (at most the lines); null when too large. */
    public fun billTotal(locale: Locale = Locale.getDefault()): Long? = BillMath.billTotal(input(locale))

    /** Whether Save Bill is on: at least one named line, every amount an amount, nothing too large. */
    public fun canSave(locale: Locale = Locale.getDefault()): Boolean =
        namedLines.isNotEmpty() && !hasTooManyLines && amountsParse(locale) && BillMath.Problem.TooLarge !in problems(locale)

    /** More named lines than a bill can have (typing never cuts them silently; the editor says so). */
    val hasTooManyLines: Boolean get() = namedLines.size > ServerBounds.BILL_MAX_LINES

    /** Replaces any amount typed past the bound by the bound itself, so the field shows what is used. */
    public fun clampingOversizedAmounts(locale: Locale = Locale.getDefault()): BillEditorForm {
        fun clamp(text: String): String {
            val parsed = MinorUnits.parseChecked(SwiftText.trimmed(text), currency, locale)
            return if (parsed != null && parsed.clamped) BillAmountText.plain(parsed.minor, currency, locale) else text
        }
        return copy(
            serviceText = clamp(serviceText),
            tipText = clamp(tipText),
            taxText = clamp(taxText),
            discountText = clamp(discountText),
            lines = lines.map { it.copy(totalText = clamp(it.totalText)) },
        )
    }

    // Out

    /** The draft to save (the store bounds it again). */
    public fun draft(locale: Locale = Locale.getDefault()): BillDraft =
        BillDraft(
            currency = currency,
            source = source,
            currencyFromReceipt = currencyFromReceipt,
            merchant = merchant,
            billDate = date?.let(BillDates::string),
            receiptId = receiptId,
            lines =
                namedLines.map { line ->
                    val total = minor(line.totalText, locale) ?: 0L
                    val quantity = line.quantity.toLong()
                    // The scan's price of one stays only while it still adds up to the total.
                    val unit = line.unitPriceMinor?.takeIf { it * quantity == total }
                    BillDraft.Line(line.id, line.name, quantity, unit, total, claimants = assignees(line).mapNotNull { it.person })
                },
            service = BillMath.Extra(minor(serviceText, locale) ?: 0L, serviceSplit),
            tip = BillMath.Extra(minor(tipText, locale) ?: 0L, tipSplit),
            tax = BillMath.Extra(minor(taxText, locale) ?: 0L, taxSplit),
            discount = BillMath.Extra(minor(discountText, locale) ?: 0L, discountSplit),
            taxIncludedMinor = taxIncludedMinor,
            receiptTotalMinor = receiptTotalMinor,
        )

    // Who had what (a grocery split, M9.9; iOS :299-341)

    /** Whether this is a grocery split: its lines were pre-claimed from the list's items, and Who Had What shows. */
    val isGrocerySplit: Boolean get() = receiptId != null

    /**
     * Whether a new bill holds anything its user would lose by closing the editor (iOS `hasEntries`,
     * UtilitiesBillEditorForm.swift): a scan (it cost one of the month's reads), a line with a name or an amount, a merchant,
     * or a guest they added.
     */
    val hasEntries: Boolean
        get() {
            val typed = lines.any { it.name.isNotBlank() || it.totalText.isNotBlank() }
            return source == BillSource.SCAN || merchant.isNotBlank() || people.any { it.isGuest } || typed
        }

    /**
     * Who has [line] now: the people it was given to who are still on the bill, in the people's order. A person taken off the bill (or a
     * guest removed) leaves their lines unclaimed.
     */
    public fun assignees(line: Line): List<Person> = included.filter { it.key in line.assigned }

    /** What [line]'s row says: nobody, one person, two, or three or more. */
    public fun assignment(line: Line): Assignment {
        val people = assignees(line)
        return when (people.size) {
            0 -> Assignment.Unclaimed
            1 -> Assignment.One(people[0].name)
            2 -> Assignment.Two(people[0].name, people[1].name)
            else -> Assignment.Shared(people.size)
        }
    }

    /** Gives [lineId] to [keys] alone (empty: unclaimed). Keys of people not on the bill are ignored. */
    public fun assigning(
        lineId: UUID,
        keys: List<Person.Key>,
    ): BillEditorForm {
        val onBill = included.mapTo(HashSet()) { it.key }
        return copy(lines = lines.map { if (it.id == lineId) it.copy(assigned = keys.filter { key -> key in onBill }) else it })
    }

    /** Gives [lineId] to everyone on the bill. */
    public fun assigningEveryone(lineId: UUID): BillEditorForm = assigning(lineId, included.map { it.key })

    /** Whether the menu's checkmark sits on [person]: they alone have the line. */
    public fun isOnlyAssignee(
        person: Person,
        line: Line,
    ): Boolean = assignees(line).let { it.size == 1 && it[0].key == person.key }

    /** Whether the menu's checkmark sits on Everyone: all of the bill's people have the line. */
    public fun isEveryoneAssigned(line: Line): Boolean = assignees(line).let { it.isNotEmpty() && it.size == included.size }

    // People

    val included: List<Person> get() = people.filter { it.included }

    /** The people to save a new bill with. The device's user is always on it. */
    val billPeople: List<BillPerson> get() = included.mapNotNull { it.person }

    /** Adds a guest by name (bounded), unless someone by that name is already there; true when it was added. */
    public fun addingGuest(name: String): Pair<BillEditorForm, Boolean> {
        val bounded = ServerBounds.billText(name, ServerBounds.BILL_GUEST_NAME_LENGTH) ?: return this to false
        val index = people.indexOfFirst { it.isGuest && it.name.equals(bounded, ignoreCase = true) }
        if (index >= 0) return copy(people = people.mapIndexed { i, p -> if (i == index) p.copy(included = true) else p }) to false
        return copy(people = people + Person(Person.Key.Guest(bounded), bounded)) to true
    }

    /** The payer to save: the chosen one if they are on the bill, else the device's user. */
    val effectivePayer: Person.Key
        get() =
            if (included.any { it.key == payer }) {
                payer
            } else {
                included.firstOrNull { it.isMe }?.key ?: included.firstOrNull()?.key ?: Person.Key.Me
            }

    public companion object {
        /** The form for a scan's (or an empty) draft. */
        public fun of(
            draft: BillDraft,
            people: List<Person> = emptyList(),
            locale: Locale = Locale.getDefault(),
            grocery: GrocerySplitPrepared.GroceryNote? = null,
        ): BillEditorForm =
            BillEditorForm(
                source = draft.source,
                receiptId = draft.receiptId,
                grocery = if (draft.receiptId == null) null else grocery,
                merchant = draft.merchant.orEmpty(),
                date = BillDates.date(draft.billDate),
                currency = draft.currency,
                currencyFromReceipt = draft.currencyFromReceipt,
                lines =
                    draft.lines.map {
                        Line(
                            it.id,
                            it.name,
                            it.quantity.toInt(),
                            BillAmountText.plain(it.totalMinor, draft.currency, locale),
                            it.unitPriceMinor,
                            it.claimants.map(Person.Key::of),
                        )
                    },
                serviceText = BillAmountText.plain(draft.service.amountMinor, draft.currency, locale, blankZero = true),
                tipText = BillAmountText.plain(draft.tip.amountMinor, draft.currency, locale, blankZero = true),
                taxText = BillAmountText.plain(draft.tax.amountMinor, draft.currency, locale, blankZero = true),
                discountText = BillAmountText.plain(draft.discount.amountMinor, draft.currency, locale, blankZero = true),
                serviceSplit = draft.service.split,
                tipSplit = draft.tip.split,
                taxSplit = draft.tax.split,
                discountSplit = draft.discount.split,
                taxIncludedMinor = draft.taxIncludedMinor,
                receiptTotalMinor = draft.receiptTotalMinor,
                people = people,
            )

        /** The form for a saved bill (edit mode): its lines, its people, and [others] (list members not on it, off). */
        public fun of(
            bill: BillSnapshot,
            names: BillNames,
            others: List<Person> = emptyList(),
            locale: Locale = Locale.getDefault(),
        ): BillEditorForm {
            val existing =
                names.ordered(bill).map { place ->
                    val key: Person.Key =
                        when (val kind = place.kind) {
                            BillSnapshot.Participant.Kind.Me -> Person.Key.Me
                            is BillSnapshot.Participant.Kind.Member ->
                                if (names.isMe(
                                        place,
                                    )
                                ) {
                                    Person.Key.Me
                                } else {
                                    Person.Key.Member(kind.userId)
                                }
                            BillSnapshot.Participant.Kind.Guest, BillSnapshot.Participant.Kind.Former -> Person.Key.Place(place.id)
                        }
                    Person(
                        key,
                        names.name(place),
                        included = true,
                        participantId = place.id,
                        hasClaims = bill.claims.any { it.participantId == place.id && it.parts > 0 },
                        isSavedGuest = place.kind == BillSnapshot.Participant.Kind.Guest,
                    )
                }
            val present = existing.mapTo(HashSet()) { it.key }
            val people = existing + others.filter { it.key !in present }.map { it.copy(included = false) }
            val payer = bill.payerParticipantId?.let { id -> existing.firstOrNull { it.participantId == id }?.key } ?: Person.Key.Me
            val keys = existing.mapNotNull { person -> person.participantId?.let { it to person.key } }.toMap()
            val form =
                BillEditorForm(
                    source = bill.source,
                    merchant = bill.merchant.orEmpty(),
                    date = BillDates.date(bill.billDate),
                    currency = bill.currency,
                    currencyFromReceipt = true,
                    lines =
                        BillSnapshot.sortedLines(bill.lines).map {
                            Line(
                                it.id,
                                it.name,
                                it.quantity.toInt(),
                                BillAmountText.plain(it.totalMinor, bill.currency, locale),
                                it.unitPriceMinor,
                            )
                        },
                    serviceText = BillAmountText.plain(bill.service.amountMinor, bill.currency, locale, blankZero = true),
                    tipText = BillAmountText.plain(bill.tip.amountMinor, bill.currency, locale, blankZero = true),
                    taxText = BillAmountText.plain(bill.tax.amountMinor, bill.currency, locale, blankZero = true),
                    discountText = BillAmountText.plain(bill.discount.amountMinor, bill.currency, locale, blankZero = true),
                    serviceSplit = bill.service.split,
                    tipSplit = bill.tip.split,
                    taxSplit = bill.tax.split,
                    discountSplit = bill.discount.split,
                    receiptTotalMinor = bill.receiptTotalMinor,
                    mode = bill.mode,
                    payer = payer,
                    people = people,
                )
            return form.copy(
                baseline = Baseline(bill, keys, if (form.mode == BillMode.ONE_PAID) form.effectivePayer else null),
            )
        }
    }
}
