//
//  GrocerySplitFlowTests.swift
//  ClearlistTests
//
//  The grocery split's wiring (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.2,
//  §1.7): the receipt, the list's items and its members as values, which lines matched, the prefilled draft the
//  editor starts from, and the offer's routing (none, offer, already split) over the shared store's stub server.
//  Android's `GrocerySplitTest` ports these names.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct GrocerySplitFlowTests {
    private let sam = "00000000-0000-4000-8000-00000000005a"
    private let jo = "00000000-0000-4000-8000-00000000005b"
    private let me = "00000000-0000-4000-8000-0000000000a1"

    private func line(_ name: String, _ total: Double, normalized: String? = nil) -> GrocerySplit.Receipt.Item {
        .init(id: UUID(), name: name, normalizedName: normalized ?? name.lowercased(), quantity: 1, unitPrice: total, totalPrice: total)
    }

    private func shop(_ items: [GrocerySplit.Receipt.Item], total: Double) -> GrocerySplit.Receipt {
        GrocerySplit.Receipt(id: UUID(), storeName: "Tesco", receiptDate: Date(), currency: "GBP", total: total, tax: nil, items: items)
    }

    private func candidate(_ name: String, order: Int, assignedTo: String? = nil, userID: String? = nil, addedBy: String? = nil)
        -> GrocerySplit.Candidate {
        .init(id: UUID(), name: name, sortOrder: order, isChecked: false, checkedAt: nil, assignedTo: assignedTo,
              assignedToUserID: userID, addedBy: addedBy)
    }

    private let members = [GrocerySplit.Member(userID: "00000000-0000-4000-8000-0000000000a1", name: "Alex"),
                           GrocerySplit.Member(userID: "00000000-0000-4000-8000-00000000005a", name: "Sam"),
                           GrocerySplit.Member(userID: "00000000-0000-4000-8000-00000000005b", name: "Jo")]

    private func container() throws -> ModelContext {
        ModelContext(try ModelContainer(for: ClearList.self, ListItem.self, Receipt.self, ReceiptItem.self,
                                        configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)))
    }

    private func sharedList(_ context: ModelContext, shared: Bool = true, template: Bool = false) throws -> ClearList {
        let list = ClearList(name: "Groceries")
        list.isSharedRemotely = shared
        list.isTemplate = template
        if shared { list.sharedAccountScope = "uitest-votes" }
        context.insert(list)
        try context.save()
        return list
    }

    // MARK: Matched lines and the prefilled draft

    @Test func theMatchedCountIsLinesWithAMatchedItem() {
        let receipt = shop([line("Milk", 1.75), line("Eggs", 3.25), line("Bread", 2.80)], total: 7.80)
        let draft = GrocerySplitFlow.draft(of: receipt)
        let candidates = [candidate("Milk", order: 0), candidate("Rice", order: 1), candidate("Milk", order: 2)]
        // Two items match Milk, none match Eggs or Bread: one line of three matched (not two matches).
        #expect(GrocerySplitFlow.matchedLineCount(draft, candidates: candidates, receiptDate: receipt.receiptDate) == 1)
        let more = candidates + [candidate("Eggs", order: 3)]
        #expect(GrocerySplitFlow.matchedLineCount(draft, candidates: more, receiptDate: receipt.receiptDate) == 2)
        #expect(GrocerySplitFlow.matchedLineCount(draft, candidates: [], receiptDate: receipt.receiptDate) == 0)
        // An item ticked long before the receipt doesn't match.
        var old = candidate("Bread", order: 4)
        old.isChecked = true
        old.checkedAt = receipt.receiptDate.addingTimeInterval(-10 * 86_400)
        #expect(GrocerySplitFlow.matchedLineCount(draft, candidates: more + [old], receiptDate: receipt.receiptDate) == 2)
    }

    @Test func theDraftStartsFromWhoEachMatchedItemIsFor() {
        let receipt = shop([line("Milk", 1.75), line("Eggs", 3.25), line("Bread", 2.80), line("Rice", 0.99)], total: 8.79)
        let candidates = [candidate("Milk", order: 0, assignedTo: "Sam", userID: sam),
                          candidate("Eggs", order: 1, assignedTo: "Pat"),
                          candidate("Bread", order: 2, addedBy: "Jo")]
        let prepared = GrocerySplitFlow.prepare(receipt: receipt, candidates: candidates, members: members, me: me, adders: nil)
        let draft = prepared.draft
        #expect(draft.receiptID == receipt.id && draft.source == .scan)
        #expect(draft.lines.map(\.name) == ["Milk", "Eggs", "Bread", "Rice"])
        #expect(draft.lines.map(\.claimants) == [[.member(userID: sam)], [.guest(name: "Pat")], [.member(userID: jo)], []])
        // The people: You, the other members, then the guest the lines name.
        #expect(prepared.people == [.me, .member(userID: sam), .member(userID: jo), .guest(name: "Pat")])
        #expect(prepared.formPeople.map(\.name) == ["You", "Sam", "Jo", "Pat"])
        #expect(prepared.matchedLines == 3 && prepared.note == .init(matchedLines: 3, totalLines: 4, offline: true))
        // With the server's answer, the adder is who it says; an item it has no row of is mine.
        let adders = [candidates[2].id: jo]
        let online = GrocerySplitFlow.prepare(receipt: receipt, candidates: candidates, members: members, me: me, adders: adders)
        #expect(!online.offline && online.draft.lines.map(\.claimants)[2] == [.member(userID: jo)])
        // The editor's form starts with exactly these.
        let form = BillEditorForm(draft: prepared.draft, people: prepared.formPeople, grocery: prepared.note)
        #expect(form.isGrocerySplit && form.lines.map { form.assignmentText(for: $0) } == ["Sam", "Pat", "Jo", "Unclaimed"])
    }

    @Test func theAddersAreAskedOnlyForItemsNobodyIsAssignedAndAnyFailureGoesOffline() async {
        let receipt = shop([line("Milk", 1.75), line("Eggs", 3.25)], total: 5.00)
        let assigned = candidate("Milk", order: 0, assignedTo: "Sam", userID: sam)
        let open = candidate("Eggs", order: 1)
        var asked: [[UUID]] = []
        // Nothing open: the server isn't asked, and the split isn't "offline".
        let quiet = await GrocerySplitFlow.prepare(receipt: receipt, candidates: [assigned], members: members, me: me) { ids in
            asked.append(ids)
            return [:]
        }
        #expect(asked.isEmpty && !quiet.offline)
        // One open item: asked for that one alone; its adder gets the line.
        let adders = await GrocerySplitFlow.prepare(receipt: receipt, candidates: [assigned, open], members: members, me: me) { ids in
            asked.append(ids)
            return [open.id: jo]
        }
        #expect(asked == [[open.id]] && !adders.offline && adders.draft.lines.map(\.claimants) == [[.member(userID: sam)], [.member(userID: jo)]])
        // A failure: no adders for the whole split, so the names are used (nobody added Eggs by name here).
        struct Down: Error {}
        let failed = await GrocerySplitFlow.prepare(receipt: receipt, candidates: [assigned, open], members: members, me: me) { _ in throw Down() }
        #expect(failed.offline && failed.draft.lines.map(\.claimants) == [[.member(userID: sam)], []])
    }

    @Test func theMembersAreTheListsPlusTheDeviceUserUnderTheirRealName() {
        func member(_ id: String, _ name: String?) -> ListShareMember {
            ListShareMember(id: id, listId: UUID().uuidString, userId: id, role: "editor", displayName: name)
        }
        // The engine doesn't hold me: I come in under my own name, then the others as named ("Member" when unnamed).
        let others = GrocerySplitFlow.members([member(sam.uppercased(), "Sam"), member(jo, " ")], me: me.uppercased(), myName: "Alex")
        #expect(others == [.init(userID: me, name: "Alex"), .init(userID: sam, name: "Sam"), .init(userID: jo, name: "Member")])
        // It does hold me (once): its name wins and I'm not twice.
        let held = GrocerySplitFlow.members([member(sam, "Sam"), member(me, "Alexandra")], me: me, myName: "Someone")
        #expect(held == [.init(userID: me, name: "Alexandra"), .init(userID: sam, name: "Sam")])
    }

    @Test func theListsLiveItemsAreTheCandidates() throws {
        let context = try container()
        let list = try sharedList(context)
        let milk = ListItem(name: "Milk", emoji: "", category: .dairy, sortOrder: 3)
        milk.assignedTo = "Sam"
        milk.assignedToUserID = sam
        milk.addedBy = "Jo"
        milk.list = list
        context.insert(milk)
        let rice = ListItem(name: "Rice", emoji: "", category: .other, sortOrder: 1)
        rice.list = list
        context.insert(rice)
        let candidates = GrocerySplitFlow.candidates(of: list).sorted { $0.sortOrder < $1.sortOrder }
        #expect(candidates.map(\.name) == ["Rice", "Milk"])
        #expect(candidates[1].assignedTo == "Sam" && candidates[1].assignedToUserID == sam && candidates[1].addedBy == "Jo")
        #expect(candidates[1].id == milk.id && !candidates[1].isChecked)
    }

    @Test func theReceiptKeepsItsSavedOrderAfterAScanAndIsSortedFromDetails() throws {
        let context = try container()
        let receipt = Receipt(storeName: "Tesco", total: 7.80)
        context.insert(receipt)
        var saved: [ReceiptItem] = []
        for name in ["Milk", "Bread", "Apples"] {
            let item = ReceiptItem(name: name, normalizedName: name.lowercased(), emoji: "", category: .other, quantity: 1,
                                   unitPrice: 1, totalPrice: 1, confidence: 1, needsReview: false, isVerified: true)
            item.receipt = receipt
            context.insert(item)
            saved.append(item)
        }
        #expect(GrocerySplitFlow.snapshot(of: receipt, items: saved).items.map(\.name) == ["Milk", "Bread", "Apples"])
        #expect(GrocerySplitFlow.snapshot(of: receipt).items.map(\.name) == ["Apples", "Bread", "Milk"])
        #expect(GrocerySplitFlow.snapshot(of: receipt).id == receipt.id)
    }

    // MARK: The offer's routing

    @Test func theOfferRoutesToNoneOfferOrAlreadySplit() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasExtras = true
        await device.start()
        let context = try container()
        let list = try sharedList(context)
        let personal = try sharedList(context, shared: false)
        let receipt = shop([line("Milk", 1.75)], total: 1.75)
        // A shared list you can bill, on an extras server: the offer.
        guard case .offer = GrocerySplitFlow.offer(receipt: receipt, target: list, bills: device.bills) else {
            Issue.record("expected the offer"); return
        }
        // A personal list, no list, a receipt with nothing to owe: nothing.
        for (target, items) in [(personal, [line("Milk", 1.75)]), (nil, [line("Milk", 1.75)]), (list, [line("Saving", -0.50)])] {
            guard case .none = GrocerySplitFlow.offer(receipt: shop(items, total: 1), target: target, bills: device.bills) else {
                Issue.record("expected no offer"); return
            }
        }
        // Once the receipt has a bill on the list, the offer is "already split", with that bill; another list's receipt isn't.
        let prepared = GrocerySplitFlow.prepare(receipt: receipt, candidates: [], members: members, me: device.me, adders: [:])
        let bill = try device.bills.create(draft: prepared.draft, listID: list.id, people: [.me], payer: .me, mode: .onePaid)
        await device.bills.settle()
        guard case .alreadySplit(let existing) = GrocerySplitFlow.offer(receipt: receipt, target: list, bills: device.bills) else {
            Issue.record("expected already split"); return
        }
        #expect(existing.id == bill.id && GrocerySplitFlow.ref(of: existing, in: list) == BillRef(id: bill.id, listID: list.id, isShared: true))
        guard case .offer = GrocerySplitFlow.offer(receipt: shop([line("Milk", 1.75)], total: 1.75), target: list, bills: device.bills) else {
            Issue.record("a different receipt is offered"); return
        }
    }

    /// After Save Bill, the server can still refuse the split (another phone split the receipt first, `23505`): the split
    /// sheet then offers the bill the server kept instead of a claim screen that only says the bill isn't there.
    @Test func aSplitTheServerRefusedGivesWayToTheOneThere() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasExtras = true
        await device.start()
        let context = try container()
        let list = try sharedList(context)
        let receipt = shop([line("Milk", 1.75), line("Bread", 1.40)], total: 3.15)
        let first = GrocerySplitFlow.prepare(receipt: receipt, candidates: [], members: members, me: device.me, adders: [:])
        let kept = try device.bills.create(draft: first.draft, listID: list.id, people: [.me], payer: .me, mode: .onePaid)
        await device.bills.settle()
        #expect(GrocerySplitFlow.replacement(of: kept.id, receiptID: receipt.id, in: list, bills: device.bills) == nil, "Saved, and there")

        // Another phone that hadn't pulled the list splits it too, offline: shown at once.
        let phone = BillDevice(server: device.server)
        defer { phone.remove() }
        await phone.start()
        device.server.offline = true
        let again = GrocerySplitFlow.prepare(receipt: receipt, candidates: [], members: members, me: phone.me, adders: [:])
        let refused = try phone.bills.create(draft: again.draft, listID: list.id, people: [.me], payer: .me, mode: .onePaid)
        await phone.bills.settle()
        #expect(GrocerySplitFlow.replacement(of: refused.id, receiptID: receipt.id, in: list, bills: phone.bills) == nil,
                "Still there until the server answers")
        // Online, a pull brings the first split in before this one goes up: both show, and nothing gives way yet.
        device.server.offline = false
        await phone.bills.refresh(listIDs: [list.id])
        #expect(phone.bills.bill(id: refused.id) != nil && phone.bills.bill(id: kept.id) != nil)
        #expect(GrocerySplitFlow.replacement(of: refused.id, receiptID: receipt.id, in: list, bills: phone.bills) == nil,
                "Still there until the server answers")
        // Its insert goes up and is refused (23505); its pull shows the split that's there.
        await phone.bills.flush()
        await phone.bills.settle()
        #expect(phone.bills.lastError?.message == "This receipt is already split." && phone.bills.bill(id: refused.id) == nil)
        #expect(GrocerySplitFlow.replacement(of: refused.id, receiptID: receipt.id, in: list, bills: phone.bills)?.id == kept.id)
        #expect(GrocerySplitFlow.replacement(of: kept.id, receiptID: receipt.id, in: list, bills: phone.bills) == nil, "The kept one is there")
        // Another receipt or another list has nothing to give way to; nor does the list once the kept split is deleted.
        #expect(GrocerySplitFlow.replacement(of: refused.id, receiptID: UUID(), in: list, bills: phone.bills) == nil)
        let other = try sharedList(context)
        #expect(GrocerySplitFlow.replacement(of: refused.id, receiptID: receipt.id, in: other, bills: phone.bills) == nil)
        try device.bills.delete(bill: kept.id)
        await device.bills.settle()
        await phone.bills.refresh(listIDs: [list.id])
        #expect(GrocerySplitFlow.replacement(of: refused.id, receiptID: receipt.id, in: list, bills: phone.bills) == nil)
    }

    @Test func receiptDetailsListsTheSharedListsThatCanTakeTheSplit() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasExtras = true
        await device.start()
        let context = try container()
        let first = try sharedList(context)
        let second = try sharedList(context)
        let personal = try sharedList(context, shared: false)
        let template = try sharedList(context, template: true)
        let receipt = shop([line("Milk", 1.75)], total: 1.75)
        let eligible = GrocerySplitFlow.eligibleLists([first, personal, template, second], receipt: receipt, bills: device.bills)
        #expect(eligible.map(\.id) == [first.id, second.id])
        // A shared list of another account once signed in on this phone isn't this account's to split on.
        let foreign = try sharedList(context)
        foreign.sharedAccountScope = "another-account"
        #expect(!foreign.isVisibleToCurrentAccount && GrocerySplit.canOffer(target: foreign, draft: GrocerySplitFlow.draft(of: receipt),
                                                                             bills: device.bills))
        #expect(GrocerySplitFlow.eligibleLists([foreign, first], receipt: receipt, bills: device.bills).map(\.id) == [first.id])
        // A viewer can't bill on any list, and a server without the extras has none to offer.
        device.role = "viewer"
        #expect(GrocerySplitFlow.eligibleLists([first, second], receipt: receipt, bills: device.bills).isEmpty)
        device.role = "editor"
        let old = BillDevice()
        defer { old.remove() }
        await old.start()
        #expect(GrocerySplitFlow.eligibleLists([first, second], receipt: receipt, bills: old.bills).isEmpty)
        #expect(GrocerySplitFlow.eligibleLists([first], receipt: shop([], total: 0), bills: device.bills).isEmpty)
    }
}
