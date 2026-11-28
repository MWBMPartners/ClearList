package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import java.time.Instant
import java.util.UUID

// Bills' stored values (holiday plan M7, docs/plans/designs/M7-bills.md §1.5): enums stored as their raw strings, read
// leniently so a value a newer build writes never breaks an older one. iOS: UtilitiesBillMath.swift:20-61.

/** Who pays (`bills.mode`): one person paid, or everyone pays their own share at the table. iOS `BillMode`. */
public enum class BillMode(
    public val raw: String,
) {
    ONE_PAID("one_paid"),
    PAY_AT_TABLE("pay_at_table"),
    ;

    public companion object {
        /** The stored text's mode; anything unknown reads as [ONE_PAID] (iOS `BillMode(stored:)`). */
        public fun fromRaw(raw: String?): BillMode = entries.firstOrNull { it.raw == raw } ?: ONE_PAID
    }
}

/** How an extra is shared: by what each person had, or equally. iOS `BillSplit`. */
public enum class BillSplit(
    public val raw: String,
) {
    PRO_RATA("pro_rata"),
    EQUAL("equal"),
    ;

    public companion object {
        /** The stored text's split; anything unknown reads as [PRO_RATA] (iOS `BillSplit(stored:)`). */
        public fun fromRaw(raw: String?): BillSplit = entries.firstOrNull { it.raw == raw } ?: PRO_RATA
    }
}

/** Whether a bill can still change. iOS `BillStatus`. */
public enum class BillStatus(
    public val raw: String,
) {
    OPEN("open"),
    CLOSED("closed"),
    ;

    public companion object {
        /**
         * The stored text's status. Anything unknown reads as [CLOSED], which is read-only, so an old build never edits a
         * status it doesn't know (iOS `BillStatus(stored:)`).
         */
        public fun fromRaw(raw: String?): BillStatus = entries.firstOrNull { it.raw == raw } ?: CLOSED
    }
}

/** Where a bill came from. iOS `BillSource` (UtilitiesBillMath.swift:51-61). */
public enum class BillSource(
    public val raw: String,
) {
    SCAN("scan"),
    MANUAL("manual"),

    /** A quick expense (M8 §6): one line, split equally or by shares. */
    EXPENSE("expense"),

    /** Made by the server from a recurring template (M8 §7). */
    RECURRING("recurring"),
    ;

    public companion object {
        /** The stored text's source; anything unknown reads as [MANUAL] (iOS `BillSource(stored:)`). */
        public fun fromRaw(raw: String?): BillSource = entries.firstOrNull { it.raw == raw } ?: MANUAL
    }
}

// Bills as values (every tier; holiday plan M7 §1.1). iOS: UtilitiesBillMath.swift:614-885.

/**
 * One bill as both stores and every screen see it (iOS `BillSnapshot`, UtilitiesBillMath.swift:619-726): a personal bill's
 * Room rows (`RoomBillStore`), or a shared bill's server rows (`SharedBills`). Lines are in step order and participants in
 * position order; only claims with parts > 0 are kept, and a pair with no parts whose person said they had none is a mark in
 * [hadNone] (M9.10).
 */
