package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The M8 screens' words, identifiers, symbols and numbers against the Swift they come from (ViewsBalancesView.swift,
 * ViewsSettleUpSheet.swift, ViewsQuickExpenseSheet.swift, ViewsRecurringBillsView.swift, ViewsBillsListView.swift,
 * ViewsBillClaimView.swift, UtilitiesBalancePending.swift, UtilitiesExpenseForm.swift; holiday plan M8,
 * docs/plans/designs/M8-balances.md §9.2-§9.10, the T7 notes' extra identifiers and the T8 review's extra texts), so a change on
 * iOS fails here until Android follows. Android's testTags are iOS's accessibility identifiers. The sentences the screens build
 * (rows, payments, prompts) are `:core:features-logic`'s `BalanceText` and `PaymentRows`, pinned by `:app`'s BalanceTextSourcesTest
 * and `BalanceScreensTest`.
 */
class BalanceSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read { it.replace("\\'", "'").replace("\\\"", "\"") } }

    private fun swift(file: String): String = IosSources.swift(file)

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("balances_title", "ViewsBalancesView.swift", ".navigationTitle(\"Balances\")", "Balances"),
            listOf("balances_settle_up", "ViewsBalancesView.swift", "Text(\"Settle Up\")", "Settle Up"),
            // A row's button opens the Settle Up sheet, so it ends in an ellipsis (§18).
            listOf("balances_settle_up_action", "ViewsBalancesView.swift", "Button(\"Settle Up…\")", "Settle Up…"),
            listOf("balances_pending_title", "ViewsBalancesView.swift", "Text(\"Waiting to Be Confirmed\")", "Waiting to Be Confirmed"),
            listOf("balances_declined_dismiss", "ViewsBalancesView.swift", "Button(\"Dismiss\")", "Dismiss"),
            listOf("balances_confirm", "ViewsBalancesView.swift", "Button(\"Confirm\")", "Confirm"),
            listOf(
                "balances_cancel_payment",
                "ViewsBalancesView.swift",
                "Button(\"Cancel Payment\", role: .destructive)",
                "Cancel Payment",
            ),
            // A waiting row's button only asks first, so no ellipsis (§21).
            listOf(
                "balances_cancel_payment",
                "ViewsBalancesView.swift",
                "Button(\"Cancel Payment\") { cancelling = row }",
                "Cancel Payment",
            ),
            listOf("balances_former_title", "ViewsBalancesView.swift", "Text(\"Former Members\")", "Former Members"),
            listOf("balances_show_bills", "ViewsBalancesView.swift", "Button(\"Show Bills\")", "Show Bills"),
            listOf("balances_history_title", "ViewsBalancesView.swift", "Text(\"Payments\")", "Payments"),
            listOf("balances_remove_payment", "ViewsBalancesView.swift", "Button(\"Remove Payment\")", "Remove Payment"),
            listOf("balances_offline", "ViewsBalancesView.swift", "Showing what this phone last saw.", "Showing what this phone last saw."),
            listOf("balances_undo", "ViewsBalancesView.swift", "actionTitle: \"Undo\"", "Undo"),
            listOf(
                "balances_settle_up_label",
                "ViewsBalancesView.swift",
                ".accessibilityLabel(\"Settle Up, \\(text)\")",
                "Settle Up, %1\$s",
            ),
            listOf("balances_error_title", "ViewsBalancesView.swift", "Couldn't Record This Payment", "Couldn't Record This Payment"),
            listOf("prompt_later", "ViewsBalancesView.swift", "Button(\"Later\"", "Later"),
            listOf(
                "balances_decline_message",
                "ViewsBalancesView.swift",
                "It won't count, and they can send it again.",
                "It won't count, and they can send it again.",
            ),
            listOf("balances_cancel_title", "ViewsBalancesView.swift", "\"Cancel This Payment?\"", "Cancel This Payment?"),
            listOf(
                "balances_cancel_message",
                "ViewsBalancesView.swift",
                "won't be asked to confirm it.",
                "%1\$s won't be asked to confirm it.",
            ),
            listOf("balances_keep", "ViewsBalancesView.swift", "Button(\"Keep\"", "Keep"),
            listOf("balances_remove_title", "ViewsBalancesView.swift", "\"Remove This Payment?\"", "Remove This Payment?"),
            listOf("balances_remove_title_many", "ViewsBalancesView.swift", "\"Remove These Payments?\"", "Remove These Payments?"),
            listOf("balances_remove", "ViewsBalancesView.swift", "Button(\"Remove\"", "Remove"),
            listOf(
                "balances_remove_message",
                "ViewsBalancesView.swift",
                "Balances go back to what they were before.",
                "Balances go back to what they were before.",
            ),
            listOf("balances_empty_title", "ViewsBalancesView.swift", "Label(\"No Balances Yet\"", "No Balances Yet"),
            listOf(
                "balances_empty_message",
                "ViewsBalancesView.swift",
                "Add a bill or an expense to see who owes whom.",
                "Add a bill or an expense to see who owes whom.",
            ),
            listOf("balances_unavailable_title", "ViewsBalancesView.swift", "Bills Aren't Available", "Bills Aren't Available"),
            listOf("settle_open_title", "ViewsSettleUpSheet.swift", "\"Open \\(\$0.provider.domain)?\"", "Open %1\$s?"),
            listOf("settle_open", "ViewsSettleUpSheet.swift", "Button(\"Open \\(link.provider.domain)\")", "Open %1\$s"),
            listOf(
                "settle_open_message_revolut",
                "ViewsSettleUpSheet.swift",
                "with Revolut. Enter the amount there",
                "You're paying %1\$s %2\$s with Revolut. Enter the amount there: Revolut links don't include it. ClearList doesn't see or handle the payment.",
            ),
            listOf(
                "settle_open_message",
                "ViewsSettleUpSheet.swift",
                "You're paying \\(link.payee) \\(link.amountText) with \\(link.provider.name)",
                "You're paying %1\$s %2\$s with %3\$s. ClearList doesn't see or handle the payment.",
            ),
            listOf("settle_did_you_pay", "ViewsSettleUpSheet.swift", "\"Did you pay \\(", "Did you pay %1\$s %2\$s?"),
            listOf("settle_mark_paid", "ViewsSettleUpSheet.swift", "\"Mark as Paid\"", "Mark as Paid"),
            listOf("settle_mark_sent", "ViewsSettleUpSheet.swift", "\"Mark as Sent\"", "Mark as Sent"),
            listOf("settle_not_yet", "ViewsSettleUpSheet.swift", "Button(\"Not Yet\"", "Not Yet"),
            listOf("settle_amount", "ViewsSettleUpSheet.swift", "Text(\"Amount\")", "Amount"),
            listOf("settle_amount_placeholder", "ViewsSettleUpSheet.swift", "TextField(\"0.00\"", "0.00"),
            listOf("settle_pay_with", "ViewsSettleUpSheet.swift", "Text(\"Pay With\")", "Pay With"),
            listOf("settle_copy_amount", "ViewsSettleUpSheet.swift", "Label(\"Copy Amount\"", "Copy Amount"),
            listOf("settle_copied", "ViewsSettleUpSheet.swift", "Text(\"Copied \\(copied)\")", "Copied %1\$s"),
            listOf("settle_no_links", "ViewsSettleUpSheet.swift", "hasn't added a payment link.", "%1\$s hasn't added a payment link."),
            listOf(
                "settle_unavailable",
                "ViewsSettleUpSheet.swift",
                "Payments on shared lists aren't available yet.",
                "Payments on shared lists aren't available yet.",
            ),
            listOf("settle_confirm_note", "ViewsSettleUpSheet.swift", "will be asked to confirm it.", "%1\$s will be asked to confirm it."),
            listOf(
                "settle_disclaimer",
                "ViewsSettleUpSheet.swift",
                "ClearList doesn't handle payments.",
                "ClearList doesn't handle payments. Links open the provider's own app or website.",
            ),
            listOf(
                "settle_pay_label",
                "ViewsSettleUpSheet.swift",
                "\"Pay with \\(provider.name), opens \\(provider.domain)\"",
                "Pay with %1\$s, opens %2\$s",
            ),
            listOf("expense_new", "ViewsQuickExpenseSheet.swift", "\"Add Expense\"", "Add Expense"),
            listOf("expense_new_menu", "ViewsBalancesView.swift", "Button(\"Add Expense…\")", "Add Expense…"),
            listOf("expense_new_menu", "ViewsBillsListView.swift", "Label(\"Add Expense…\"", "Add Expense…"),
            listOf("expense_edit", "ViewsQuickExpenseSheet.swift", "\"Edit Expense\"", "Edit Expense"),
            listOf("expense_name", "ViewsQuickExpenseSheet.swift", "TextField(\"What was it for?\"", "What was it for?"),
            listOf("expense_save", "ViewsQuickExpenseSheet.swift", "Button(\"Save\"", "Save"),
            listOf("expense_split_between", "ViewsQuickExpenseSheet.swift", "Text(\"Split Between\")", "Split Between"),
            listOf("expense_split_shares", "ViewsQuickExpenseSheet.swift", "Text(\"By Shares\")", "By Shares"),
            listOf("expense_shares", "ViewsQuickExpenseSheet.swift", "Text(\"Shares\")", "Shares"),
            listOf("expense_save_failed", "ViewsQuickExpenseSheet.swift", "Couldn't Save This Expense", "Couldn't Save This Expense"),
            listOf("recurring_title", "ViewsRecurringBillsView.swift", ".navigationTitle(\"Recurring Bills\")", "Recurring Bills"),
            listOf("recurring_add", "ViewsRecurringBillsView.swift", "BarIcon(\"Add Recurring Bill\"", "Add Recurring Bill"),
            listOf("recurring_new", "ViewsRecurringBillsView.swift", "\"New Recurring Bill\"", "New Recurring Bill"),
            listOf("recurring_edit", "ViewsRecurringBillsView.swift", "\"Edit Recurring Bill\"", "Edit Recurring Bill"),
            listOf(
                "recurring_empty_title",
                "ViewsRecurringBillsView.swift",
                "ContentUnavailableView(\"No Recurring Bills\"",
                "No Recurring Bills",
            ),
            listOf(
                "recurring_empty_message",
                "ViewsRecurringBillsView.swift",
                "Add rent or a bill you share the same way every time.",
                "Add rent or a bill you share the same way every time.",
            ),
            listOf("recurring_row", "ViewsRecurringBillsView.swift", "· Next ", "%1\$s · %2\$s · Next %3\$s"),
            listOf("recurring_row_paused", "ViewsRecurringBillsView.swift", "· Paused", "%1\$s · %2\$s · Paused"),
            listOf("recurring_name", "ViewsRecurringBillsView.swift", ".accessibilityLabel(\"Name\")", "Name"),
            listOf("recurring_name_placeholder", "ViewsRecurringBillsView.swift", "TextField(\"Rent\"", "Rent"),
            listOf("recurring_repeats", "ViewsRecurringBillsView.swift", "Picker(\"Repeats\"", "Repeats"),
            listOf("recurring_first", "ViewsRecurringBillsView.swift", "DatePicker(\"First Bill\"", "First Bill"),
            listOf("recurring_pause", "ViewsRecurringBillsView.swift", "Toggle(\"Pause\"", "Pause"),
            listOf("recurring_delete_button", "ViewsRecurringBillsView.swift", "Button(\"Delete Recurring Bill\"", "Delete Recurring Bill"),
            listOf(
                "recurring_footer",
                "ViewsRecurringBillsView.swift",
                "Each bill is added on its date",
                "Each bill is added on its date, the next time someone on the list opens it.",
            ),
            listOf(
                "recurring_delete_title",
                "ViewsRecurringBillsView.swift",
                "\"Delete This Recurring Bill?\"",
                "Delete This Recurring Bill?",
            ),
            listOf(
                "recurring_delete_message",
                "ViewsRecurringBillsView.swift",
                "Bills it already added stay.",
                "Bills it already added stay.",
            ),
            listOf("recurring_delete", "ViewsRecurringBillsView.swift", "Button(\"Delete\", role: .destructive)", "Delete"),
            listOf(
                "recurring_error_title",
                "ViewsRecurringBillsView.swift",
                "Couldn't Change This Recurring Bill",
                "Couldn't Change This Recurring Bill",
            ),
            listOf(
                "recurring_save_failed",
                "ViewsRecurringBillsView.swift",
                "Couldn't Save This Recurring Bill",
                "Couldn't Save This Recurring Bill",
            ),
            listOf("bills_more", "ViewsBillsListView.swift", "BarIcon(\"More\"", "More"),
        )

    @Test
    fun `every string is iOS's text and Android's string says it`() {
        val problems =
            table.mapNotNull { (name, file, needle, text) ->
                when {
                    needle !in swift(file) -> "$name: `$needle` isn't in $file"
                    strings[name] != text -> "$name: ${strings[name]} != $text"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    /** The texts the T7 and T8 notes list beyond §9.6's table: the four alert titles over a store's own errors. */
    @Test
    fun `the four alert titles beyond the design's table are pinned`() {
        assertEquals("Couldn't Save This Expense", strings["expense_save_failed"])
        assertEquals("Couldn't Change This Recurring Bill", strings["recurring_error_title"])
        assertEquals("Couldn't Save This Recurring Bill", strings["recurring_save_failed"])
        assertEquals("Bills Aren't Available", strings["balances_unavailable_title"])
        assertTrue(
            "\"Couldn't Save This Expense\"" in swift("ViewsQuickExpenseSheet.swift") ||
                "Couldn't Save This Expense" in swift("ViewsQuickExpenseSheet.swift"),
        )
        assertTrue("Couldn't Change This Recurring Bill" in swift("ViewsRecurringBillsView.swift"))
        assertTrue("Couldn't Save This Recurring Bill" in swift("ViewsRecurringBillsView.swift"))
        assertTrue("Bills Aren't Available" in swift("ViewsBalancesView.swift"))
    }

    /** iOS's identifiers, by the file naming them; `\\(…)` stands for what the screen puts in. */
    private val identifiers =
        listOf(
            "ViewsBalancesView.swift" to "balances-summary",
            "ViewsBalancesView.swift" to "balances-total",
            "ViewsBalancesView.swift" to "balances-settled",
            "ViewsBalancesView.swift" to "balances-former",
            "ViewsBalancesView.swift" to "balances-notes",
            "ViewsBalancesView.swift" to "balances-show-bills",
            "ViewsBalancesView.swift" to "balances-history",
            "ViewsBalancesView.swift" to "balances-compliance",
            "ViewsBalancesView.swift" to "balances-rates",
            "ViewsBalancesView.swift" to "balances-offline",
            "ViewsBalancesView.swift" to "balances-empty",
            "ViewsBalancesView.swift" to "balances-empty-add",
            "ViewsBalancesView.swift" to "balances-add-expense",
            "ViewsBalancesView.swift" to "balances-done",
            "ViewsBalancesView.swift" to "balances-pending",
            "ViewsBalancesView.swift" to "balances-toast",
            "ViewsBalancesView.swift" to "balances-undo",
            "ViewsBalancesView.swift" to "prompt-confirm",
            "ViewsBalancesView.swift" to "prompt-decline",
            "ViewsBalancesView.swift" to "prompt-later",
            "ViewsBalancesView.swift" to "balances-payment-\\(index)",
            "ViewsBalancesView.swift" to "balances-pending-\\(index)",
            "ViewsBalancesView.swift" to "balances-pending-confirm-\\(index)",
            "ViewsBalancesView.swift" to "balances-pending-decline-\\(index)",
            "ViewsBalancesView.swift" to "balances-pending-cancel-\\(index)",
            "ViewsBalancesView.swift" to "balances-declined-dismiss-\\(index)",
            "ViewsSettleUpSheet.swift" to "settle-cancel",
            "ViewsSettleUpSheet.swift" to "settle-title",
            "ViewsSettleUpSheet.swift" to "settle-amount",
            "ViewsSettleUpSheet.swift" to "settle-convert",
            "ViewsSettleUpSheet.swift" to "settle-total",
            "ViewsSettleUpSheet.swift" to "settle-copy-amount",
            "ViewsSettleUpSheet.swift" to "settle-no-links",
            "ViewsSettleUpSheet.swift" to "settle-mark-paid",
            "ViewsSettleUpSheet.swift" to "settle-confirm-note",
            "ViewsSettleUpSheet.swift" to "settle-unavailable",
            "ViewsSettleUpSheet.swift" to "settle-disclaimer",
            "ViewsSettleUpSheet.swift" to "settle-part-\\(code)",
            "ViewsSettleUpSheet.swift" to "settle-pay-\\(provider.rawValue)",
            "ViewsQuickExpenseSheet.swift" to "expense-name",
            "ViewsQuickExpenseSheet.swift" to "expense-amount",
            "ViewsQuickExpenseSheet.swift" to "expense-currency",
            "ViewsQuickExpenseSheet.swift" to "expense-date",
            "ViewsQuickExpenseSheet.swift" to "expense-payer",
            "ViewsQuickExpenseSheet.swift" to "expense-add-guest",
            "ViewsQuickExpenseSheet.swift" to "expense-split",
            "ViewsQuickExpenseSheet.swift" to "expense-save",
            "ViewsQuickExpenseSheet.swift" to "expense-cancel",
            "ViewsQuickExpenseSheet.swift" to "expense-person-\\(value.name)",
            "ViewsQuickExpenseSheet.swift" to "expense-shares-\\(value.name)",
            "ViewsRecurringBillsView.swift" to "recurring-add",
            "ViewsRecurringBillsView.swift" to "recurring-empty",
            "ViewsRecurringBillsView.swift" to "recurring-name",
            "ViewsRecurringBillsView.swift" to "recurring-amount",
            "ViewsRecurringBillsView.swift" to "recurring-currency",
            "ViewsRecurringBillsView.swift" to "recurring-repeats",
            "ViewsRecurringBillsView.swift" to "recurring-first",
            "ViewsRecurringBillsView.swift" to "recurring-payer",
            "ViewsRecurringBillsView.swift" to "recurring-add-guest",
            "ViewsRecurringBillsView.swift" to "recurring-split",
            "ViewsRecurringBillsView.swift" to "recurring-paused",
            "ViewsRecurringBillsView.swift" to "recurring-delete",
            "ViewsRecurringBillsView.swift" to "recurring-save",
            "ViewsRecurringBillsView.swift" to "recurring-row-\\(template.name)",
            "ViewsRecurringBillsView.swift" to "recurring-person-\\(value.name)",
            "ViewsRecurringBillsView.swift" to "recurring-shares-\\(value.name)",
            "ViewsBillsListView.swift" to "bills-more",
            "ViewsBillsListView.swift" to "bills-add-expense",
            "ViewsBillsListView.swift" to "bills-balances",
            "ViewsBillsListView.swift" to "bills-recurring",
            "ViewsBillClaimView.swift" to "bill-edit-expense",
        )

    /** What Android's screens tag, in each of the forms the identifiers take. */
    private val android: List<String> =
        listOf(
            BalanceTags.SUMMARY,
            BalanceTags.TOTAL,
            BalanceTags.SETTLED,
            BalanceTags.FORMER,
            BalanceTags.NOTES,
            BalanceTags.SHOW_BILLS,
            BalanceTags.HISTORY,
            BalanceTags.COMPLIANCE,
            BalanceTags.RATES,
            BalanceTags.OFFLINE,
            BalanceTags.EMPTY,
            BalanceTags.EMPTY_ADD,
            BalanceTags.ADD_EXPENSE,
            BalanceTags.DONE,
            BalanceTags.PENDING,
            BalanceTags.TOAST,
            BalanceTags.UNDO,
            BalanceTags.PROMPT_CONFIRM,
            BalanceTags.PROMPT_DECLINE,
            BalanceTags.PROMPT_LATER,
            BalanceTags.payment(0),
            BalanceTags.pending(0),
            BalanceTags.pendingConfirm(0),
            BalanceTags.pendingDecline(0),
            BalanceTags.pendingCancel(0),
            BalanceTags.declinedDismiss(0),
            BalanceTags.SETTLE_CANCEL,
            BalanceTags.SETTLE_TITLE,
            BalanceTags.SETTLE_AMOUNT,
            BalanceTags.SETTLE_CONVERT,
            BalanceTags.SETTLE_TOTAL,
            BalanceTags.SETTLE_COPY_AMOUNT,
            BalanceTags.SETTLE_NO_LINKS,
            BalanceTags.SETTLE_MARK_PAID,
            BalanceTags.SETTLE_CONFIRM_NOTE,
            BalanceTags.SETTLE_UNAVAILABLE,
            BalanceTags.SETTLE_DISCLAIMER,
            BalanceTags.settlePart("EUR"),
            BalanceTags.settlePay("monzo"),
            BalanceTags.EXPENSE_NAME,
            BalanceTags.EXPENSE_AMOUNT,
            BalanceTags.EXPENSE_CURRENCY,
            BalanceTags.EXPENSE_DATE,
            BalanceTags.EXPENSE_PAYER,
            BalanceTags.EXPENSE_ADD_GUEST,
            BalanceTags.EXPENSE_SPLIT,
            BalanceTags.EXPENSE_SAVE,
            BalanceTags.EXPENSE_CANCEL,
            BalanceTags.expensePerson("Sam"),
            BalanceTags.expenseShares("Sam"),
            BalanceTags.RECURRING_ADD,
            BalanceTags.RECURRING_EMPTY,
            BalanceTags.RECURRING_NAME,
            BalanceTags.RECURRING_AMOUNT,
            BalanceTags.RECURRING_CURRENCY,
            BalanceTags.RECURRING_REPEATS,
            BalanceTags.RECURRING_FIRST,
            BalanceTags.RECURRING_PAYER,
            BalanceTags.RECURRING_ADD_GUEST,
            BalanceTags.RECURRING_SPLIT,
            BalanceTags.RECURRING_PAUSED,
            BalanceTags.RECURRING_DELETE,
            BalanceTags.RECURRING_SAVE,
            BalanceTags.recurringRow("Rent"),
            BalanceTags.recurringPerson("Sam"),
            BalanceTags.recurringShares("Sam"),
            BalanceTags.BILLS_MORE,
            BalanceTags.BILLS_ADD_EXPENSE,
            BalanceTags.BILLS_BALANCES,
            BalanceTags.BILLS_RECURRING,
            BalanceTags.BILL_EDIT_EXPENSE,
        )

    private val interpolation = Regex("""\\\([^)]*\)""")

    /** An identifier with its interpolations (`\(index)`) as "anything": what Android's tag for one of them has to match. */
    private fun pattern(identifier: String): Regex {
        val out = StringBuilder()
        var last = 0
        for (match in interpolation.findAll(identifier)) {
            out.append(Regex.escape(identifier.substring(last, match.range.first)))
            out.append("[^\"]+")
            last = match.range.last + 1
        }
        out.append(Regex.escape(identifier.substring(last)))
        return Regex(out.toString())
    }

    @Test
    fun `every identifier iOS sets is tagged and every tag is one of iOS's`() {
        val notInSwift = identifiers.filter { (file, id) -> "\"$id\"" !in swift(file) }
        assertEquals(notInSwift.toString(), 0, notInSwift.size)
        val untagged = identifiers.filter { (_, id) -> android.none { pattern(id).matches(it) } }
        assertEquals("iOS identifiers Android doesn't tag: $untagged", 0, untagged.size)
        val unknown = android.filter { tag -> identifiers.none { (_, id) -> pattern(id).matches(tag) } }
        assertEquals("Android tags iOS doesn't set: $unknown", 0, unknown.size)
    }

    @Test
    fun `the Settle Up and Balances rows are named by BalanceText's prefixes`() {
        assertTrue("BalanceText.identifier(\"balances-transfer\"" in swift("ViewsBalancesView.swift"))
        assertTrue("BalanceText.identifier(\"balances-settle\"" in swift("ViewsBalancesView.swift"))
    }

    /** The symbols the screens name (the icons themselves are `ClearlistIconsTest`'s). */
    @Test
    fun `the symbols the screens name`() {
        val named =
            mapOf(
                "ViewsBalancesView.swift" to listOf("arrow.left.arrow.right", "info.circle", "plus", "trash", "checkmark.circle.fill"),
                "ViewsSettleUpSheet.swift" to listOf("doc.on.doc", "info.circle"),
                "ViewsQuickExpenseSheet.swift" to listOf("person.badge.plus", "trash"),
                "ViewsRecurringBillsView.swift" to listOf("repeat", "person.badge.plus", "plus", "chevron.forward"),
                "ViewsBillsListView.swift" to listOf("ellipsis.circle", "plus.circle", "arrow.left.arrow.right", "repeat"),
            )
        for ((file, symbols) in named) for (symbol in symbols) assertTrue("$file doesn't name $symbol", "\"$symbol\"" in swift(file))
        // Settings' Payments header is its words alone on both platforms (the UI clean-up dropped iOS's credit card).
        val payments = swift("ViewsPaymentLinksSection.swift")
        assertTrue("} header: {\n            Text(\"Payments\")" in payments)
        assertFalse("\"creditcard\"" in payments)
    }

    /** The numbers and orders the behaviour rests on, as iOS writes them. */
    @Test
    fun `the numbers and rules behind the screens`() {
        assertTrue("static let exactLimit = 15" in swift("UtilitiesBalances.swift"))
        assertTrue("static let partsPerUnit" in swift("UtilitiesBillMath.swift") && "720_720" in swift("UtilitiesBillMath.swift"))
        val links = swift("UtilitiesPaymentLinks.swift")
        for (rule in listOf("^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$", "^[a-z0-9]{1,20}$", "^[a-z0-9]{3,32}$")) assertTrue(rule in links)
        for (domain in listOf("monzo.me", "paypal.me", "revolut.me")) assertTrue(domain in links)
        val recurrence = swift("UtilitiesRecurrence.swift")
        assertTrue("static let maxShares: Int64 = 99" in recurrence)
        assertTrue("static let earliestDays = -62" in recurrence && "static let latestDays = 366" in recurrence)
        // The alert route waits 40 × 0.5 s, the toast 5 s and the return prompt 30 minutes.
        assertTrue("attempts: Int = 40" in swift("UtilitiesBalancePending.swift"))
        assertTrue(".milliseconds(500)" in swift("ViewsBalancesView.swift") && ".seconds(5)" in swift("ViewsBalancesView.swift"))
        assertTrue("< 30 * 60" in swift("ViewsSettleUpSheet.swift"))
        assertEquals(40, com.mwbm.clearlist.core.featureslogic.SettlementAlertRoute.ATTEMPTS)
        assertEquals(500L, com.mwbm.clearlist.core.featureslogic.SettlementAlertRoute.PAUSE_MILLIS)
        assertEquals(5_000L, BalancesViewModel.TOAST_MILLIS)
        assertEquals(-62, com.mwbm.clearlist.core.featureslogic.RecurrenceDraft.EARLIEST_DAYS)
        assertEquals(366, com.mwbm.clearlist.core.featureslogic.RecurrenceDraft.LATEST_DAYS)
        assertEquals(99L, com.mwbm.clearlist.core.featureslogic.QuickExpense.MAX_SHARES)
    }

    /** T8's order of the prompt's choices, and what resets with the account (iOS UtilitiesBalancePending.swift). */
    @Test
    fun `the prompt's choices and its memory are iOS's`() {
        val pending = swift("UtilitiesBalancePending.swift")
        val request = pending.indexOf("if let request, listIDs.contains(request.listID)")
        val focus = pending.indexOf("if let focus, !focusConsidered")
        val next = pending.indexOf("if let next = toConfirm.first(where: { !asked.contains(")
        assertTrue(request in 0 until focus && focus in 0 until next)
        assertTrue("static func reset() { asked = [] }" in pending)
        assertTrue("PaymentPromptMemory.reset()" in swift("ServicesSharedBills.swift"))
    }

    /** The M8 milestone review: the Settle Everything switch says its state, then the total, on both (§9.9). */
    @Test
    fun `the convert switch's spoken value keeps its state`() {
        val ios = swift("ViewsSettleUpSheet.swift")
        assertTrue(".accessibilityValue(convertedPlan.map { BalanceText.convertValue(\$0, isOn: convert) } ?? \"\")" in ios)
        val sheet = File("src/main/kotlin/com/mwbm/clearlist/feature/bills/SettleUpSheet.kt").readText()
        assertTrue("stateDescription = BalanceText.convertValue(plan, convert, locale)" in sheet)
        assertTrue("BalanceText.planTotal(plan, locale) }" !in sheet)
    }

    /** F3 §8: a new expense starts in its name and Return moves to the amount; editing focuses nothing, on both. */
    @Test
    fun `Add Expense starts in the name and moves to the amount`() {
        val ios = swift("ViewsQuickExpenseSheet.swift")
        val gap = "\n" + " ".repeat(20)
        val name = ".focused(\$focus, equals: .name)$gap.submitLabel(.next)$gap.onSubmit { focus = .amount }"
        assertTrue(name in ios)
        assertTrue(".focused(\$focus, equals: .amount)" in ios)
        assertTrue("if editing == nil { focus = .name }" in ios)
        val sheet = File("src/main/kotlin/com/mwbm/clearlist/feature/bills/QuickExpenseSheet.kt").readText()
        assertTrue("NameToAmount(!state.isEditing && !startedInName) { startedInName = true }" in sheet)
        val rows = File("src/main/kotlin/com/mwbm/clearlist/feature/bills/ExpenseFormSections.kt").readText()
        assertTrue("keyboardActions = KeyboardActions(onNext = { amountFocus.requestFocus() })" in rows)
    }
}
