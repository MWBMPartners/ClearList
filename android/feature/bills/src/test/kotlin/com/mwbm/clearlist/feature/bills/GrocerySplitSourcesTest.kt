package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The grocery split's words, identifiers and rules against the Swift they come from (ViewsGrocerySplitSheet.swift, ViewsBillEditorView.swift,
 * UtilitiesBillEditorForm.swift; holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7, §1.8), so a change on iOS fails
 * here until Android follows. Android's testTags are iOS's accessibility identifiers. Every new iOS string and identifier of the commit that
 * added the split sheet has a decision here.
 */
class GrocerySplitSourcesTest {
    private val strings: Map<String, String> by lazy {
        val nodes =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/values/strings_grocery_split.xml"))
                .getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    private fun swift(file: String): String = IosSources.swift(file)

    /** The source of the type or extension that starts at [marker] and runs to the next top-level declaration. */
    private fun body(
        file: String,
        marker: String,
    ): String {
        val source = swift(file)
        val start = source.indexOf(marker)
        check(start >= 0) { "$marker isn't in $file" }
        val end =
            Regex(
                """\n(?:struct|enum|extension|private extension|final class|class) """,
            ).find(source, start + marker.length)?.range?.first
        return source.substring(start, end ?: source.length)
    }

    private val table =
        listOf(
            listOf("bill_split_receipt_title", "ViewsGrocerySplitSheet.swift", ".navigationTitle(\"Split Receipt\")", "Split Receipt"),
            listOf(
                "bill_split_matching",
                "ViewsGrocerySplitSheet.swift",
                "ProgressView(\"Matching items to people…\")",
                "Matching items to people…",
            ),
            listOf("bill_section_who_had_what", "ViewsBillEditorView.swift", "Text(\"Who Had What\")", "Who Had What"),
            listOf(
                "bill_split_matched",
                "ViewsBillEditorView.swift",
                "Text(\"\\(note.matchedLines) of \\(note.totalLines) lines matched to the list.\")",
                "%1\$d of %2\$d lines matched to the list.",
            ),
            listOf(
                "bill_split_footer",
                "ViewsBillEditorView.swift",
                "Text(\"Items go to whoever they're assigned to, or whoever added them. The rest stay unclaimed for people to pick.\")",
                "Items go to whoever they're assigned to, or whoever added them. The rest stay unclaimed for people to pick.",
            ),
            listOf(
                "bill_split_offline",
                "ViewsBillEditorView.swift",
                "Text(\"You're offline, so items are matched to who added them by name.\")",
                "You're offline, so items are matched to who added them by name.",
            ),
            listOf("bill_assign_everyone", "ViewsBillEditorView.swift", "Label(\"Everyone\", systemImage: \"checkmark\")", "Everyone"),
            listOf(
                "bill_assign_two",
                "UtilitiesBillEditorForm.swift",
                "case 2: return \"\\(people[0].name) & \\(people[1].name)\"",
                "%1\$s & %2\$s",
            ),
            listOf(
                "bill_assign_shared",
                "UtilitiesBillEditorForm.swift",
                "default: return \"Shared by \\(people.count)\"",
                "Shared by %1\$d",
            ),
            listOf(
                "bill_assign_hint",
                "ViewsBillEditorView.swift",
                ".accessibilityHint(\"Double-tap to choose who had it.\")",
                "choose who had it",
            ),
            listOf("bill_split_open", "ViewsGrocerySplitSheet.swift", "Button(\"Open Split\") { saved = existing }", "Open Split"),
            listOf(
                "bill_split_already",
                "ViewsGrocerySplitSheet.swift",
                ".alert(\"Receipt Already Split\", isPresented: \$showAlreadySplit)",
                "Receipt Already Split",
            ),
            listOf(
                "bill_split_already_message",
                "ViewsGrocerySplitSheet.swift",
                "Text(\"This receipt has a split on this list. Open it to see who had what.\")",
                "This receipt has a split on this list. Open it to see who had what.",
            ),
            listOf("bill_split_already_ok", "ViewsGrocerySplitSheet.swift", "Button(\"OK\", role: .cancel) { dismiss() }", "OK"),
        )

    @Test
    fun `every grocery split string is iOS's text, from the Swift that shows it`() {
        for ((name, file, snippet, android) in table) {
            assertTrue("$name: $snippet isn't in $file", swift(file).contains(snippet))
            assertEquals(name, android, strings[name])
        }
    }

    @Test
    fun `the strings file holds exactly these strings`() {
        assertEquals(table.map { it[0] }.toSet(), strings.keys)
    }

    @Test
    fun `Unclaimed is the editor's own existing string`() {
        // iOS: the menu's `Unclaimed` and the label for a line nobody has are one word; Android reuses `bill_unclaimed`, not a copy.
        assertTrue(swift("ViewsBillEditorView.swift").contains("Label(\"Unclaimed\", systemImage: \"checkmark\")"))
        assertTrue(swift("UtilitiesBillEditorForm.swift").contains("case 0: return \"Unclaimed\""))
        assertEquals(null, strings["bill_unclaimed"])
    }

    @Test
    fun `the identifiers are iOS's accessibility identifiers`() {
        val editor = body("ViewsBillEditorView.swift", "struct BillEditorView")
        assertTrue(editor.contains(".accessibilityIdentifier(\"bill-assign-\\(index)\")"))
        assertEquals("bill-assign-3", GrocerySplitTags.assign(3))
        assertTrue(editor.contains(".accessibilityIdentifier(\"bill-split-matched\")"))
        assertEquals("bill-split-matched", GrocerySplitTags.MATCHED)
        assertTrue(editor.contains(".accessibilityIdentifier(\"bill-split-offline\")"))
        assertEquals("bill-split-offline", GrocerySplitTags.OFFLINE)
        val sheet = body("ViewsGrocerySplitSheet.swift", "struct GrocerySplitSheet")
        assertTrue(sheet.contains(".accessibilityIdentifier(\"bill-split-matching\")"))
        assertEquals("bill-split-matching", GrocerySplitTags.MATCHING)
        assertTrue(sheet.contains(".accessibilityIdentifier(\"receipt-open-split\")"))
        assertEquals("receipt-open-split", GrocerySplitTags.OPEN_SPLIT)
        // The sheet's own Cancel and Done are the editor's and the claim screen's.
        assertTrue(sheet.contains(".accessibilityIdentifier(\"bill-cancel\")") && sheet.contains(".accessibilityIdentifier(\"bill-done\")"))
        assertEquals("bill-cancel", BillTags.CANCEL)
        assertEquals("bill-done", BillTags.DONE)
    }

    @Test
    fun `Who Had What follows Lines, and a grocery split is titled Split Receipt`() {
        val editor = body("ViewsBillEditorView.swift", "struct BillEditorView")
        assertTrue(editor.indexOf("linesSection") < editor.indexOf("if form.isGrocerySplit { whoHadWhatSection }"))
        assertTrue(editor.indexOf("if form.isGrocerySplit { whoHadWhatSection }") < editor.indexOf("extrasSection"))
        assertTrue(editor.contains(".navigationTitle(isNew ? (form.isGrocerySplit ? \"Split Receipt\" : \"New Bill\") : \"Edit Bill\")"))
    }

    @Test
    fun `the row's menu offers Unclaimed, each person on the bill and Everyone, with a checkmark on the choice`() {
        val row = body("ViewsBillEditorView.swift", "private func assignRow")
        val unclaimed = row.indexOf("Button { form.assign(line.id, to: []) }")
        val people = row.indexOf("ForEach(form.included)")
        val everyone = row.indexOf("Button { form.assignEveryone(line.id) }")
        assertTrue(unclaimed in 0 until people && people < everyone)
        assertTrue(row.contains("form.isOnlyAssignee(person, of: line)") && row.contains("form.isEveryoneAssigned(line)"))
        // One element per line: its label is the name, its value the menu's label.
        assertTrue(row.contains(".accessibilityLabel(line.name)") && row.contains(".accessibilityValue(text)"))
        // At accessibility sizes the value moves under the name.
        assertTrue(row.contains("typeSize.isAccessibilitySize"))
        // Unclaimed reads in the warning colour.
        assertTrue(row.contains("unclaimed ? Color.warningText"))
    }

    @Test
    fun `the footer reads the matched count, the rule, then the offline note`() {
        val section = body("ViewsBillEditorView.swift", "private var whoHadWhatSection")
        val matched = section.indexOf("lines matched to the list.")
        val rule = section.indexOf("The rest stay unclaimed for people to pick.")
        val offline = section.indexOf("You're offline")
        assertTrue(matched in 0 until rule && rule < offline)
        assertTrue(section.contains("if form.grocery?.offline == true"))
    }

    @Test
    fun `an already split receipt is said by the caller, not by the editor's error alert`() {
        val editor = body("ViewsBillEditorView.swift", "struct BillEditorView")
        assertTrue(editor.contains("catch BillStoreError.alreadySplit where onAlreadySplit != nil"))
        val sheet = body("ViewsGrocerySplitSheet.swift", "struct GrocerySplitSheet")
        assertTrue(sheet.contains("onAlreadySplit: { alreadySplit(receipt) }"))
        // Open Split shows the bill already there, OK closes the sheet.
        assertTrue(
            sheet.contains("Button(\"Open Split\") { saved = existing }") && sheet.contains("Button(\"OK\", role: .cancel) { dismiss() }"),
        )
    }

    @Test
    fun `the sheet can't be swiped away, matches first, then edits, then shows the claim screen with Done`() {
        val sheet = body("ViewsGrocerySplitSheet.swift", "struct GrocerySplitSheet")
        assertTrue(sheet.contains(".interactiveDismissDisabled(true)"))
        // The editor once there is a draft, the matching screen until then.
        val editor = sheet.indexOf("BillEditorView(mode: .new(prepared.draft, list: request.target)")
        assertTrue(
            sheet.indexOf("if let prepared {") in 0 until editor && editor < sheet.indexOf("} else {\n                        matching"),
        )
        assertTrue(sheet.contains("BillClaimView(ref: ref, embedded: true)") && sheet.contains("Button(\"Done\") { dismiss() }"))
    }

    @Test
    fun `the form's rules are the ones this port has`() {
        val form = body("UtilitiesBillEditorForm.swift", "struct BillEditorForm")
        // Who has a line: those it was given to who are still on the bill, in the people's order.
        assertTrue(form.contains("included.filter { line.assigned.contains(\$0.key) }"))
        // Choosing ignores people not on the bill; Everyone is everyone on the bill now.
        assertTrue(form.contains("lines[index].assigned = keys.filter(onBill.contains)"))
        assertTrue(form.contains("assign(lineID, to: included.map(\\.key))"))
        // The draft carries each line's claimants and the receipt.
        assertTrue(form.contains("claimants: assignees(of: line).compactMap(\\.person)"))
        assertTrue(form.contains("draft.receiptID = receiptID"))
        // A bill that isn't a grocery split has no note.
        assertTrue(form.contains("self.grocery = draft.receiptID == nil ? nil : grocery"))
    }

    /**
     * The receipt's day and the matching's cutoff are the phone's days, read through `DeviceZone` as the rest of the app reads the
     * phone's zone (M9b §3.3), never straight from the system or from the app's UTC clock.
     */
    @Test
    fun `the split's days are the phone's, read through DeviceZone`() {
        val bills = "src/main/kotlin/com/mwbm/clearlist/feature/bills"
        val data = "../../core/data/src/main/kotlin/com/mwbm/clearlist/core/data"
        val environment = File("$bills/GrocerySplitEnvironment.kt").readText()
        assertTrue(environment.contains("override val zone: ZoneId get() = deviceZone.current()"))
        assertTrue(File("$bills/GrocerySplitViewModel.kt").readText().contains("env.zone,"))
        for (path in listOf(
            "$bills/GrocerySplitEnvironment.kt",
            "$bills/GrocerySplitViewModel.kt",
            "$data/GrocerySplit.kt",
            "$data/GrocerySplitFlow.kt",
        )) {
            val source = File(path).readText()
            for (read in listOf("ZoneId.systemDefault", "ZoneId::systemDefault", "clock.zone")) {
                assertFalse("$path reads $read", source.contains(read))
            }
        }
        val flow = File("$data/GrocerySplitFlow.kt").readText()
        assertTrue(flow.contains("private val zone: () -> ZoneId = DeviceZone.system::current,"))
    }
}
