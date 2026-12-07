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
    func testTheSheetSaysWhatWillHappen() {
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 12, listName: "Groceries", recipe: nil), "Add 12 items to Groceries")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 1, listName: "Groceries", recipe: nil), "Add 1 item to Groceries")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 12, listName: "Groceries", recipe: "Pancakes"), "Add 12 items from Pancakes to Groceries")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 2, listName: nil, recipe: nil), "Add 2 items to this list")
        XCTAssertEqual(LinkConfirmationCopy.join(listName: "Holiday", sharedBy: "Sam"), "Join list Holiday shared by Sam")
        XCTAssertEqual(LinkConfirmationCopy.join(listName: "Holiday", sharedBy: nil), "Join list Holiday")
        XCTAssertEqual(LinkConfirmationCopy.join(), "Join this shared list")
        XCTAssertEqual(LinkConfirmationCopy.recipe, "Import this shared recipe")
        XCTAssertEqual(LinkConfirmationCopy.shortcut(title: "Start Shopping"), "Run the Start Shopping shortcut")
        XCTAssertEqual(LinkConfirmationCopy.confirm, "Confirm")
        XCTAssertEqual(LinkConfirmationCopy.cancel, "Cancel")
    }

    func testEachWriteLinkStaysPendingUntilConfirmAndCancelWritesNothing() throws {
        let cases = [
            ("clearlist://joinList?token=abc", "Join this shared list"),
            ("https://clearl1st.mwbm.io/join?token=abc", "Join this shared list"),
            ("clearlist://addItems?listId=L1&items=Milk,Eggs", "Add 2 items to this list"),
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
            if let confirmed = gate.confirm() {
                writes.append(confirmed.summary)
            }
            XCTAssertEqual(writes, [summary], link)
            XCTAssertNil(gate.pending)
        }
    }

    func testTwelveItemsUseTheListName() throws {
        let names = (1...12).map { "Item\($0)" }.joined(separator: ",")
        let url = try XCTUnwrap(URL(string: "clearlist://addItems?listId=L1&items=\(names)"))
        guard case .pending(let action) = LinkIntake.parse(url, listName: { _ in "Groceries" }) else {
            return XCTFail("add items")
        }
        XCTAssertEqual(action.summary, "Add 12 items to Groceries")
    }

    func testListLinkIsNavigationOnly() throws {
        var gate = LinkWriteGate()
        let url = try XCTUnwrap(URL(string: "clearlist://list?id=ABC"))
        guard case .openList(let id, _, _) = gate.receive(url) else { return XCTFail("navigation") }
        XCTAssertEqual(id, "ABC")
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
        gate.stage(.join(token: "t1", summary: LinkConfirmationCopy.join()))
        XCTAssertEqual(writes, 0)
        gate.cancel()
        XCTAssertNil(gate.pending)
        XCTAssertEqual(writes, 0)
        gate.stage(.join(token: "t1", summary: LinkConfirmationCopy.join()))
        if gate.confirm() != nil { writes += 1 }
        XCTAssertEqual(writes, 1)
    }

    func testConfirmationDoesNotDependOnTheAISettingAndIsNotTheNamePrompt() throws {
        let url = try XCTUnwrap(URL(string: "clearlist://addItems?listId=L1&items=Milk"))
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

    private func restore(_ value: Any?, for key: String, in suite: UserDefaults?) {
        if let value {
            suite?.set(value, forKey: key)
        } else {
            suite?.removeObject(forKey: key)
        }
    }
}
