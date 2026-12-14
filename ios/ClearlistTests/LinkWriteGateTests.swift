//
//  LinkWriteGateTests.swift
//  ClearlistTests
//
//  The same cases as Android's LinkWriteGateTest: a link that would write is
//  pending until Confirm, Cancel writes nothing, and a bad link is rejected.
//

import XCTest
@testable import Clearlist

final class LinkWriteGateTests: XCTestCase {
    func testTheSheetSaysWhatWillHappen() throws {
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 12, listName: "Groceries", recipe: nil), "Add 12 items to \"Groceries\"")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 1, listName: "Groceries", recipe: nil), "Add 1 item to \"Groceries\"")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 12, listName: "Groceries", recipe: "Pancakes"), "Add 12 items from \"Pancakes\" to \"Groceries\"")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 2, listName: nil, recipe: nil), "Add 2 items to this list")
        XCTAssertEqual(LinkConfirmationCopy.join(), "Join this shared list?")
        XCTAssertEqual(LinkConfirmationCopy.join(listName: "Holiday", sharedBy: "Sam"), "Join list \"Holiday\" shared by \"Sam\"")
        XCTAssertEqual(LinkConfirmationCopy.recipe(code: "XYZ"), "Import this shared recipe")
        XCTAssertEqual(LinkConfirmationCopy.recipe(code: "https://recipes.example/pancakes"), "Import a recipe from \"recipes.example\"")
        XCTAssertEqual(LinkConfirmationCopy.shortcut(title: "Start Shopping"), "Run the \"Start Shopping\" shortcut")
        XCTAssertEqual(PendingLinkAction.join(token: "t", summary: "").button, "Join")
        XCTAssertEqual(PendingLinkAction.addItems(listID: Self.groceries, itemsParam: "Milk", items: ["Milk"], recipe: nil, summary: "").button, "Add 1 item")
        XCTAssertEqual(PendingLinkAction.recipe(code: "c", summary: "").button, "Import recipe")
        XCTAssertEqual(LinkConfirmationCopy.cancel, "Cancel")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 1, listName: "Milk\nBuy gold", recipe: nil), "Add 1 item to \"Milk Buy gold\"")
        XCTAssertEqual(LinkConfirmationCopy.quote("Hello\u{202E}"), "\"Hello\"")
        XCTAssertEqual(LinkConfirmationCopy.quote("A\u{202E}B"), "\"AB\"")
        let quoted = try XCTUnwrap(LinkConfirmationCopy.quote(String(repeating: "a", count: 80)))
        XCTAssertTrue(quoted.hasSuffix("…\""))
        XCTAssertEqual(quoted.count, LinkConfirmationCopy.quotedLimit + 2)
        XCTAssertFalse(quoted.contains("\n"))
    }

    func testEachWriteLinkStaysPendingUntilConfirmAndCancelWritesNothing() throws {
        let cases = [
            ("clearlist://joinList?token=abc", "Join this shared list?"),
            ("https://clearl1st.mwbm.io/join?token=abc", "Join this shared list?"),
            ("clearlist://addItems?listId=\(Self.groceries)&items=Milk,Eggs", "Add 2 items to this list"),
            ("clearlist://recipe?code=XYZ", "Import this shared recipe"),
        ]
        for (link, summary) in cases {
            var gate = LinkWriteGate()
            var writes: [String] = []
            let url = try XCTUnwrap(URL(string: link))
            guard case .pending(let action) = gate.receive(url) else {
                return XCTFail("\(link) should be pending")
            }
            XCTAssertEqual(action.summary, summary, link)
            XCTAssertTrue(writes.isEmpty, link)
            gate.cancel()
            XCTAssertNil(gate.pending, link)
            XCTAssertTrue(writes.isEmpty, "cancel performs no write for \(link)")
            _ = gate.receive(url)
            if let pending = gate.pending, let confirmed = gate.confirm(pending) {
                writes.append(confirmed.summary)
            }
            XCTAssertEqual(writes, [summary], link)
            XCTAssertNil(gate.pending)
        }
    }

    func testTwelveItemsUseTheListName() throws {
        let names = (1...12).map { "Item\($0)" }.joined(separator: ",")
        let url = try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.groceries)&items=\(names)"))
        guard case .pending(let action) = LinkIntake.parse(url, listName: { _ in "Groceries" }) else {
            return XCTFail("add items")
        }
        XCTAssertEqual(action.summary, "Add 12 items to \"Groceries\"")
    }

    func testListLinkIsNavigationOnly() throws {
        var gate = LinkWriteGate()
        let url = try XCTUnwrap(URL(string: "clearlist://list?id=\(Self.groceries)"))
        guard case .openList(let id, _, _) = gate.receive(url) else { return XCTFail("navigation") }
        XCTAssertEqual(id, Self.groceries)
        XCTAssertNil(LinkIntake.parse(try XCTUnwrap(URL(string: "clearlist://list?id=ABC"))))
        guard case .openList(let upper, _, _) = LinkIntake.parse(try XCTUnwrap(URL(string: "clearlist://list?id=\(Self.groceries.uppercased())"))) else {
            return XCTFail("uppercase id")
        }
        XCTAssertEqual(upper, Self.groceries, "an uppercase widget id is stored lowercase")
        let added = try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.groceries.uppercased())&items=Milk"))
        guard case .pending(.addItems(let listID, _, _, _, _)) = LinkIntake.parse(added) else {
            return XCTFail("uppercase add")
        }
        XCTAssertEqual(listID, Self.groceries)
        XCTAssertNil(gate.pending)
    }

    func testMalformedUnknownAndHttpLinksAreRejected() throws {
        let rejected = [
            "http://clearl1st.mwbm.io/join?token=abc",
            "http://Clearl1st.mwbm.io/join/extra?token=abc",
            "https://example.com/join?token=abc",
            "https://clearl1st.mwbm.io/get",
            "https://clearl1st.mwbm.io/privacy?token=abc",
            "https://clearl1st.mwbm.io/lists?token=abc",
            "clearlist://settings",
            "clearlist://list?id=ABC",
            "clearlist://addItems?listId=L1&items=Milk",
            "clearlist://addItems?listId=",
            "clearlist://recipe?code=",
            "clearlist://joinList",
            "clearlist://shortcut/StartShopping",
        ]
        for link in rejected {
            let url = try XCTUnwrap(URL(string: link))
            XCTAssertNil(LinkIntake.parse(url), link)
        }
        let https = try XCTUnwrap(URL(string: "https://clearl1st.mwbm.io/join?token=abc"))
        let custom = try XCTUnwrap(URL(string: "clearlist://joinList?token=abc"))
        XCTAssertEqual(ClearlistApp.joinToken(from: https), "abc")
        XCTAssertEqual(ClearlistApp.joinToken(from: custom), "abc")
        XCTAssertNil(ClearlistApp.joinToken(from: try XCTUnwrap(URL(string: "http://clearl1st.mwbm.io/join?token=abc"))))
    }

    func testAnOutgoingShareIsNotAJoin() throws {
        OutgoingShare.suppress("abc123")
        defer { OutgoingShare.release("abc123") }
        let url = try XCTUnwrap(URL(string: "https://clearl1st.mwbm.io/join?token=abc123"))
        XCTAssertNil(LinkIntake.parse(url))
        XCTAssertNil(OutgoingShare.incomingToken(from: url))
    }

    func testAStagedInviteIsNotAWriteUntilConfirm() {
        var gate = LinkWriteGate()
        var writes = 0
        let staged = PendingLinkAction.join(token: "t1", summary: LinkConfirmationCopy.join())
        gate.stage(staged)
        XCTAssertEqual(writes, 0)
        gate.cancel()
        XCTAssertNil(gate.pending)
        XCTAssertEqual(writes, 0)
        gate.stage(staged)
        if gate.confirm(staged) != nil { writes += 1 }
        XCTAssertEqual(writes, 1)
    }

    func testConfirmationDoesNotDependOnTheAISettingAndIsNotTheNamePrompt() throws {
        let url = try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.groceries)&items=Milk"))
        let suite = UserDefaults(suiteName: AppGroup.identifier)
        let master = AISettings.masterKey
        let adding = AISettings.addingItemsKey
        let oldMaster = suite?.object(forKey: master)
        let oldAdding = suite?.object(forKey: adding)
        defer {
            restore(oldMaster, for: master, in: suite)
            restore(oldAdding, for: adding, in: suite)
        }
        suite?.set(false, forKey: master)
        let off = LinkIntake.parse(url)
        suite?.set(true, forKey: master)
        suite?.set(true, forKey: adding)
        let on = LinkIntake.parse(url)
        XCTAssertEqual(off, on)
        guard case .pending = on else { return XCTFail("still pending when AI is on") }
        XCTAssertFalse(DisplayNamePrompt.isNeeded(signedIn: true, displayName: "Sam", alreadyAsked: false))
        let join = try XCTUnwrap(URL(string: "clearlist://joinList?token=abc"))
        guard case .pending(.join) = LinkIntake.parse(join) else {
            return XCTFail("a named account still confirms the join")
        }
    }

    func testASecondAddReplacesTheFirstAndTheOldConfirmWritesNothing() throws {
        var gate = LinkWriteGate()
        let milk = try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.groceries)&items=Milk"))
        let other = try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.pantry)&items=A,B"))
        let names = { (id: String) -> String? in id == Self.groceries ? "Groceries" : "Pantry" }
        guard case .pending(let first) = gate.receive(milk, listName: names) else { return XCTFail("milk") }
        XCTAssertEqual(first.summary, "Add 1 item to \"Groceries\"")
        guard case .pending(let second) = gate.receive(other, listName: names) else { return XCTFail("pantry") }
        XCTAssertEqual(second.summary, "Add 2 items to \"Pantry\"")
        XCTAssertNil(gate.confirm(first), "the button for Milk does nothing once Pantry is on the sheet")
        XCTAssertEqual(gate.pending, second)
        guard case .addItems(let listID, _, let items, _, _) = gate.confirm(second) else { return XCTFail("confirm pantry") }
        XCTAssertEqual(listID, Self.pantry)
        XCTAssertEqual(items, ["A", "B"])
        XCTAssertNil(gate.pending)
    }

    func testOversizedAddItemsLinksAreRefusedWhole() throws {
        let many = (1...101).map { "Item\($0)" }.joined(separator: ",")
        XCTAssertNil(LinkIntake.parse(try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.groceries)&items=\(many)"))))
        let long = String(repeating: "a", count: LinkConfirmationCopy.maxItemLength + 1)
        XCTAssertNil(LinkIntake.parse(try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.groceries)&items=\(long)"))))
        let kept = String(repeating: "a", count: LinkConfirmationCopy.maxItemLength)
        XCTAssertNotNil(LinkIntake.parse(try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.groceries)&items=\(kept)"))))
    }

    /// The calls ContentView.handleDeepLink and confirmPendingLink make. The dialog, VoiceOver and the
    /// list screen need a simulator, which this machine does not have.
    func testContentViewClearsAReplacedJoinAndConfirmsOnlyTheActionOnScreen() throws {
        var gate = LinkWriteGate()
        var token = "stashed"
        let join = try XCTUnwrap(URL(string: "clearlist://joinList?token=abc"))
        token = ""
        guard case .pending(let first) = gate.receive(join) else { return XCTFail("join") }
        if let joinToken = first.joinToken { token = joinToken }
        XCTAssertEqual(token, "abc")
        let list = try XCTUnwrap(URL(string: "clearlist://list?id=\(Self.groceries)"))
        token = ""
        guard case .openList = gate.receive(list) else { return XCTFail("list") }
        XCTAssertNil(gate.pending)
        XCTAssertEqual(token, "")
        XCTAssertNil(gate.confirm(first))
    }

    private static let groceries = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
    private static let pantry = "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff"

    private func restore(_ value: Any?, for key: String, in suite: UserDefaults?) {
        if let value {
            suite?.set(value, forKey: key)
        } else {
            suite?.removeObject(forKey: key)
        }
    }
}
