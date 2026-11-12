//
//  BillModelTests.swift
//  ClearlistTests
//
//  Personal bills in SwiftData (holiday plan M7, docs/plans/designs/M7-bills.md §1.5, §8.2): the models
//  round-trip through `BillSnapshot`, read records older or newer builds wrote without trapping, keep the
//  newest of duplicate claims CloudKit merged, ignore orphaned ones, and outlive their list; and
//  `LocalBillStore` applies the same rules as the shared store. Android ports these under the same names
//  (`core/database` `BillDaoTest`, `core/data` `RoomBillStoreTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct BillModelTests {
    private let container: ModelContainer
    private let context: ModelContext
    private let unit = BillMath.partsPerUnit

    init() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        container = try ModelContainer(for: Bill.self, BillLine.self, BillParticipant.self, BillClaim.self, BillSettlement.self,
                                       ClearList.self, ListItem.self, configurations: config)
        context = ModelContext(container)
    }

    private func fetchBills() throws -> [Bill] { try context.fetch(FetchDescriptor<Bill>()) }

    /// A personal bill: "Pasta" 12.00 and 2 × "Wine" 30.00, You and Sam, You paid.
    private func makeBill(_ store: LocalBillStore, listID: UUID? = nil) throws -> BillSnapshot {
        var draft = BillDraft(currency: "GBP")
        draft.merchant = "  Dishoom  "
        draft.billDate = "2026-11-07"
        draft.lines = [BillDraft.Line(name: "Pasta", quantity: 1, totalMinor: 1200),
                       BillDraft.Line(name: "Wine", quantity: 2, unitPriceMinor: 1500, totalMinor: 3000)]
        draft.service = BillMath.Extra(amountMinor: 420, split: .equal)
        return try store.create(draft: draft, listID: listID, people: [.me, .guest(name: "Sam")], payer: .me, mode: .onePaid)
    }

    @Test func personalBillsRoundTripThroughSnapshots() throws {
        let store = LocalBillStore(context: context)
        let list = UUID()
        let bill = try makeBill(store, listID: list)
        #expect(bill.merchant == "Dishoom", "Text is trimmed and bounded before it's stored")
        #expect(bill.participants.map(\.kind) == [.me, .guest])
        #expect(bill.participants[1].name == "Sam")
        #expect(bill.payerParticipantID == bill.participants[0].id)

        let you = bill.participants[0].id, sam = bill.participants[1].id
        let pasta = bill.lines[0].id, wine = bill.lines[1].id
        try store.setClaims([BillMath.Claim(lineID: pasta, participantID: you, parts: unit),
                             BillMath.Claim(lineID: wine, participantID: sam, parts: 2 * unit)], bill: bill.id)

        let record = try #require(try fetchBills().first)
        let snapshot = record.snapshot()
        #expect(snapshot.id == bill.id && snapshot.listID == list)
        #expect(snapshot.currency == "GBP" && snapshot.billDate == "2026-11-07" && snapshot.mode == .onePaid)
        #expect(snapshot.lines.map(\.name) == ["Pasta", "Wine"], "Lines read back in step order")
        #expect(snapshot.lines[1].unitPriceMinor == 1500 && snapshot.lines[1].quantity == 2)
        #expect(snapshot.service == BillMath.Extra(amountMinor: 420, split: .equal))
        #expect(Set(snapshot.claims) == [BillMath.Claim(lineID: pasta, participantID: you, parts: unit),
                                        BillMath.Claim(lineID: wine, participantID: sam, parts: 2 * unit)])
        let result = try #require(snapshot.result)
        #expect(result.shares[you]?.total == 1200 + 210 && result.shares[sam]?.total == 3000 + 210)
        #expect(result.unclaimed.total == 0)

        // Writing the snapshot back changes nothing, and the store reads what SwiftData holds.
        record.apply(snapshot, in: context)
        try context.save()
        var reread = try #require(try fetchBills().first).snapshot()
        reread.updatedAt = snapshot.updatedAt
        #expect(reread == snapshot)
        #expect(store.bills(listID: list).map(\.id) == [bill.id])
        #expect(store.allBills().map(\.id) == [bill.id])
        #expect(try context.fetchCount(FetchDescriptor<BillClaim>()) == 2)
    }

    @Test func unknownStoredValuesDecodeSafely() throws {
        // A record as an older (or a newer) build may have left it: defaults everywhere, values this build
        // doesn't know, and children with missing links. Nothing traps; an unknown status is read-only.
        let record = Bill()
        record.status = "settled"
        record.mode = "split_by_magic"
        record.serviceSplit = "by_weight"
        record.source = "voice"
        context.insert(record)
        let claim = BillClaim()   // no line, no participant
        claim.parts = Int(unit)
        context.insert(claim)
        claim.bill = record
        let line = BillLine()     // every field at its default
        context.insert(line)
        line.bill = record
        try context.save()

        let snapshot = record.snapshot()
        #expect(snapshot.status == .closed && !snapshot.isOpen)
        #expect(snapshot.mode == .onePaid && snapshot.service.split == .proRata && snapshot.source == .manual)
        #expect(snapshot.currency == "GBP" && snapshot.merchant == nil && snapshot.listID == nil)
        #expect(snapshot.claims.isEmpty, "A claim without its line and participant is ignored")
        #expect(snapshot.lines.count == 1 && snapshot.lines[0].quantity == 1)
        #expect(snapshot.result != nil)

        let store = LocalBillStore(context: context)
        #expect(throws: BillStoreError.closed) {
            try store.addLine(BillDraft.Line(name: "Tea", totalMinor: 300), bill: record.id)
        }
        #expect(throws: BillStoreError.forbidden) { try store.reopen(bill: record.id) }
        #expect(record.status == "settled", "A status this build doesn't know is never overwritten")
    }

    @Test func duplicateClaimsKeepTheNewest() throws {
        let store = LocalBillStore(context: context)
        let bill = try makeBill(store)
        let record = try #require(try fetchBills().first)
        let you = bill.participants[0].id, wine = bill.lines[1].id
        // Two devices each claimed Wine for "You"; CloudKit kept both records.
        for (parts, age) in [(unit, -60.0), (2 * unit, -5.0)] {
            let claim = BillClaim()
            claim.lineID = wine
            claim.participantID = you
            claim.parts = Int(parts)
            claim.updatedAt = Date().addingTimeInterval(age)
            context.insert(claim)
            claim.bill = record
        }
        try context.save()

        #expect(record.snapshot().claims == [BillMath.Claim(lineID: wine, participantID: you, parts: 2 * unit)])
        // The next write keeps one record for the pair.
        try store.setClaim(parts: unit, line: bill.lines[0].id, participant: bill.participants[1].id, bill: bill.id)
        let claims = try context.fetch(FetchDescriptor<BillClaim>())
        #expect(claims.filter { $0.lineID == wine && $0.participantID == you }.map(\.parts) == [Int(2 * unit)])
    }

    @Test func orphanedClaimsAreIgnored() throws {
        let store = LocalBillStore(context: context)
        let bill = try makeBill(store)
        let sam = bill.participants[1].id, wine = bill.lines[1].id
        try store.setClaim(parts: unit, line: wine, participant: sam, bill: bill.id)
        try store.setClaim(parts: unit, line: bill.lines[0].id, participant: sam, bill: bill.id)
        let record = try #require(try fetchBills().first)

        // On another device the line was deleted (iCloud removes the line, not the claim).
        let line = try #require(record.storedLines?.first { $0.id == wine })
        context.delete(line)
        try context.save()

        let snapshot = record.snapshot()
        #expect(snapshot.claims == [BillMath.Claim(lineID: bill.lines[0].id, participantID: sam, parts: unit)])
        #expect(snapshot.result?.shares[sam]?.items == 1200)
        // The next write prunes it.
        try store.update(bill: snapshot)
        #expect(try context.fetch(FetchDescriptor<BillClaim>()).map(\.lineID) == [bill.lines[0].id])
    }

    @Test func deletingAListKeepsItsBills() throws {
        let list = ClearList(name: "Dinner")
        context.insert(list)
        try context.save()
        let store = LocalBillStore(context: context)
        let bill = try makeBill(store, listID: list.id)

        context.delete(list)
        try context.save()

        #expect(store.allBills().map(\.id) == [bill.id], "Personal bills stay under Receipts ▸ Bills (decision D14)")
        #expect(store.bill(id: bill.id)?.listID == list.id)
        #expect(try context.fetchCount(FetchDescriptor<BillLine>()) == 2)
    }

    @Test func personalBillsApplyTheSharedRules() throws {
        let store = LocalBillStore(context: context)
        let bill = try makeBill(store)
        let you = bill.participants[0].id, sam = bill.participants[1].id
        let pasta = bill.lines[0].id, wine = bill.lines[1].id

        // A line never holds more than all of it.
        try store.setClaim(parts: unit, line: wine, participant: sam, bill: bill.id)
        #expect(throws: BillStoreError.claimed(line: "Wine")) {
            try store.setClaim(parts: 2 * unit, line: wine, participant: you, bill: bill.id)
        }
        // Its quantity can't drop below what's claimed.
        try store.setClaim(parts: unit, line: wine, participant: you, bill: bill.id)
        var wineLine = try #require(store.bill(id: bill.id)?.line(wine))
        wineLine.quantity = 1
        #expect(throws: BillStoreError.unclaimFirst(line: "Wine")) { try store.updateLine(wineLine, bill: bill.id) }
        // The payer stays; "You" can't be removed from a personal bill.
        #expect(throws: BillStoreError.forbidden) { try store.removeParticipant(you, bill: bill.id) }
        var paidBySam = try #require(store.bill(id: bill.id))
        paidBySam.payerParticipantID = sam
        try store.update(bill: paidBySam)
        #expect(throws: BillStoreError.choosePayerFirst) { try store.removeParticipant(sam, bill: bill.id) }
        // Bounds: a guest's name is cut to 60, and more than 1,000,000,000 is too large.
        let guest = try store.addParticipant(.guest(name: String(repeating: "é", count: 80)), bill: bill.id)
        #expect(store.bill(id: bill.id)?.participant(guest)?.name?.count == ServerBounds.billGuestNameLength)
        #expect(throws: BillStoreError.tooLarge) {
            try store.addLine(BillDraft.Line(name: "Caviar", totalMinor: ServerBounds.billMaxMinor), bill: bill.id)
        }
        // A closed bill changes only by reopening it.
        try store.close(bill: bill.id)
        #expect(store.bill(id: bill.id)?.isOpen == false && store.bill(id: bill.id)?.closedAt != nil)
        #expect(throws: BillStoreError.closed) { try store.setClaim(parts: 0, line: pasta, participant: you, bill: bill.id) }
        #expect(throws: BillStoreError.closed) { try store.removeLine(pasta, bill: bill.id) }
        try store.reopen(bill: bill.id)
        try store.setClaim(parts: unit, line: pasta, participant: you, bill: bill.id)
        #expect(store.bill(id: bill.id)?.parts(of: you, line: pasta) == unit)
        // Hard-deleted, with its lines, people and claims.
        try store.delete(bill: bill.id)
        #expect(try context.fetchCount(FetchDescriptor<Bill>()) == 0)
        #expect(try context.fetchCount(FetchDescriptor<BillClaim>()) == 0)
        #expect(try context.fetchCount(FetchDescriptor<BillLine>()) == 0)
    }

    @Test func personalSettlementsAreRecordedWithoutUI() throws {
        let store = LocalBillStore(context: context)
        let bill = try makeBill(store)
        let id = try store.addSettlement(from: .guest(name: " Sam "), to: .me, amountMinor: 1710, currency: "gbp",
                                         listID: nil, billID: bill.id)
        let settlement = try #require(store.settlements(listID: nil).first)
        #expect(settlement.id == id && settlement.from == .guest(name: "Sam") && settlement.to == .me)
        #expect(settlement.amountMinor == 1710 && settlement.currency == "GBP" && settlement.billID == bill.id)
        #expect(throws: BillStoreError.tooLarge) {
            try store.addSettlement(from: .me, to: .guest(name: "Jo"), amountMinor: 0, currency: "GBP", listID: nil, billID: nil)
        }
        try store.deleteSettlement(id)
        #expect(store.settlements(listID: nil).isEmpty)
    }
}
