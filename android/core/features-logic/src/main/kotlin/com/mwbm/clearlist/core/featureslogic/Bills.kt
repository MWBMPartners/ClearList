package com.mwbm.clearlist.core.featureslogic

// Bills' stored values (holiday plan M7, docs/plans/designs/M7-bills.md §1.5): enums stored as their raw strings, read
// leniently so a value a newer build writes never breaks an older one. iOS: UtilitiesBillMath.swift:18-55.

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

/** Where a bill came from. iOS `BillSource`. */
public enum class BillSource(
    public val raw: String,
) {
    SCAN("scan"),
    MANUAL("manual"),
    ;

    public companion object {
        /** The stored text's source; anything unknown reads as [MANUAL] (iOS `BillSource(stored:)`). */
        public fun fromRaw(raw: String?): BillSource = entries.firstOrNull { it.raw == raw } ?: MANUAL
    }
}
