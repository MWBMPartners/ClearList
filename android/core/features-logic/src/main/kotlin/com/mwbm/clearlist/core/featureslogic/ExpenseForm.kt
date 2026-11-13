package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import java.util.Locale
import java.util.UUID

// The Add Expense and recurring-bill editors' form state (holiday plan M8, docs/plans/designs/M8-balances.md §9.5, §9.7): who's in
// the split with their shares, who paid, what each owes, and the value the stores save. A port of iOS's UtilitiesExpenseForm.swift
// (with T8's `weights(recovering:)`), pure, with immutable updates where iOS mutates in place.

/** iOS `ExpenseForm` (UtilitiesExpenseForm.swift:12-158). */
public data class ExpenseForm(
    val name: String = "",
    val amountText: String = "",
    val currency: String,
    /** "yyyy-MM-dd". */
    val date: String,
    val payer: BillPerson = BillPerson.Me,
    val people: List<Person>,
    val byShares: Boolean = false,
    /** Guests the user added in this form (they can be removed again). */
    val addedGuests: Set<BillPerson> = emptySet(),
    /** The locale the amount is typed in. */
    val locale: Locale = Locale.getDefault(),
) {
    public data class Person(
        val key: BillPerson,
        val name: String,
        val included: Boolean = true,
        /** 1-99 ("By Shares"). */
        val shares: Long = 1,
    ) {
        val isGuest: Boolean get() = key is BillPerson.Guest
    }

    /** Everyone included, in order. */
    val included: List<Person> get() = people.filter { it.included }

    /** The amount typed, in minor units of the currency (null when it isn't an amount). */
    val amountMinor: Long? get() = MinorUnits.parse(amountText, currency, locale)

    /** The value the stores save; null while the amount isn't one. */
    public fun expense(lineId: UUID = UUID.randomUUID()): QuickExpense? {
        val amount = amountMinor ?: return null
        val split = included
        return QuickExpense(
            name = name,
            amountMinor = amount,
            currency = currency,
            date = date,
            payer = effectivePayer,
            people = split.map { it.key },
            weights = if (byShares) split.map { it.shares } else null,
            lineId = lineId,
        )
    }

    /** What stops it saving: the expense's problems, or a missing amount. */
    public fun problems(): List<QuickExpense.Problem> {
        val expense =
            expense()
                ?: return listOf(QuickExpense.Problem.AMOUNT) + if (included.isEmpty()) listOf(QuickExpense.Problem.PEOPLE) else emptyList()
        return expense.validate()
    }

    /** The payer to save: the chosen one when they're on the form, else the device's user. */
    val effectivePayer: BillPerson?
        get() =
            if (people.any { it.key == payer }) {
                payer
            } else {
                (
                    people.firstOrNull { it.key == BillPerson.Me }?.key
                        ?: people.firstOrNull()?.key
                )
            }

    /** Adds a guest (bounded as every guest name); someone with that name already there is included instead. */
    public fun addingGuest(guest: String): Pair<ExpenseForm, Boolean> {
        val bounded = ServerBounds.billText(guest, ServerBounds.BILL_GUEST_NAME_LENGTH) ?: return this to false
        val index = people.indexOfFirst { it.isGuest && SwiftText.lowercased(it.name) == SwiftText.lowercased(bounded) }
        if (index >= 0) return copy(people = people.mapIndexed { i, p -> if (i == index) p.copy(included = true) else p }) to false
        val key = BillPerson.Guest(bounded)
        return copy(people = people + Person(key, bounded), addedGuests = addedGuests + key) to true
    }

    /** Each included person's amount, as the split of the saved bill with [billId] shares it out (§9.5). */
    public fun amounts(billId: UUID): Map<BillPerson, Long> {
        val expense = expense() ?: return emptyMap()
        if (included.isEmpty() || expense.amountMinor !in 1..BillMath.MAX_MINOR) return emptyMap()
        val split = included
        val places = split.indices.map(::placeId)
        val line = BillMath.Line(expense.lineId, 0, 1, expense.amountMinor)
        val claims = places.zip(expense.parts()).map { (place, parts) -> BillMath.Claim(line.id, place, parts) }
        val result = BillMath.split(BillMath.Input(billId, places, listOf(line), claims)) ?: return emptyMap()
        return split.withIndex().associate { (index, person) -> person.key to (result.shares[places[index]]?.total ?: 0L) }
    }

    /** "Everyone in the split owes you their share." / "...owes Sam their share." / "Choose who it's split between." */
    public fun footer(names: (BillPerson) -> String): String {
        if (included.isEmpty()) return "Choose who it's split between."
        val payer = effectivePayer
        if (payer == null || payer == BillPerson.Me) return "Everyone in the split owes you their share."
        return "Everyone in the split owes ${names(payer)} their share."
    }

    public companion object {
        private fun placeId(index: Int): UUID = UUID(0xE100_0000_0000_0000UL.toLong(), index.toLong())

        /** "1 share" / "3 shares". */
        public fun sharesText(shares: Long): String = if (shares == 1L) "1 share" else "$shares shares"

        /**
         * The form for an expense being edited: its one line's name and total, who's in the split (those with claims) and their
         * shares when they aren't equal, and who paid.
         */
        public fun editing(
            bill: BillSnapshot,
            names: BillNames,
            others: List<Person>,
            today: String,
            locale: Locale = Locale.getDefault(),
        ): ExpenseForm {
            val people = mutableListOf<Person>()
            val total = bill.lines.firstOrNull()?.totalMinor ?: 0L
            val parts = mutableListOf<Long>()
            val known = mutableListOf<BillPerson>()

            fun person(place: BillSnapshot.Participant): BillPerson? =
                when (val kind = place.kind) {
                    BillSnapshot.Participant.Kind.Me -> BillPerson.Me
                    is BillSnapshot.Participant.Kind.Member -> if (names.isMe(place)) BillPerson.Me else BillPerson.Member(kind.userId)
                    BillSnapshot.Participant.Kind.Guest -> place.name?.let { BillPerson.Guest(it) }
                    BillSnapshot.Participant.Kind.Former -> null
                }
            val line = bill.lines.firstOrNull()?.id
            for (place in names.ordered(bill)) {
                val key = person(place) ?: continue
                if (key in known) continue
                val claimed = bill.claims.filter { it.lineId == line && it.participantId == place.id }.sumOf { it.parts }
                known += key
                people += Person(key, names.name(place), claimed > 0)
                parts += claimed
            }
            for (other in others) if (other.key !in known) people += other
            var form =
                ExpenseForm(
                    name = bill.merchant ?: bill.lines.firstOrNull()?.name ?: "",
                    amountText = PaymentLinks.amountText(total, bill.currency),
                    currency = bill.currency,
                    date = bill.billDate ?: today,
                    people = people,
                    locale = locale,
                )
            val weights = weightsRecovering(parts.filter { it > 0 })
            if (weights != null && weights.toSet().size > 1) {
                val next = weights.iterator()
                form =
                    form.copy(
                        byShares = true,
                        people = form.people.map { if (it.included) it.copy(shares = if (next.hasNext()) next.next() else 1L) else it },
                    )
            }
            bill.payer?.let { place -> person(place)?.let { form = form.copy(payer = it) } }
            return form
        }

        /**
         * The smallest shares (1-99 each) whose [QuickSplit.parts] are exactly [parts], or null when no editor's shares make them.
         * Each share for the smallest part is tried in turn, 1...99, the others in proportion, rounded, and kept only when they
         * give back exactly those parts (T8 review: dividing by the parts' common factor lost shares whose sum doesn't divide
         * 720,720, such as 10 and 7, so the expense came back "Equally" and was saved equal).
         */
        public fun weightsRecovering(parts: List<Long>): List<Long>? {
            val smallest = parts.minOrNull() ?: return null
            if (parts.size <= 1 || smallest <= 0 || parts.any { it > BillMath.PARTS_PER_UNIT }) return null
            for (base in 1..QuickExpense.MAX_SHARES) {
                val weights = parts.map { (it * base * 2 + smallest) / (smallest * 2) }
                if (!weights.all { it in 1..QuickExpense.MAX_SHARES }) continue
                if (QuickSplit.parts(weights) == parts) return weights
            }
            return null
        }
    }
}
