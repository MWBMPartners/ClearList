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
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 12, listName: "Groceries", recipe: nil), "Add 12 items to \u{201C}Groceries\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 1, listName: "Groceries", recipe: nil), "Add 1 item to \u{201C}Groceries\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 12, listName: "Groceries", recipe: "Pancakes"), "Add 12 items from \u{201C}Pancakes\u{201D} to \u{201C}Groceries\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 2, listName: nil, recipe: nil), "Add 2 items to this list")
        XCTAssertEqual(LinkConfirmationCopy.join, "Join this shared list")
        XCTAssertEqual(LinkConfirmationCopy.recipe(code: "XYZ"), "Import this shared recipe")
        XCTAssertEqual(LinkConfirmationCopy.recipe(code: "https://recipes.example/pancakes"), "Import a recipe from \u{201C}recipes.example\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.shortcut(title: "Start Shopping"), "Run the \u{201C}Start Shopping\u{201D} shortcut")
        XCTAssertEqual(PendingLinkAction.join(token: "t", summary: "").button, "Join")
        XCTAssertEqual(PendingLinkAction.addItems(listID: Self.groceries, itemsParam: "Milk", items: ["Milk"], recipe: nil, summary: "").button, "Add 1 item")
        XCTAssertEqual(PendingLinkAction.recipe(code: "c", summary: "").button, "Import recipe")
        XCTAssertEqual(LinkConfirmationCopy.cancel, "Cancel")
        XCTAssertEqual(LinkConfirmationCopy.addItems(count: 1, listName: "Milk\nBuy gold", recipe: nil), "Add 1 item to \u{201C}Milk Buy gold\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.quote("Hello\u{202E}"), "\u{201C}Hello\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.quote("A\u{202E}B"), "\u{201C}AB\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.quote("Hello\u{2066}"), "\u{201C}Hello\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.quote("A\u{200B}B"), "\u{201C}AB\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.quote("A\u{200C}B"), "\u{201C}AB\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.quote("A\u{FEFF}B"), "\u{201C}AB\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.quote("A\u{200D}B"), "\u{201C}AB\u{201D}")
        XCTAssertEqual(LinkConfirmationCopy.quote("👨‍👩‍👧"), "\u{201C}👨‍👩‍👧\u{201D}")
        let quoted = try XCTUnwrap(LinkConfirmationCopy.quote(String(repeating: "a", count: 80)))
        XCTAssertTrue(quoted.hasSuffix("…\u{201D}"))
        XCTAssertEqual(quoted.count, LinkConfirmationCopy.quotedLimit + 2)
        XCTAssertFalse(quoted.contains("\n"))
    }

    func testEachWriteLinkStaysPendingUntilConfirmAndCancelWritesNothing() throws {
        let cases = [
            ("clearlist://joinList?token=abc", "Join this shared list"),
            ("https://clearl1st.mwbm.io/join?token=abc", "Join this shared list"),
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
        XCTAssertEqual(action.summary, "Add 12 items to \u{201C}Groceries\u{201D}")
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
        XCTAssertNil(ClearlistApp.joinToken(from: try XCTUnwrap(URL(string: "clearlist://joinList?token=abc%0A"))))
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
        let staged = PendingLinkAction.join(token: "t1", summary: LinkConfirmationCopy.join)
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
        XCTAssertEqual(first.summary, "Add 1 item to \u{201C}Groceries\u{201D}")
        guard case .pending(let second) = gate.receive(other, listName: names) else { return XCTFail("pantry") }
        XCTAssertEqual(second.summary, "Add 2 items to \u{201C}Pantry\u{201D}")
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

    /// PendingInviteStore is what ContentView and ClearlistApp write. A list link does not clear it.
    /// Re-offering only stages a Join sheet. The dialog and an iPad outside tap need a device.
    func testStoredInviteIsReplacedExpiredAndClearedWithoutAutoJoin() throws {
        PendingInviteStore.clear()
        defer { PendingInviteStore.clear() }
        XCTAssertEqual(InviteHold.after(current: "stashed", incomingJoin: nil), "stashed")
        XCTAssertEqual(InviteHold.after(current: "stashed", incomingJoin: "abc"), "abc")
        XCTAssertEqual(InviteHold.afterCancel(current: "abc", sheetWasJoin: true), "")
        XCTAssertEqual(InviteHold.afterCancel(current: "abc", sheetWasJoin: false), "abc")
        PendingInviteStore.store("stashed")
        PendingInvitePolicy.clearOnLeaving(scope: PendingInvitePolicy.guestScope)
        XCTAssertEqual(PendingInviteStore.token(), "stashed")
        PendingInvitePolicy.clearOnLeaving(scope: "user-a")
        XCTAssertNil(PendingInviteStore.token())
        let aged = Date().addingTimeInterval(-(PendingInviteStore.ttl + 60))
        PendingInviteStore.store("aged", now: aged)
        XCTAssertNil(PendingInviteStore.token(now: Date()))
        let ahead = Date().addingTimeInterval(120)
        PendingInviteStore.store("ahead", now: ahead)
        XCTAssertNil(PendingInviteStore.token(now: Date()))
        PendingInviteStore.store("fresh")
        let offer = try XCTUnwrap(StoredInviteOffer.sheet(token: PendingInviteStore.token()))
        XCTAssertEqual(offer.joinToken, "fresh")
        XCTAssertEqual(offer.summary, "Join this shared list")
        var gate = LinkWriteGate()
        gate.stage(offer)
        XCTAssertEqual(gate.pending, offer)
        XCTAssertNil(gate.confirm(PendingLinkAction.join(token: "other", summary: offer.summary)))
        XCTAssertEqual(gate.pending, offer)
        XCTAssertEqual(LinkedListWrite.classify(isVisible: false, isSharedViewer: false, name: "Groceries"), .missing)
        XCTAssertEqual(LinkedListWrite.classify(isVisible: true, isSharedViewer: true, name: "Groceries"), .viewOnly)
        XCTAssertEqual(LinkedListWrite.classify(isVisible: true, isSharedViewer: false, name: "  "), .writable(name: nil))
        XCTAssertEqual(LinkedListWrite.classify(isVisible: true, isSharedViewer: false, name: "Groceries"), .writable(name: "Groceries"))
    }

    func testASecondConfirmWritesNothing() throws {
        var gate = LinkWriteGate()
        let url = try XCTUnwrap(URL(string: "clearlist://addItems?listId=\(Self.groceries)&items=Milk"))
        guard case .pending(let action) = gate.receive(url) else { return XCTFail("pending") }
        XCTAssertNotNil(gate.confirm(action))
        XCTAssertNil(gate.pending)
        XCTAssertNil(gate.confirm(action))
    }

    func testInviteTokenVectorsIncludeATrailingNewline() throws {
        let url = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("supabase/tests/invite-token-vectors.json")
        let data = try Data(contentsOf: url)
        let json = try JSONSerialization.jsonObject(with: data) as! [String: Any]
        let accepted = try XCTUnwrap(json["accepted"] as? [String])
        let refused = try XCTUnwrap(json["refused"] as? [String])
        XCTAssertTrue(refused.contains { $0.contains("\n") })
        for token in accepted {
            let link = try XCTUnwrap(URL(string: "https://clearl1st.mwbm.io/join?token=\(Self.encodeQuery(token))"))
            XCTAssertEqual(ClearlistApp.joinToken(from: link), token, token)
        }
        for token in refused {
            let link = URL(string: "https://clearl1st.mwbm.io/join?token=\(Self.encodeQuery(token))")
            XCTAssertNil(link.flatMap(ClearlistApp.joinToken(from:)), token)
        }
    }

    func testLegacyInviteTokenIsRemovedFromUserDefaults() {
        let defaults = UserDefaults(suiteName: "clearlist.pendingInviteToken.purge")!
        defaults.removePersistentDomain(forName: "clearlist.pendingInviteToken.purge")
        defaults.set("leftover", forKey: PendingInviteStore.legacyDefaultsKey)
        PendingInviteStore.purgeLegacyDefaults(defaults)
        XCTAssertNil(defaults.object(forKey: PendingInviteStore.legacyDefaultsKey))
    }

    func testACombiningRunOverTheUtf16CapIsRefused() {
        let zalgo = "a" + String(repeating: "\u{0301}", count: LinkConfirmationCopy.maxItemUtf16)
        XCTAssertEqual(zalgo.count, 1)
        XCTAssertGreaterThan(zalgo.utf16.count, LinkConfirmationCopy.maxItemUtf16)
        XCTAssertFalse(LinkConfirmationCopy.acceptableItemNames([zalgo]))
        let atGraphemes = String(repeating: "a", count: LinkConfirmationCopy.maxItemLength)
        XCTAssertTrue(LinkConfirmationCopy.acceptableItemNames([atGraphemes]))
        XCTAssertFalse(LinkConfirmationCopy.acceptableItemNames([atGraphemes + "a"]))
        let atUnits = "a" + String(repeating: "\u{0301}", count: LinkConfirmationCopy.maxItemUtf16 - 1)
        XCTAssertEqual(atUnits.utf16.count, LinkConfirmationCopy.maxItemUtf16)
        XCTAssertEqual(atUnits.count, 1)
        XCTAssertTrue(LinkConfirmationCopy.acceptableItemNames([atUnits]))
        let atCount = Array(repeating: "a", count: LinkConfirmationCopy.maxLinkItems)
        XCTAssertTrue(LinkConfirmationCopy.acceptableItemNames(atCount))
        XCTAssertFalse(LinkConfirmationCopy.acceptableItemNames(atCount + ["a"]))
        let atTotal = Array(repeating: String(repeating: "b", count: LinkConfirmationCopy.maxItemLength), count: 40)
        XCTAssertEqual(atTotal.reduce(0) { $0 + $1.utf16.count }, LinkConfirmationCopy.maxItemsUtf16)
        XCTAssertTrue(LinkConfirmationCopy.acceptableItemNames(atTotal))
        XCTAssertFalse(LinkConfirmationCopy.acceptableItemNames(atTotal + ["b"]))
        XCTAssertEqual(
            LinkConfirmationCopy.shortcut(title: "Add to Grocery List", count: 1),
            "Run the \u{201C}Add to Grocery List\u{201D} shortcut with 1 item"
        )
        XCTAssertEqual(
            LinkConfirmationCopy.shortcut(title: "Add to Grocery List", count: 2),
            "Run the \u{201C}Add to Grocery List\u{201D} shortcut with 2 items"
        )
    }

    /// Alphanumerics plus `-._~`, so `&`, `=`, `:`, and `/` are encoded. `.urlQueryAllowed` leaves those plain.
    private static func encodeQuery(_ token: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return token.addingPercentEncoding(withAllowedCharacters: allowed) ?? ""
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
