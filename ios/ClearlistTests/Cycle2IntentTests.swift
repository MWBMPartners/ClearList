import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle2IntentTests {

    private func item(_ name: String, checked: Bool = false) -> WidgetItemSnapshot {
        WidgetItemSnapshot(id: name, name: name, emoji: "🛒", quantity: 1, unit: "each", isChecked: checked)
    }

    private func list(_ name: String, readOnly: Bool? = false, items: [WidgetItemSnapshot] = []) -> WidgetListSnapshot {
        WidgetListSnapshot(id: name, name: name, emoji: "🛒", accentColorHex: "#34C759", isPinned: false,
                           items: items, accountScope: "alice", isReadOnly: readOnly)
    }

    // MARK: Check-off matching

    @Test func spokenNameMatchesExactThenPrefixThenContains() {
        let items = [item("Milk chocolate"), item("Oat milk"), item("Milk")]
        #expect(ClearlistLocalAPI.bestMatch(for: "milk", in: items)?.name == "Milk")
        #expect(ClearlistLocalAPI.bestMatch(for: "MILK C", in: items)?.name == "Milk chocolate")
        #expect(ClearlistLocalAPI.bestMatch(for: "oat", in: items)?.name == "Oat milk")
        #expect(ClearlistLocalAPI.bestMatch(for: "chocolate", in: items)?.name == "Milk chocolate")
        #expect(ClearlistLocalAPI.bestMatch(for: "bread", in: items) == nil)
    }

    @Test func spokenNameIsTrimmedAndABlankNameMatchesNothing() {
        let items = [item("Eggs"), item("Milk")]
        // Siri's rule: surrounding whitespace and newlines are ignored.
        #expect(ClearlistLocalAPI.bestMatch(for: "  milk\n", in: items)?.name == "Milk")
        // A blank name would prefix-match every item, so it matches none.
        #expect(ClearlistLocalAPI.bestMatch(for: " \n ", in: items) == nil)
        #expect(ClearlistLocalAPI.bestMatch(for: "", in: items) == nil)
    }

    @Test func checkOffRefusesAViewOnlyListBeforeWriting() {
        let shared = list("Shared", readOnly: true, items: [item("Milk")])
        #expect(throws: AppGroupInboxError.self) { try ClearlistLocalAPI().checkOff(["milk"], in: shared) }
    }

    // MARK: List lookup by name

    @Test func listLookupPrefersAnExactNameThenAContainingName() throws {
        let lists = [list("Weekly Groceries"), list("Groceries")]
        #expect(try listSnapshot(named: "groceries", in: lists).name == "Groceries")
        #expect(try listSnapshot(named: "week", in: lists).name == "Weekly Groceries")
    }

    @Test func writingIntentsOnlyFindListsTheUserCanChange() throws {
        let lists = [list("Groceries", readOnly: true), list("My Groceries"), list("Legacy", readOnly: nil)]
        #expect(try listSnapshot(named: "groceries", in: lists).name == "Groceries")
        #expect(try listSnapshot(named: "groceries", writable: true, in: lists).name == "My Groceries")
        #expect(throws: ClearlistIntentError.self) { try listSnapshot(named: "legacy", writable: true, in: lists) }
    }

    @Test func missingListNamesTheAvailableOnes() {
        let lists = [list("Groceries"), list("Packing")]
        do {
            _ = try listSnapshot(named: "gifts", in: lists)
            Issue.record("expected listNotFound")
        } catch {
            #expect(error.localizedDescription == "No list named 'gifts' found. Available: 🛒 Groceries, 🛒 Packing")
        }
        #expect(ClearlistIntentError.listNotFound("gifts", available: []).localizedDescription
                == "No list named 'gifts' found. Open ClearList first to sync your lists.")
    }

    // MARK: Parsing & speech

    @Test func itemNamesUseOneTrimmingRule() {
        #expect(splitItemNames(" milk, eggs ,\nbread\n,, ") == ["milk", "eggs", "bread"])
        #expect(splitItemNames(nil).isEmpty)
        #expect(splitItemNames(" , \n").isEmpty)
    }

    @Test func spokenListCapsAtTenNames() {
        let three = ["a", "b", "c"]
        #expect(spokenList(three) == ListFormatter.localizedString(byJoining: three))
        let twelve = (1...12).map { "item\($0)" }
        let spoken = spokenList(twelve)
        #expect(spoken == "\(ListFormatter.localizedString(byJoining: Array(twelve.prefix(10)))), and 2 more")
        #expect(!spoken.contains("item11"))
    }

    // MARK: Permissions

    @Test func requireOnlyThrowsWhenNotAllowed() {
        #expect(throws: Never.self) { try AISettings.require(true, for: "Adding items") }
        #expect(throws: AIPermissionError.self) { try AISettings.require(false, for: "Adding items") }
    }
}