public data class BillSnapshot(
    val id: UUID,
    /** The list it's on (shared) or was started from (personal); null from Receipts ▸ Split a Bill. */
    val listId: UUID? = null,
    /** The creating member's lowercase user id (shared bills only). */
    val createdBy: String? = null,
    val source: BillSource = BillSource.MANUAL,
    /** The grocery receipt this bill splits (M9.9; shared bills only): set on insert, never changed. */
    val receiptId: UUID? = null,
    val mode: BillMode = BillMode.ONE_PAID,
    val payerParticipantId: UUID? = null,
    val currency: String = "GBP",
    val merchant: String? = null,
    /** The day of the meal, "yyyy-MM-dd". */
    val billDate: String? = null,
    val service: BillMath.Extra = BillMath.Extra.ZERO,
    val tip: BillMath.Extra = BillMath.Extra.ZERO,
    val tax: BillMath.Extra = BillMath.Extra.ZERO,
    val discount: BillMath.Extra = BillMath.Extra.ZERO,
    val receiptTotalMinor: Long? = null,
    /** An unknown stored status reads as [BillStatus.CLOSED]: read-only. */
    val status: BillStatus = BillStatus.OPEN,
    val closedAt: Instant? = null,
    /** Who closed it (shared bills only). */
    val closedBy: String? = null,
    /** When `list-notify` announced it (shared bills only; set by the server). */
    val notifiedAt: Instant? = null,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
    val lines: List<Line> = emptyList(),
    val participants: List<Participant> = emptyList(),
    val claims: List<BillMath.Claim> = emptyList(),
    /** "I didn't have any" marks (M9.10): (line, participant) pairs with no parts. */
    val hadNone: Set<BillMath.LinePerson> = emptySet(),
) {
    public data class Line(
        val id: UUID,
        val name: String,
        val quantity: Long,
        /** For display only; the maths shares [totalMinor]. */
        val unitPriceMinor: Long? = null,
        val totalMinor: Long,
        val position: Int,
    ) {
        val mathLine: BillMath.Line get() = BillMath.Line(id, position, quantity, totalMinor)

        /** The price of one: [unitPriceMinor], else the total ÷ the quantity when it divides exactly. */
        val displayUnitPriceMinor: Long?
            get() = unitPriceMinor ?: if (quantity > 0 && totalMinor % quantity == 0L) totalMinor / quantity else null
    }

    public data class Participant(
        val id: UUID,
        val kind: Kind,
        /** A guest's name, or a member's profile name (prefer the list's member name when there is one). */
        val name: String? = null,
        val position: Int,
    ) {
        /** iOS `BillSnapshot.Participant.Kind`. */
        public sealed interface Kind {
            /** The device's user, on a personal bill ("You"). */
            public data object Me : Kind

            /** A member of the list (a lowercase user id); the name is stamped from their profile by the server. */
            public data class Member(
                val userId: String,
            ) : Kind

            /** Known only by the name whoever added them typed. */
            public data object Guest : Kind

            /** An account that was deleted: the place and its claims stay, unnamed ("Former member"). */
            public data object Former : Kind
        }

        val userId: String? get() = (kind as? Kind.Member)?.userId
        val isGuest: Boolean get() = kind == Kind.Guest
    }

    val isOpen: Boolean get() = status == BillStatus.OPEN

    /** The maths' view of the bill. */
    val input: BillMath.Input
        get() =
            BillMath.Input(
                billId = id,
                participants = participants.map { it.id },
                lines = lines.map { it.mathLine },
                claims = claims,
                service = service,
                tip = tip,
                tax = tax,
                discount = discount,
                receiptTotalMinor = receiptTotalMinor,
                hadNone = hadNone,
            )

    val problems: List<BillMath.Problem> get() = BillMath.problems(input)

    /** The split; null when the bill is too large. */
    val result: BillMath.Result? get() = BillMath.split(input)

    public fun line(id: UUID): Line? = lines.firstOrNull { it.id == id }

    public fun participant(id: UUID): Participant? = participants.firstOrNull { it.id == id }

    val payer: Participant? get() = payerParticipantId?.let(::participant)

    /** The device user's place: [Participant.Kind.Me] on a personal bill, else the member with [userId] (lowercase compare). */
    public fun myParticipant(userId: String?): Participant? {
        participants.firstOrNull { it.kind == Participant.Kind.Me }?.let { return it }
        val user = userId?.lowercase() ?: return null
        return participants.firstOrNull { it.userId == user }
    }

    /** The parts [participant] holds on [line] (0 when none). */
    public fun parts(
        participant: UUID,
        line: UUID,
    ): Long = BillMath.parts(participant, line, input)

    /** What [participant] could hold on [line]: all of it minus the others' parts. */
    public fun available(
        participant: UUID,
        line: UUID,
    ): Long = BillMath.available(participant, line, input)

    public companion object {
        /** Lines in step order ([BillMath.stepOrder]): position, then the id's lowercase text. */
        public fun sortedLines(lines: List<Line>): List<Line> =
            lines.sortedWith(compareBy<Line> { it.position }.thenBy { it.id.toString() })

        /** People in position order, then the id's lowercase text (iOS sorts them the same way in both stores). */
        public fun sortedParticipants(participants: List<Participant>): List<Participant> =
            participants.sortedWith(compareBy<Participant> { it.position }.thenBy { it.id.toString() })
    }
}

