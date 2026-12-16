package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The bill screens' words, identifiers and rules against the Swift they come from (ViewsBillClaimView.swift, ViewsBillEditorView.swift,
 * ViewsBillsListView.swift, ViewsComponentsBillLineRow.swift, ViewsBillShareAmongSheet.swift, ViewsBillTotalsSheet.swift,
 * UtilitiesBill*.swift; holiday plan M7 docs/plans/designs/M7-bills.md §5.8, §8.3), so a change on iOS fails here until Android
 * follows. Android's testTags are iOS's accessibility identifiers.
 */
class BillSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private fun swift(file: String): String = IosSources.swift(file)

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf("bill_untitled", "ViewsBillClaimView.swift", "navigationTitle(bill.merchant ?? \"Bill\")", "Bill"),
            listOf("bill_closed_banner", "ViewsBillClaimView.swift", "Label(\"This bill is closed.\"", "This bill is closed."),
            listOf(
                "bill_compliance",
                "UtilitiesBillText.swift",
                "case .scan: \"Calculated from the receipt",
                "Calculated from the receipt; check before paying.",
            ),
            listOf(
                "bill_compliance_manual",
                "UtilitiesBillText.swift",
                "case .manual: \"Calculated from the lines you entered; check before paying.\"",
                "Calculated from the lines you entered; check before paying.",
            ),
            listOf("bill_claiming_for", "ViewsBillClaimView.swift", "Text(\"Claiming For\")", "Claiming For"),
            listOf("bill_mode_one_paid", "ViewsBillEditorView.swift", "Text(\"One Person Paid\")", "One Person Paid"),
            listOf(
                "bill_mode_pay_at_table",
                "ViewsBillEditorView.swift",
                "Text(\"Everyone Pays at the Table\")",
                "Everyone Pays at the Table",
            ),
            listOf("bill_your_total", "UtilitiesBillText.swift", "\"Your total \\(", "Your total %1\$s"),
            listOf("bill_their_total", "UtilitiesBillText.swift", "'s total", "%1\$s's total %2\$s"),
            listOf("bill_items", "ViewsBillClaimView.swift", "breakdownRow(\"Items\"", "Items"),
            listOf("bill_service", "ViewsBillClaimView.swift", "breakdownRow(\"Service\"", "Service"),
            listOf("bill_tip", "ViewsBillClaimView.swift", "breakdownRow(\"Tip\"", "Tip"),
            listOf("bill_breakdown_tax", "ViewsBillClaimView.swift", "breakdownRow(\"Tax\"", "Tax"),
            listOf("bill_discount", "ViewsBillClaimView.swift", "breakdownRow(\"Discount\"", "Discount"),
            listOf("bill_you_owe", "UtilitiesBillText.swift", "\"You owe \\(", "You owe %1\$s %2\$s"),
            listOf("bill_owes", "UtilitiesBillText.swift", "owes \\(", "%1\$s owes %2\$s %3\$s"),
            listOf("bill_owed_to_you", "UtilitiesBillText.swift", "\"Everyone else owes you", "Everyone else owes you %1\$s"),
            listOf("bill_others_owe", "UtilitiesBillText.swift", "\"Everyone else owes \\(", "Everyone else owes %1\$s %2\$s"),
            listOf("bill_put_in", "UtilitiesBillText.swift", "\"Put in \\(", "Put in %1\$s"),
            listOf("bill_still_unclaimed", "ViewsBillClaimView.swift", "still unclaimed\"", "%1\$s still unclaimed"),
            listOf("bill_progress", "UtilitiesBillText.swift", "claimed\"", "%1\$s of %2\$s claimed"),
            listOf("bill_line_title", "UtilitiesBillText.swift", "\\(line.quantity) × \\(line.name) ·", "%1\$d × %2\$s · %3\$s"),
            listOf("bill_line_title_no_price", "UtilitiesBillText.swift", "\\(line.quantity) × \\(line.name)\"", "%1\$d × %2\$s"),
            listOf("bill_line_unclaimed", "UtilitiesBillText.swift", "unclaimed\" }", "%1\$s unclaimed"),
            listOf("bill_line_mine", "UtilitiesBillText.swift", "\"You have ", "You have %1\$s of %2\$d"),
            listOf("bill_line_theirs", "UtilitiesBillText.swift", "has \\(BillText.units", "%1\$s has %2\$s of %3\$d"),
            listOf("bill_line_value_unclaimed", "UtilitiesBillText.swift", "\", \\(BillText.units(rest)) unclaimed\"", ", %1\$s unclaimed"),
            listOf("bill_claim_all", "ViewsComponentsBillLineRow.swift", "Label(\"Claim All\"", "Claim All"),
            listOf("bill_claim_part", "ViewsComponentsBillLineRow.swift", "Label(\"Claim Part\"", "Claim Part"),
            listOf("bill_part_half", "ViewsComponentsBillLineRow.swift", "Button(\"Half\")", "Half"),
            listOf("bill_part_third", "ViewsComponentsBillLineRow.swift", "Button(\"A Third\")", "A Third"),
            listOf("bill_part_quarter", "ViewsComponentsBillLineRow.swift", "Button(\"A Quarter\")", "A Quarter"),
            listOf("bill_share_among", "ViewsComponentsBillLineRow.swift", "Label(\"Share Among…\"", "Share Among…"),
            listOf("bill_unclaim", "ViewsComponentsBillLineRow.swift", "Label(\"Unclaim\"", "Unclaim"),
            // Edit Line opens the editor, so its menu item ends in an ellipsis; Delete Line only asks first (§18, §21).
            listOf("bill_edit_line_action", "ViewsComponentsBillLineRow.swift", "Label(\"Edit Line…\"", "Edit Line…"),
            listOf("bill_edit_line", "ViewsBillClaimView.swift", ".navigationTitle(\"Edit Line\")", "Edit Line"),
            listOf("bill_delete_line", "ViewsComponentsBillLineRow.swift", "Label(\"Delete Line\"", "Delete Line"),
            listOf("bill_claim_one_more", "ViewsComponentsBillLineRow.swift", "named: \"Claim One More\"", "Claim One More"),
            listOf(
                "bill_line_hint",
                "ViewsComponentsBillLineRow.swift",
                "accessibilityHint(\"Double-tap to claim one more.\")",
                "claim one more",
            ),
            listOf("bill_options", "ViewsBillClaimView.swift", "accessibilityLabel(\"Bill Options\")", "Bill Options"),
            listOf("bill_edit", "ViewsBillEditorView.swift", ": \"Edit Bill\")", "Edit Bill"),
            // The items that open a form end in an ellipsis; those that only ask first don't (§18, §21).
            listOf("bill_menu_edit_expense", "ViewsBillClaimView.swift", "Label(\"Edit Expense…\"", "Edit Expense…"),
            listOf("bill_menu_edit", "ViewsBillClaimView.swift", "Label(\"Edit Bill…\"", "Edit Bill…"),
            listOf("bill_split_rest", "ViewsBillClaimView.swift", "Label(\"Split the Rest Evenly\"", "Split the Rest Evenly"),
            listOf("bill_everyone", "ViewsBillClaimView.swift", "Label(\"Everyone's Totals\"", "Everyone's Totals"),
            listOf("bill_share_summary", "ViewsBillClaimView.swift", "Label(\"Share Summary\"", "Share Summary"),
            listOf("bill_share_text", "ViewsBillClaimView.swift", "Label(\"Share as Text\"", "Share as Text"),
            listOf("bill_share_image", "ViewsBillClaimView.swift", "Label(\"Share as Image\"", "Share as Image"),
            listOf("bill_close", "ViewsBillClaimView.swift", "Label(\"Close Bill\"", "Close Bill"),
            listOf("bill_reopen", "ViewsBillClaimView.swift", "Label(\"Reopen Bill\"", "Reopen Bill"),
            listOf("bill_delete", "ViewsBillClaimView.swift", "Button(\"Delete Bill\", role: .destructive)", "Delete Bill"),
            listOf("bill_delete", "ViewsBillClaimView.swift", "Label(\"Delete Bill\"", "Delete Bill"),
            listOf("bill_split_rest_title", "ViewsBillClaimView.swift", ".alert(\"Split the Rest Evenly?\"", "Split the Rest Evenly?"),
            // M9.10 (iOS 9bb2a7b4): the message moved to UtilitiesBillText.splitRestMessage and has two forms and an ending.
            listOf(
                "bill_split_rest_message",
                "UtilitiesBillText.swift",
                ": \"The unclaimed \\(amount) is shared equally by everyone on the bill.\"",
                "The unclaimed %1\$s is shared equally by everyone on the bill.",
            ),
            listOf(
                "bill_split_rest_message_leaving_out",
                "UtilitiesBillText.swift",
                "? \"The unclaimed \\(amount) is shared equally, leaving out anyone who didn't have a line.\"",
                "The unclaimed %1\$s is shared equally, leaving out anyone who didn't have a line.",
            ),
            // iOS appends " <amount> that nobody had stays unclaimed." after a space; Android's string is the sentence, joined by a space.
            listOf(
                "bill_split_rest_stays",
                "UtilitiesBillText.swift",
                "text += \" \\(money(left, bill.currency, locale)) that nobody had stays unclaimed.\"",
                "%1\$s that nobody had stays unclaimed.",
            ),
            listOf("bill_none", "ViewsComponentsBillLineRow.swift", "Label(\"None\"", "None"),
            listOf("bill_none_mine", "UtilitiesBillText.swift", "return \"I Didn't Have Any\"", "I Didn't Have Any"),
            listOf("bill_none_theirs", "UtilitiesBillText.swift", "return \"\\(name) Didn't Have Any\"", "%1\$s Didn't Have Any"),
            listOf("bill_none_undo", "UtilitiesBillText.swift", "return \"Undo Didn't Have Any\"", "Undo Didn't Have Any"),
            listOf(
                "bill_had_none_caption",
                "UtilitiesBillText.swift",
                "(\"Didn't have any: \\(who.joined(separator: \", \"))\", false)",
                "Didn't have any: %1\$s",
            ),
            listOf("bill_nobody_had_this", "UtilitiesBillText.swift", "static let nobodyHadThis = \"Nobody had this\"", "Nobody had this"),
            listOf("bill_line_none_mine", "UtilitiesBillText.swift", "? \"You didn't have any\" :", "You didn't have any"),
            listOf("bill_line_none_theirs", "UtilitiesBillText.swift", ": \"\\(\$0.name) didn't have any\"", "%1\$s didn't have any"),
            listOf("bill_share_among_had_none", "ViewsBillShareAmongSheet.swift", "Text(\"Didn't have any\")", "Didn't have any"),
            listOf("bill_split_evenly", "ViewsBillClaimView.swift", "Button(\"Split Evenly\")", "Split Evenly"),
            listOf("bill_close_title", "ViewsBillClaimView.swift", ".alert(\"Close This Bill?\"", "Close This Bill?"),
            listOf("bill_close_message", "ViewsBillClaimView.swift", "Close it anyway?", "%1\$s is still unclaimed. Close it anyway?"),
            listOf("bill_delete_title", "ViewsBillClaimView.swift", ".alert(\"Delete This Bill?\"", "Delete This Bill?"),
            listOf(
                "bill_delete_shared",
                "ViewsBillClaimView.swift",
                "It's removed for everyone on the list.",
                "It's removed for everyone on the list.",
            ),
            listOf("bill_delete_personal", "ViewsBillClaimView.swift", "This can't be undone.", "This can't be undone."),
            listOf("bill_delete_line_title", "ViewsBillClaimView.swift", ".alert(\"Delete This Line?\"", "Delete This Line?"),
            listOf(
                "bill_delete_line_message",
                "ViewsBillClaimView.swift",
                "Its claims are removed with it.",
                "Its claims are removed with it.",
            ),
            listOf("bill_cancel", "ViewsBillClaimView.swift", "Button(\"Cancel\", role: .cancel)", "Cancel"),
            listOf("bill_done", "ViewsBillClaimView.swift", "BarButton(\"Done\"", "Done"),
            listOf("bill_qty", "ViewsBillClaimView.swift", "Text(\"Quantity: \\(quantity)\")", "Quantity: %1\$d"),
            listOf("bill_line_name", "ViewsBillClaimView.swift", "TextField(\"Item\"", "Item"),
            listOf("bill_line_total", "ViewsBillClaimView.swift", "TextField(\"Price\"", "Price"),
            listOf("bill_save_line", "ViewsBillClaimView.swift", "Button(\"Save\")", "Save"),
            listOf("bill_share_among_title", "ViewsBillShareAmongSheet.swift", "navigationTitle(\"Share Among\")", "Share Among"),
            listOf(
                "bill_share_among_footer",
                "ViewsBillShareAmongSheet.swift",
                "Split evenly between",
                "Split evenly between the people you choose.",
            ),
            listOf("bill_share_confirm", "ViewsBillShareAmongSheet.swift", "Button(\"Share\")", "Share"),
            listOf("bill_guest", "ViewsBillShareAmongSheet.swift", "Text(\"Guest\")", "Guest"),
            listOf("bill_unclaimed", "ViewsBillTotalsSheet.swift", "name: \"Unclaimed\"", "Unclaimed"),
            listOf("bill_cash_over", "ViewsBillTotalsSheet.swift", "Rounded up for cash", "Rounded up for cash: %1\$s over the bill."),
            listOf("bill_summary_total", "UtilitiesBillText.swift", "\"Total \\(", "Total %1\$s"),
            listOf("bill_summary_total_paid_by", "UtilitiesBillText.swift", " · paid by ", "Total %1\$s · paid by %2\$s"),
            listOf("bill_summary_put_in", "UtilitiesBillText.swift", "(put in ", "(put in %1\$s)"),
            listOf("bill_summary_unclaimed", "UtilitiesBillText.swift", "\"Unclaimed \\(", "Unclaimed %1\$s"),
            listOf(
                "bill_currency_footer",
                "ViewsCurrencyPickerView.swift",
                "Text(\"Changes how amounts are shown. Amounts aren't converted.\")",
                "Changes how amounts are shown. Amounts aren't converted.",
            ),
            listOf("bill_currency_all", "ViewsCurrencyPickerView.swift", "Section(\"All Currencies\")", "All Currencies"),
            listOf("bill_currency_search", "ViewsCurrencyPickerView.swift", "prompt: \"Search currencies\"", "Search currencies"),
            listOf("bill_summary_preview", "ViewsBillClaimView.swift", "SharePreview(\"Bill summary\"", "Bill summary"),
            listOf("bill_new", "ViewsBillEditorView.swift", "\"New Bill\"", "New Bill"),
            listOf("bill_save", "ViewsBillEditorView.swift", "Button(\"Save Bill\"", "Save Bill"),
            listOf("bill_section_where", "ViewsBillEditorView.swift", "Text(\"Where and When\")", "Where and When"),
            listOf("bill_merchant_placeholder", "ViewsBillEditorView.swift", "TextField(\"Restaurant or shop\"", "Restaurant or shop"),
            listOf("bill_date", "ViewsBillEditorView.swift", "DatePicker(\"Date\"", "Date"),
            listOf("bill_add_date", "ViewsBillEditorView.swift", "Button(\"Add Date\")", "Add Date"),
            listOf("bill_remove_date", "ViewsBillEditorView.swift", "accessibilityLabel(\"Remove Date\")", "Remove Date"),
            listOf("bill_currency", "ViewsBillEditorView.swift", "LabeledContent(\"Currency\"", "Currency"),
            listOf(
                "bill_currency_guessed",
                "ViewsBillEditorView.swift",
                "Check the currency",
                "Check the currency: it wasn't printed on the bill.",
            ),
            listOf("bill_section_lines", "ViewsBillEditorView.swift", "Section(\"Lines\")", "Lines"),
            listOf("bill_add_line", "ViewsBillEditorView.swift", "Label(\"Add Line\"", "Add Line"),
            listOf("bill_line_quantity", "ViewsBillEditorView.swift", "TextField(\"Qty\"", "Qty"),
            listOf("bill_line_quantity_label", "ViewsBillEditorView.swift", "Stepper(\"Quantity\"", "Quantity"),
            listOf("bill_line_quantity_label", "ViewsBillEditorView.swift", ".accessibilityLabel(\"Quantity\")", "Quantity"),
            listOf("bill_section_extras", "ViewsBillEditorView.swift", "Text(\"Extras\")", "Extras"),
            listOf("bill_tax_added", "ViewsBillEditorView.swift", "extraRow(\"Tax Added\"", "Tax Added"),
            listOf("bill_split", "ViewsBillEditorView.swift", "Picker(\"Split\"", "Split"),
            listOf("bill_split_pro_rata", "ViewsBillEditorView.swift", "Text(\"By What They Had\")", "By What They Had"),
            listOf("bill_split_equal", "ViewsBillEditorView.swift", "Text(\"Equally\")", "Equally"),
            listOf("bill_tax_included", "ViewsBillEditorView.swift", "is already in the prices.", "VAT of %1\$s is already in the prices."),
            listOf("bill_lines_total", "ViewsBillEditorView.swift", "Text(\"Lines Total\")", "Lines Total"),
            listOf("bill_total", "ViewsBillEditorView.swift", "Text(\"Bill Total\")", "Bill Total"),
            listOf(
                "bill_total_mismatch",
                "ViewsBillEditorView.swift",
                "The receipt says",
                "The receipt says %1\$s. Check the lines and extras.",
            ),
            listOf(
                "bill_discount_too_big",
                "ViewsBillEditorView.swift",
                "The discount can't be more than the lines.",
                "The discount can't be more than the lines.",
            ),
            listOf("bill_section_people", "ViewsBillEditorView.swift", "Section(\"Who Was There?\")", "Who Was There?"),
            listOf("bill_you", "ViewsBillEditorView.swift", "name: \"You\"", "You"),
            listOf("bill_member", "ViewsBillEditorView.swift", "\"Member\"", "Member"),
            listOf("bill_add_guest", "ViewsBillEditorView.swift", ".alert(\"Add Guest\"", "Add Guest"),
            listOf("bill_add_guest_action", "ViewsBillEditorView.swift", "Label(\"Add Guest…\"", "Add Guest…"),
            listOf("bill_add_guest_action", "ViewsQuickExpenseSheet.swift", "Label(\"Add Guest…\"", "Add Guest…"),
            listOf("bill_add_guest_action", "ViewsRecurringBillsView.swift", "Label(\"Add Guest…\"", "Add Guest…"),
            listOf("bill_guest_name", "ViewsBillEditorView.swift", "TextField(\"Name\"", "Name"),
            listOf("bill_guest_add", "ViewsBillEditorView.swift", "Button(\"Add\")", "Add"),
            listOf("bill_former_member", "UtilitiesBillText.swift", "\"Former member\"", "Former member"),
            listOf("bill_remove_person", "ViewsBillEditorView.swift", ".alert(\"Remove \\(removalName)?\"", "Remove %1\$s?"),
            listOf(
                "bill_remove_person_message",
                "ViewsBillEditorView.swift",
                "Text(\"Their claims become unclaimed.\")",
                "Their claims become unclaimed.",
            ),
            listOf("bill_remove", "ViewsBillEditorView.swift", "Button(\"Remove\", role: .destructive)", "Remove"),
            listOf("bill_section_paying", "ViewsBillEditorView.swift", "Section(\"Who's Paying?\")", "Who's Paying?"),
            listOf("bill_paid_by", "ViewsBillEditorView.swift", "Picker(\"Paid By\"", "Paid By"),
            listOf("bill_saved_with_note", "ViewsBillEditorView.swift", ".alert(\"Saved, With a Note\"", "Saved, With a Note"),
            listOf("bill_ok", "ViewsBillEditorView.swift", "Button(\"OK\", role: .cancel)", "OK"),
            listOf("bill_save_failed", "ViewsBillEditorView.swift", ".alert(\"Couldn't Save This Bill\"", "Couldn't Save This Bill"),
            listOf("bill_change_failed", "ViewsBillRefusals.swift", ".alert(\"Couldn't Change This Bill\"", "Couldn't Change This Bill"),
            listOf(
                "bill_payer_gone",
                "UtilitiesBillEditPlan.swift",
                "The person who paid was removed",
                "The person who paid was removed by someone else, so the payer was left as it is.",
            ),
            listOf(
                "bill_line_removed",
                "UtilitiesBillEditPlan.swift",
                "was removed by someone else, so your change",
                "“%1\$s” was removed by someone else, so your change to it was skipped.",
            ),
            listOf("bills_title", "ViewsBillsListView.swift", "navigationTitle(\"Bills\")", "Bills"),
            listOf("bills_scan", "ViewsBillsListView.swift", "BarIcon(\"Scan Bill\"", "Scan Bill"),
            listOf("bills_add", "ViewsBillsListView.swift", "BarIcon(\"Add Bill\"", "Add Bill"),
            listOf("bills_row_closed", "ViewsBillsListView.swift", "[\"Closed\"]", "Closed"),
            listOf("bills_row_owe", "UtilitiesBillText.swift", "\"You owe \\(", "You owe %1\$s %2\$s"),
            listOf("bills_row_owed", "UtilitiesBillText.swift", "\"You're owed", "You're owed %1\$s"),
            listOf("bills_row_even", "UtilitiesBillText.swift", "\"You're even\"", "You're even"),
            listOf("bills_empty_title", "ViewsBillsListView.swift", "ContentUnavailableView(\"No Bills Yet\"", "No Bills Yet"),
            listOf(
                "bills_empty_message",
                "ViewsBillsListView.swift",
                "Scan a bill to split it",
                "Scan a bill to split it with the people you were with.",
            ),
        )

    @Test
    fun `every bill string is iOS's text, found in the Swift it comes from`() {
        val problems =
            table.mapNotNull { (name, file, snippet, value) ->
                when {
                    strings[name] != value -> "$name is ${strings[name]}, not $value"
                    snippet !in swift(file) -> "$file doesn't have $snippet"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    /** Each identifier: the Swift file, the identifier as Swift writes it (interpolations and all), and Android's tag. */
    private val identifiers =
        listOf(
            Triple("ViewsBillClaimView.swift", "bill-done", BillTags.DONE),
            Triple("ViewsBillClaimView.swift", "bill-closed", BillTags.CLOSED),
            Triple("ViewsBillClaimView.swift", "bill-compliance", BillTags.COMPLIANCE),
            Triple("ViewsBillClaimView.swift", "bill-progress", BillTags.PROGRESS),
            Triple("ViewsBillClaimView.swift", "bill-claiming-for-\\(name)", BillTags.claimingFor("\\(name)")),
            Triple("ViewsBillClaimView.swift", "bill-your-total", BillTags.YOUR_TOTAL),
            Triple("ViewsBillClaimView.swift", "bill-owe", BillTags.OWE),
            Triple("ViewsBillClaimView.swift", "bill-put-in", BillTags.PUT_IN),
            Triple("ViewsBillClaimView.swift", "bill-unclaimed", BillTags.UNCLAIMED),
            Triple("ViewsBillClaimView.swift", "bill-breakdown-\\(id)", BillTags.breakdown("\\(id)")),
            Triple("ViewsBillClaimView.swift", "bill-edit\"", BillTags.EDIT + "\""),
            Triple("ViewsBillClaimView.swift", "bill-split-rest", BillTags.SPLIT_REST),
            Triple("ViewsBillClaimView.swift", "bill-people\"", BillTags.PEOPLE + "\""),
            Triple("ViewsBillClaimView.swift", "bill-share-summary", BillTags.SHARE_SUMMARY),
            Triple("ViewsBillClaimView.swift", "bill-close\"", BillTags.CLOSE + "\""),
            Triple("ViewsBillClaimView.swift", "bill-reopen", BillTags.REOPEN),
            Triple("ViewsBillClaimView.swift", "bill-delete\"", BillTags.DELETE + "\""),
            Triple("ViewsBillClaimView.swift", "bill-menu", BillTags.MENU),
            Triple("ViewsBillClaimView.swift", "bill-toast", BillTags.TOAST),
            Triple("ViewsBillClaimView.swift", "bill-edit-line-name", BillTags.EDIT_LINE_NAME),
            Triple("ViewsBillClaimView.swift", "bill-edit-line-quantity", BillTags.EDIT_LINE_QUANTITY),
            Triple("ViewsBillClaimView.swift", "bill-edit-line-price", BillTags.EDIT_LINE_PRICE),
            Triple("ViewsBillClaimView.swift", "bill-line-\\(line.name)", BillTags.line("\\(line.name)")),
            Triple("ViewsBillClaimView.swift", "bill-had-none-\\(line.name)", BillTags.hadNone("\\(line.name)")),
            Triple("ViewsBillEditorView.swift", "bill-cancel", BillTags.CANCEL),
            Triple("ViewsBillEditorView.swift", "bill-save\"", BillTags.SAVE + "\""),
            Triple("ViewsBillEditorView.swift", "bill-merchant", BillTags.MERCHANT),
            Triple("ViewsBillEditorView.swift", "bill-date-remove", BillTags.DATE_REMOVE),
            Triple("ViewsBillEditorView.swift", "bill-date\"", BillTags.DATE + "\""),
            Triple("ViewsBillEditorView.swift", "bill-currency", BillTags.CURRENCY),
            Triple("ViewsBillEditorView.swift", "bill-add-line", BillTags.ADD_LINE),
            Triple("ViewsBillEditorView.swift", "bill-too-many-lines", BillTags.TOO_MANY_LINES),
            Triple("ViewsBillEditorView.swift", "bill-line-name-\\(index)", BillTags.lineName(0).replace("0", "\\(index)")),
            Triple("ViewsBillEditorView.swift", "bill-line-quantity-\\(index)", BillTags.lineQuantity(0).replace("0", "\\(index)")),
            Triple("ViewsBillEditorView.swift", "bill-line-stepper-\\(index)", BillTags.lineStepper(0).replace("0", "\\(index)")),
            Triple("ViewsBillEditorView.swift", "bill-line-total-\\(index)", BillTags.lineTotal(0).replace("0", "\\(index)")),
            Triple("ViewsBillEditorView.swift", "bill-\\(id)", BillTags.extra("\\(id)")),
            Triple("ViewsBillEditorView.swift", "bill-split-\\(id)", BillTags.split("\\(id)")),
            Triple("ViewsBillEditorView.swift", "bill-lines-total", BillTags.LINES_TOTAL),
            Triple("ViewsBillEditorView.swift", "bill-total\"", BillTags.TOTAL + "\""),
            Triple("ViewsBillEditorView.swift", "bill-total-mismatch", BillTags.TOTAL_MISMATCH),
            Triple("ViewsBillEditorView.swift", "bill-discount-too-big", BillTags.DISCOUNT_TOO_BIG),
            Triple("ViewsBillEditorView.swift", "bill-too-large", BillTags.TOO_LARGE),
            Triple("ViewsBillEditorView.swift", "bill-add-guest", BillTags.ADD_GUEST),
            Triple("ViewsBillEditorView.swift", "bill-suggest-\\(name)", BillTags.suggest("\\(name)")),
            Triple("ViewsBillEditorView.swift", "bill-person-\\(value.name)", BillTags.person("\\(value.name)")),
            Triple("ViewsBillEditorView.swift", "bill-mode", BillTags.MODE),
            Triple("ViewsBillEditorView.swift", "bill-payer", BillTags.PAYER),
            Triple("ViewsBillShareAmongSheet.swift", "bill-share-among-\\(person.name)", BillTags.shareAmong("\\(person.name)")),
            Triple("ViewsBillShareAmongSheet.swift", "bill-share-confirm", BillTags.SHARE_CONFIRM),
            Triple("ViewsBillTotalsSheet.swift", "bill-people-unclaimed", BillTags.PEOPLE_UNCLAIMED),
            Triple("ViewsBillTotalsSheet.swift", "bill-cash-over", BillTags.CASH_OVER),
            Triple("ViewsBillTotalsSheet.swift", "bill-people-\\(names.name(person))", BillTags.personTotal("\\(names.name(person))")),
            Triple("ViewsBillsListView.swift", "bills-done", BillTags.BILLS_DONE),
            Triple("ViewsBillsListView.swift", "bills-empty", BillTags.BILLS_EMPTY),
            Triple("ViewsBillsListView.swift", "bills-scan", BillTags.BILLS_SCAN),
            Triple("ViewsBillsListView.swift", "bills-add", BillTags.BILLS_ADD),
            Triple("ViewsBillsListView.swift", "bill-row-\\(title)", BillTags.row("\\(title)")),
        )

    @Test
    fun `every identifier is iOS's and Android's tag is the same`() {
        val problems =
            identifiers.mapNotNull { (file, swiftId, tag) ->
                val quoted = if (swiftId.endsWith("\"")) swiftId else swiftId + "\""
                val expected = swiftId.removeSuffix("\"")
                when {
                    "\"" + quoted !in swift(file) -> "$file doesn't have \"$swiftId"
                    tag.removeSuffix("\"") != expected -> "$file: Android's tag is $tag, iOS's $expected"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test
    fun `the logic pins hold on both platforms`() {
        assertTrue("static let partsPerUnit: Int64 = 720_720" in swift("UtilitiesBillMath.swift"))
        assertEquals(720_720L, com.mwbm.clearlist.core.featureslogic.BillMath.PARTS_PER_UNIT)
        assertTrue("ServerBounds.billText(name, limit: ServerBounds.billGuestNameLength)" in swift("UtilitiesBillEditorForm.swift"))
        val form = File("src/main/kotlin/com/mwbm/clearlist/feature/bills/BillEditorForm.kt").readText()
        assertTrue("ServerBounds.billText(name, ServerBounds.BILL_GUEST_NAME_LENGTH)" in form)
        // The editor's rules: the step order, the 1970 floor and the 300 line cap (UtilitiesBillEditPlan.swift, UtilitiesBillText.swift).
        assertTrue("static var earliest: Date" in swift("UtilitiesBillText.swift"))
        assertTrue("billMaxLines" in swift("UtilitiesBillEditorForm.swift"))
    }

    @Test
    fun `the strings the data layer owns are iOS's`() {
        val errors = swift("ServicesBillStore.swift")
        for (text in listOf(
            "This bill is closed.",
            "You can't change this bill.",
            "Someone already claimed the rest of",
            "Unclaim some of",
        )) {
            assertTrue("$text in iOS", text in errors)
        }
        assertTrue("The discount can't be more than the lines." in swift("UtilitiesBillEditPlan.swift"))
    }

    /**
     * M9.10's rules (iOS 9bb2a7b4): each is the Swift condition and the Android condition that ports it, so a change on either side
     * fails here. The behaviours are `BillPresentationTest`'s and `BillClaimViewModelTest`'s.
     */
    @Test
    fun `the I didn't have any rules read as iOS's do`() {
        val text = swift("UtilitiesBillText.swift")
        val kotlin = File("../../core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/BillPresentation.kt").readText()
        val pairs =
            listOf(
                // The None control: open bill, canMark, no parts held; the capsule needs parts left or a mark to undo.
                "guard canMark, bill.isOpen else { return nil }" to "if (!canMark || !bill.isOpen) return null",
                "guard held == 0 else { return nil }" to "if (held != 0L) return null",
                "showsCapsule: isOn || index.unclaimedParts(line: line.id) > 0" to
                    "showsCapsule = isOn || index.unclaimedParts(line.id) > 0",
                // The caption: every participant, and parts left, for the warning.
                "!people.isEmpty && people.allSatisfy { isMarked(\$0.id, line: line) }" to
                    "people.isNotEmpty() && people.all { isMarked(it.id, line) }",
                "if allHadNone(line: line), index.unclaimedParts(line: line) > 0" to
                    "if (allHadNone(line) && index.unclaimedParts(line) > 0)",
                // Counted marks, never the raw ones.
                "marks = BillMath.countedHadNone(bill.input)" to "BillMath.countedHadNone(bill.input)",
                // Split the Rest: managers, open, something to change; shared is what the action takes off the unclaimed.
                "manages && bill.isOpen && !BillMath.splitTheRestEvenly(bill.input).isEmpty" to
                    "manages && bill.isOpen && BillMath.splitTheRestEvenly(bill.input).isNotEmpty()",
                "let shared = (before?.unclaimed.total ?? 0) - (after?.unclaimed.total ?? 0)" to
                    "val shared = (before?.unclaimed?.total ?: 0L) - (after?.unclaimed?.total ?: 0L)",
                "!(marks[\$0.id] ?? []).isEmpty && index.unclaimedParts(line: \$0.id) > 0" to
                    "!marks[it.id].isNullOrEmpty() && index.unclaimedParts(it.id) > 0",
                "if let left = after?.unclaimed.total, left > 0" to "facts.stillUnclaimed.takeIf { it > 0 }",
                // The pick banner: a counted mark on my place counts as having looked.
                "let marked = BillMath.countedHadNone(bill.input).values.contains { \$0.contains(mine.id) }" to
                    "val marked = BillMath.countedHadNone(bill.input).values.any { mine.id in it }",
            )
        val problems =
            pairs.mapNotNull { (swiftText, android) ->
                val sources = text + kotlin + File("src/main/kotlin/com/mwbm/clearlist/feature/bills/BillSentences.kt").readText()
                when {
                    swiftText !in text && swiftText.removePrefix("let ") !in text -> "iOS has no: $swiftText"
                    android !in sources -> "Android has no: $android"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
        // Who may mark: the store's rule, or for a person not on the bill yet an open bill and (shared) the extras probe.
        val claim = swift("ViewsBillClaimView.swift")
        assertTrue("return bill.isOpen && (!ref.isShared || SharedBills.shared.extrasAvailable == true)" in claim)
        val model = File("src/main/kotlin/com/mwbm/clearlist/feature/bills/BillClaimViewModel.kt").readText()
        assertTrue("else -> bill.isOpen && (!ref.isShared || extras == true)" in model)
        assertTrue("if let target { return store.canMarkHadNone(for: target, in: bill) }" in claim)
        assertTrue("target != null -> store.canMarkHadNone(target, bill)" in model)
        // Marking joins the bill first; Share Among gets the line's counted marks.
        assertTrue("who = try store.addParticipant(.me, bill: bill.id)" in claim)
        assertTrue("who = store.addParticipant(BillPerson.Me, bill.id)" in model)
        assertTrue("hadNone: BillMath.countedHadNone(current.input)[line.id] ?? []," in claim)
        assertTrue(
            "BillMath.countedHadNone(bill.input)" in File("src/main/kotlin/com/mwbm/clearlist/feature/bills/BillClaimScreen.kt").readText(),
        )
        // The capsule's identifier and its 44-point floor (Android: 48 dp).
        assertTrue("minWidth: 44, minHeight: 44" in swift("ViewsComponentsBillLineRow.swift"))
    }
}
