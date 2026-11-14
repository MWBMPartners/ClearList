package com.mwbm.clearlist.feature.bills

/**
 * The M8 screens' identifiers: iOS's accessibility identifiers, which Android's testTags copy (docs/plans/designs/M8-balances.md
 * §9.6; the extra ones are the T7/T8 notes'): ViewsBalancesView.swift, ViewsSettleUpSheet.swift, ViewsQuickExpenseSheet.swift,
 * ViewsRecurringBillsView.swift, ViewsBillsListView.swift.
 */
internal object BalanceTags {
    // Balances
    const val SUMMARY = "balances-summary"
    const val TOTAL = "balances-total"
    const val SETTLED = "balances-settled"
    const val FORMER = "balances-former"
    const val NOTES = "balances-notes"
    const val SHOW_BILLS = "balances-show-bills"
    const val HISTORY = "balances-history"
    const val COMPLIANCE = "balances-compliance"
    const val RATES = "balances-rates"
    const val OFFLINE = "balances-offline"
    const val EMPTY = "balances-empty"
    const val EMPTY_ADD = "balances-empty-add"
    const val ADD_EXPENSE = "balances-add-expense"
    const val DONE = "balances-done"
    const val PENDING = "balances-pending"
    const val TOAST = "balances-toast"
    const val UNDO = "balances-undo"

    fun payment(index: Int) = "balances-payment-$index"

    fun pending(index: Int) = "balances-pending-$index"

    fun pendingConfirm(index: Int) = "balances-pending-confirm-$index"

    fun pendingDecline(index: Int) = "balances-pending-decline-$index"

    fun pendingCancel(index: Int) = "balances-pending-cancel-$index"

    fun declinedDismiss(index: Int) = "balances-declined-dismiss-$index"

    // The recipient's prompt
    const val PROMPT_CONFIRM = "prompt-confirm"
    const val PROMPT_DECLINE = "prompt-decline"
    const val PROMPT_LATER = "prompt-later"

    // Settle Up
    const val SETTLE_CANCEL = "settle-cancel"
    const val SETTLE_TITLE = "settle-title"
    const val SETTLE_AMOUNT = "settle-amount"
    const val SETTLE_CONVERT = "settle-convert"
    const val SETTLE_TOTAL = "settle-total"
    const val SETTLE_COPY_AMOUNT = "settle-copy-amount"
    const val SETTLE_NO_LINKS = "settle-no-links"
    const val SETTLE_MARK_PAID = "settle-mark-paid"
    const val SETTLE_CONFIRM_NOTE = "settle-confirm-note"
    const val SETTLE_UNAVAILABLE = "settle-unavailable"
    const val SETTLE_DISCLAIMER = "settle-disclaimer"

    fun settlePart(code: String) = "settle-part-$code"

    fun settlePay(provider: String) = "settle-pay-$provider"

    // Add Expense
    const val EXPENSE_NAME = "expense-name"
    const val EXPENSE_AMOUNT = "expense-amount"
    const val EXPENSE_CURRENCY = "expense-currency"
    const val EXPENSE_DATE = "expense-date"
    const val EXPENSE_PAYER = "expense-payer"
    const val EXPENSE_ADD_GUEST = "expense-add-guest"
    const val EXPENSE_SPLIT = "expense-split"
    const val EXPENSE_SAVE = "expense-save"
    const val EXPENSE_CANCEL = "expense-cancel"

    fun expensePerson(name: String) = "expense-person-$name"

    fun expenseShares(name: String) = "expense-shares-$name"

    // Recurring Bills
    const val RECURRING_ADD = "recurring-add"
    const val RECURRING_EMPTY = "recurring-empty"
    const val RECURRING_NAME = "recurring-name"
    const val RECURRING_AMOUNT = "recurring-amount"
    const val RECURRING_CURRENCY = "recurring-currency"
    const val RECURRING_REPEATS = "recurring-repeats"
    const val RECURRING_FIRST = "recurring-first"
    const val RECURRING_PAYER = "recurring-payer"
    const val RECURRING_ADD_GUEST = "recurring-add-guest"
    const val RECURRING_SPLIT = "recurring-split"
    const val RECURRING_PAUSED = "recurring-paused"
    const val RECURRING_DELETE = "recurring-delete"
    const val RECURRING_SAVE = "recurring-save"

    fun recurringRow(name: String) = "recurring-row-$name"

    fun recurringPerson(name: String) = "recurring-person-$name"

    fun recurringShares(name: String) = "recurring-shares-$name"

    // The bills screen's More menu (ViewsBillsListView.swift), and the claim screen's Edit Expense
    const val BILLS_MORE = "bills-more"
    const val BILLS_ADD_EXPENSE = "bills-add-expense"
    const val BILLS_BALANCES = "bills-balances"
    const val BILLS_RECURRING = "bills-recurring"
    const val BILL_EDIT_EXPENSE = "bill-edit-expense"
}