/**
 * A settlement: who paid whom (iOS `BillSettlementSnapshot`, UtilitiesBillMath.swift:743-794; M8 builds balances and the
 * UI on it). A party is a member, a guest by name, the device's user on a personal settlement, or nobody: a former member.
 */
public data class BillSettlementSnapshot(
    val id: UUID,
    val listId: UUID?,
    val billId: UUID?,
    val from: Party,
    val to: Party,
    val amountMinor: Long,
    val currency: String,
    val settledAt: Instant? = null,
    val createdBy: String? = null,
    val createdAt: Instant? = null,
    /** The rows of one converted settle-up, or of one payment past 10⁹, share a group (M8 §2.6). */
    val groupId: UUID? = null,
    /**
     * A converted settle-up: what was paid, in which currency, at which day's rates ("yyyy-MM-dd"). All three or none, and
     * only with a group.
     */
    val paidMinor: Long? = null,
    val paidCurrency: String? = null,
    val fxDate: String? = null,
    /**
     * Pending until its recipient confirms it (M8, the owner's settlement status); M7 rows have none and read as confirmed.
     * Balances net only confirmed settlements.
     */
    val status: BillSettlementStatus = BillSettlementStatus.CONFIRMED,
    /** Server-stamped (M8 §3.5): when and by whom it was confirmed (null while pending, and on M7 rows). */
    val confirmedAt: Instant? = null,
    val confirmedBy: String? = null,
    /** Set with its tombstone when the one who confirms it said "I haven't received it"; final. */
    val declinedAt: Instant? = null,
    /** list-notify's marks: its pending alert, and its answer's. */
    val notifiedAt: Instant? = null,
    val answerNotifiedAt: Instant? = null,
) {
    /**
     * The account that confirms it, as `clearlist_settlement_authority` decides: its recipient; for a converted settle-up
     * (paid fields set) the person who didn't record it, whichever way its rows go. Null when that side is a guest or a
     * former member (nobody to ask: it counted at once). iOS `confirmerID` (UtilitiesBillMath.swift:78-84).
     */
    val confirmerId: String?
        get() {
            val from = userId(from)
            val to = userId(to)
            return if (paidMinor == null || from == createdBy?.lowercase()) to else from
        }

    public sealed interface Party {
        public data object Me : Party

        public data class Member(
            val userId: String,
        ) : Party

        public data class Guest(
            val name: String,
        ) : Party

        public data object Former : Party
    }

    public companion object {
        /** A party's lowercase account id (members only; iOS `userID(_:)`). */
        public fun userId(party: Party): String? = (party as? Party.Member)?.userId?.lowercase()
    }
}

/**
 * A settlement's status (`bill_settlements.status`; iOS `BillSettlementStatus`, UtilitiesBillMath.swift:797-808): the payer
 * said "I've sent it" and the recipient hasn't confirmed yet, or it's confirmed (the recipient confirmed or recorded it, or
 * has no account to confirm with: a guest or a former member).
 */
public enum class BillSettlementStatus(
    public val raw: String,
) {
    PENDING("pending"),
    CONFIRMED("confirmed"),
    ;

    public companion object {
        /**
         * The stored text's status: none (an M7 row) reads as [CONFIRMED]; a value this build doesn't know reads as [PENDING],
         * so it never nets a payment nobody confirmed (iOS `BillSettlementStatus(stored:)`).
         */
        public fun fromRaw(raw: String?): BillSettlementStatus {
            raw ?: return CONFIRMED
            return entries.firstOrNull { it.raw == raw } ?: PENDING
        }
    }
}

/**
 * Someone to put on a bill (iOS `BillPerson`, ServicesBillStore.swift:17-25). Here rather than in `:core:data`'s bill stores,
 * where M7 had it, so [QuickExpense] (iOS UtilitiesRecurrence.swift, one module with the stores there) can name its people.
 */
public sealed interface BillPerson {
    /** The device's user: "You" on a personal bill, their membership on a shared one. */
    public data object Me : BillPerson

    /** A member of the shared list (shared bills only). */
    public data class Member(
        val userId: String,
    ) : BillPerson

    /** A guest, by name (bounded to [ServerBounds.BILL_GUEST_NAME_LENGTH]). */
    public data class Guest(
        val name: String,
    ) : BillPerson
}

