package com.mwbm.clearlist.core.data

/** The shopping notification's notices kept in memory: what's on show of each kind, and every one shown in order. */
public class FakeShoppingNotices : ShoppingNotices {
    public var enabled: Boolean = true

    /** What each kind shows now. */
    public val onShow: MutableMap<ShoppingNotices.Kind, ShoppingNotices.Notice> = mutableMapOf()

    /** Every notice shown, oldest first. */
    public val history: MutableList<ShoppingNotices.Notice> = mutableListOf()

    public val shopping: ShoppingNotices.Notice? get() = onShow[ShoppingNotices.Kind.SHOPPING]
    public val receiptScan: ShoppingNotices.Notice? get() = onShow[ShoppingNotices.Kind.RECEIPT_SCAN]

    override fun isEnabled(): Boolean = enabled

    override fun show(notice: ShoppingNotices.Notice) {
        onShow[notice.kind] = notice
        history += notice
    }

    override fun dismiss(kind: ShoppingNotices.Kind) {
        onShow.remove(kind)
    }

    override fun shownShopping(): ShoppingNotices.Notice? = shopping?.takeIf { !it.ending }
}