/**
 * A bill before it's saved: what a scan read, or what was typed (iOS `BillDraft`, UtilitiesBillMath.swift:691-765; M7
 * §5.3, §5.4). [bounded] makes it what the server accepts; both stores save only bounded drafts.
 */
public data class BillDraft(
    val currency: String = "GBP",
    val source: BillSource = BillSource.MANUAL,
    /** The grocery receipt this draft splits (M9.9): a list has one live bill per receipt. */
    val receiptId: UUID? = null,
    /** False when the currency is a guess (the device's setting): the editor asks to check it. */
    val currencyFromReceipt: Boolean = false,
    val merchant: String? = null,
    /** "yyyy-MM-dd". */
    val billDate: String? = null,
    val lines: List<Line> = emptyList(),
    val service: BillMath.Extra = BillMath.Extra.ZERO,
    val tip: BillMath.Extra = BillMath.Extra.ZERO,
    val tax: BillMath.Extra = BillMath.Extra.ZERO,
    val discount: BillMath.Extra = BillMath.Extra.ZERO,
    /** VAT already in the prices, for information ("VAT of £16.40 is already in the prices."). */
    val taxIncludedMinor: Long? = null,
    /** The total printed on the receipt, for [BillMath.Problem.TotalMismatch]. */
    val receiptTotalMinor: Long? = null,
) {
    public data class Line(
        val id: UUID = UUID.randomUUID(),
        val name: String = "",
        val quantity: Long = 1,
        val unitPriceMinor: Long? = null,
        val totalMinor: Long = 0,
        /** Who it's pre-claimed for (a grocery split, M9.9), shared evenly; empty: unclaimed. */
        val claimants: List<BillPerson> = emptyList(),
    )

    /**
     * Within the server's bounds (M7 §1.7, [ServerBounds]): text trimmed and cut, empty names and merchants dropped,
     * quantities 1…999, amounts 0…1,000,000,000, at most 300 lines, a valid currency (else GBP) and a real date (else none)
     * (iOS `bounded()`, UtilitiesBillMath.swift:844-863). The receipt and each kept line's claimants stay; a dropped line takes its
     * claimants with it.
     */
    public fun bounded(): BillDraft {
        val kept =
            lines.mapNotNull { line ->
                val name = ServerBounds.billText(line.name, ServerBounds.BILL_LINE_NAME_LENGTH) ?: return@mapNotNull null
                Line(
                    id = line.id,
                    name = name,
                    quantity = ServerBounds.billQuantity(line.quantity),
                    unitPriceMinor = line.unitPriceMinor?.let(ServerBounds::billAmount),
                    totalMinor = ServerBounds.billAmount(line.totalMinor),
                    claimants = line.claimants,
                )
            }
        return copy(
            currency = validCurrency(currency) ?: "GBP",
            merchant = ServerBounds.billText(merchant, ServerBounds.BILL_MERCHANT_LENGTH),
            billDate = validDate(billDate),
            lines = kept.take(ServerBounds.BILL_MAX_LINES),
            service = service.bounded(),
            tip = tip.bounded(),
            tax = tax.bounded(),
            discount = discount.bounded(),
            taxIncludedMinor = taxIncludedMinor?.let(ServerBounds::billAmount),
            receiptTotalMinor = receiptTotalMinor?.let(ServerBounds::billAmount),
        )
    }

    public companion object {
        /** [code] uppercased when it's three letters A-Z (spaces and tabs trimmed), else null (iOS `validCurrency`, :746-751). */
        public fun validCurrency(code: String?): String? {
            code ?: return null
            val upper = SwiftText.uppercased(SwiftText.trimmedOfSpaces(code))
            return upper.takeIf { it.length == 3 && it.all { char -> char in 'A'..'Z' } }
        }

        /**
         * [text] when it's a real calendar date written "yyyy-MM-dd" in 1970…9999 (`bills_bill_date_range`), else null (iOS
         * `validDate`, :753-764): [ServerBounds.dayDate]'s rule, checked character by character.
         */
        public fun validDate(text: String?): String? = ServerBounds.dayDate(text)
    }
}

private fun BillMath.Extra.bounded(): BillMath.Extra = copy(amountMinor = ServerBounds.billAmount(amountMinor))
