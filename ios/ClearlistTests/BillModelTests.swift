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

    // MARK: M9d: "I didn't have any" and pre-filled claims (docs/plans/designs/M9d-grocery-splits-optout-price.md §2.4, §1.5)

    @Test func personalBillsKeepHadNoneMarks() throws {
        let store = LocalBillStore(context: context)
        let bill = try makeBill(store)
        let you = bill.participants[0].id, sam = bill.participants[1].id
        let pasta = bill.lines[0].id, wine = bill.lines[1].id
        let mark = BillMath.LinePerson(lineID: wine, participantID: you)
        #expect(store.canMarkHadNone(for: you, in: bill) && store.canMarkHadNone(for: sam, in: bill), "You and every guest")
        #expect(!store.canMarkHadNone(for: UUID(), in: bill))
        func pairRecords(_ line: UUID, _ person: UUID) throws -> [BillClaim] {
            try context.fetch(FetchDescriptor<BillClaim>()).filter { $0.lineID == line && $0.participantID == person }
        }

        // A claim, then "I didn't have any": one record for the pair, with no parts and the mark.
        try store.setClaim(parts: unit, line: wine, participant: you, bill: bill.id)
        try store.setHadNone(true, line: wine, participant: you, bill: bill.id)
        var shown = try #require(store.bill(id: bill.id))
        #expect(shown.hadNone == [mark] && shown.parts(of: you, line: wine) == 0)
        #expect(try pairRecords(wine, you).map { "\($0.parts) \($0.hadNone)" } == ["0 true"])
        // The rule both stores check claims with: a claim clears the pair's mark, an unclaim keeps it.
        #expect(try BillRules.applyingClaims([BillMath.Claim(lineID: wine, participantID: you, parts: unit)], to: shown).hadNone.isEmpty)
        #expect(try BillRules.applyingClaims([BillMath.Claim(lineID: wine, participantID: you, parts: 0)], to: shown).hadNone == [mark])
        // Kept through other writes and a read back from SwiftData.
        try store.setClaim(parts: unit, line: pasta, participant: sam, bill: bill.id)
        let record = try #require(try fetchBills().first)
        record.apply(record.snapshot(), in: context)
        try context.save()
        #expect(record.snapshot().hadNone == [mark] && store.bill(id: bill.id)?.hadNone == [mark])

        // Split the Rest Evenly leaves you out of the wine.
        shown = try #require(store.bill(id: bill.id))
        try store.setClaims(BillMath.splitTheRestEvenly(shown.input), bill: bill.id)
        shown = try #require(store.bill(id: bill.id))
        #expect(shown.parts(of: sam, line: wine) == 2 * unit && shown.parts(of: you, line: wine) == 0)
        #expect(shown.hadNone == [mark], "Split the Rest doesn't touch the mark")

        // A claim wins: claiming some of the wine clears the mark, in the same record.
        try store.setClaim(parts: unit, line: wine, participant: sam, bill: bill.id)
        try store.setClaim(parts: unit, line: wine, participant: you, bill: bill.id)
        shown = try #require(store.bill(id: bill.id))
        #expect(shown.hadNone.isEmpty && shown.parts(of: you, line: wine) == unit)
        #expect(try pairRecords(wine, you).map { "\($0.parts) \($0.hadNone)" } == ["\(unit) false"])

        // Marked again (the claim goes) and undone: nothing is left of the pair.
        try store.setHadNone(true, line: wine, participant: you, bill: bill.id)
        try store.setHadNone(false, line: wine, participant: you, bill: bill.id)
        #expect(store.bill(id: bill.id)?.hadNone.isEmpty == true && store.bill(id: bill.id)?.parts(of: you, line: wine) == 0)
        #expect(try pairRecords(wine, you).isEmpty)
        // An unclaim leaves a mark alone; a guest's place is marked too.
        try store.setHadNone(true, line: pasta, participant: you, bill: bill.id)
        try store.setClaim(parts: 0, line: pasta, participant: you, bill: bill.id)
        try store.setHadNone(true, line: wine, participant: sam, bill: bill.id)
        shown = try #require(store.bill(id: bill.id))
        #expect(shown.hadNone == [BillMath.LinePerson(lineID: pasta, participantID: you), BillMath.LinePerson(lineID: wine, participantID: sam)])
        #expect(shown.parts(of: sam, line: wine) == 0, "Saying they had none takes their claim off")
        // Unknown lines and places; a person removed takes their marks; a closed bill takes none.
        #expect(throws: BillStoreError.notFound) { try store.setHadNone(true, line: UUID(), participant: you, bill: bill.id) }
        #expect(throws: BillStoreError.notFound) { try store.setHadNone(true, line: wine, participant: UUID(), bill: bill.id) }
        try store.removeParticipant(sam, bill: bill.id)
        #expect(store.bill(id: bill.id)?.hadNone == [BillMath.LinePerson(lineID: pasta, participantID: you)])
        try store.close(bill: bill.id)
        let closed = try #require(store.bill(id: bill.id))
        #expect(!store.canMarkHadNone(for: you, in: closed))
        #expect(throws: BillStoreError.closed) { try store.setHadNone(false, line: pasta, participant: you, bill: bill.id) }
        #expect(closed.hadNone == [BillMath.LinePerson(lineID: pasta, participantID: you)], "Still shown on a closed bill")
    }

    @Test func theNewestRecordWinsBetweenAMarkAndAClaim() throws {
        let store = LocalBillStore(context: context)
        let bill = try makeBill(store)
        let record = try #require(try fetchBills().first)
        let you = bill.participants[0].id, sam = bill.participants[1].id
        let pasta = bill.lines[0].id, wine = bill.lines[1].id
        func put(_ line: UUID, parts: Int64, hadNone: Bool, at date: Date) {
            let claim = BillClaim()
            claim.lineID = line
            claim.participantID = you
            claim.parts = Int(parts)
            claim.hadNone = hadNone
            claim.updatedAt = date
            context.insert(claim)
            claim.bill = record
        }
        // One device claimed the wine; another, later, said "I didn't have any": CloudKit kept both records.
        put(wine, parts: unit, hadNone: false, at: Date().addingTimeInterval(-60))
        put(wine, parts: 0, hadNone: true, at: Date().addingTimeInterval(-5))
        try context.save()
        var snapshot = record.snapshot()
        #expect(snapshot.hadNone == [BillMath.LinePerson(lineID: wine, participantID: you)] && snapshot.parts(of: you, line: wine) == 0)
        // The next write keeps only the mark's record.
        try store.setClaim(parts: unit, line: pasta, participant: sam, bill: bill.id)
        let wineRecords = { try self.context.fetch(FetchDescriptor<BillClaim>()).filter { $0.lineID == wine && $0.participantID == you } }
        #expect(try wineRecords().map { "\($0.parts) \($0.hadNone)" } == ["0 true"])
        // Then a later claim from the first device: the claim counts.
        put(wine, parts: 2 * unit, hadNone: false, at: Date().addingTimeInterval(30))
        try context.save()
        snapshot = record.snapshot()
        #expect(snapshot.hadNone.isEmpty && snapshot.parts(of: you, line: wine) == 2 * unit)
        // At the same instant a claim beats a mark (a claim always wins).
        let now = Date()
        put(pasta, parts: 0, hadNone: true, at: now)
        put(pasta, parts: unit / 2, hadNone: false, at: now)
        try context.save()
        snapshot = record.snapshot()
        #expect(snapshot.parts(of: you, line: pasta) == unit / 2 && !snapshot.hadNone.contains(BillMath.LinePerson(lineID: pasta, participantID: you)))
        // A record with parts and the flag is a claim (a claim always wins).
        put(wine, parts: unit, hadNone: true, at: Date().addingTimeInterval(60))
        try context.save()
        snapshot = record.snapshot()
        #expect(snapshot.parts(of: you, line: wine) == unit && !snapshot.hadNone.contains(BillMath.LinePerson(lineID: wine, participantID: you)))
        // A record an older build left (no parts, no mark) is still nothing.
        let empty = BillClaim()
        empty.lineID = wine
        empty.participantID = sam
        context.insert(empty)
        empty.bill = record
        try context.save()
        #expect(!record.snapshot().hadNone.contains(BillMath.LinePerson(lineID: wine, participantID: sam)))
    }

    @Test func personalBillsPrefillEachLinesClaimants() throws {
        let store = LocalBillStore(context: context)
        var draft = BillDraft(currency: "GBP")
        draft.lines = [BillDraft.Line(name: "Pasta", totalMinor: 1200, claimants: [.me]),
                       BillDraft.Line(name: "Wine", quantity: 2, totalMinor: 3000, claimants: [.me, .guest(name: " Sam "), .me]),
                       BillDraft.Line(name: "Bread", totalMinor: 300, claimants: [.guest(name: "Tom")]),
                       BillDraft.Line(name: "Water", totalMinor: 200, claimants: [.member(userID: "x")]),
                       BillDraft.Line(name: "   ", totalMinor: 900, claimants: [.me])]
        let bill = try store.create(draft: draft, listID: nil, people: [.me, .guest(name: "Sam")], payer: .me, mode: .onePaid)
        let you = bill.participants[0].id, sam = bill.participants[1].id
        #expect(bill.lines.map(\.name) == ["Pasta", "Wine", "Bread", "Water"], "A line with no name goes, with its claimants")
        let pasta = bill.lines[0].id, wine = bill.lines[1].id
        var empty = bill
        empty.claims = []
        #expect(Set(bill.claims) == Set(BillMath.prefilledClaims([pasta: [you], wine: [you, sam]], in: empty.input)))
        #expect(bill.parts(of: you, line: pasta) == unit && bill.parts(of: you, line: wine) == unit && bill.parts(of: sam, line: wine) == unit)
        #expect(bill.claims.count == 3, "Tom isn't on the bill, members aren't on personal bills: those lines stay unclaimed")
        #expect(bill.result?.unclaimed.items == 500)
        #expect(try context.fetchCount(FetchDescriptor<BillClaim>()) == 3)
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
        // Through the screens' calls (`record`, `remove`, `restore`; M7's `addSettlement` and `deleteSettlement` went in
        // the B1 simplification): a guest's name is trimmed, and a payment below a penny, in a currency not written as
        // the server's code or from someone to themselves isn't recorded.
        let store = LocalBillStore(context: context)
        let bill = try makeBill(store)
        let row = SettlementPlan.Row(from: .guest(name: " Sam "), to: .me, amountMinor: 1710, currency: "GBP")
        let ids = try store.record(SettlementPlan(rows: [row], groupID: nil, paid: nil), listID: nil)
        let settlement = try #require(store.settlements(listID: nil).first)
        #expect(ids == [settlement.id] && settlement.from == .guest(name: "Sam") && settlement.to == .me)
        #expect(settlement.amountMinor == 1710 && settlement.currency == "GBP" && settlement.billID == nil && settlement.groupID == nil)
        func one(_ from: BillSettlementSnapshot.Party, _ to: BillSettlementSnapshot.Party, _ amount: Int64, _ currency: String) -> SettlementPlan {
            SettlementPlan(rows: [SettlementPlan.Row(from: from, to: to, amountMinor: amount, currency: currency)], groupID: nil, paid: nil)
        }
        #expect(throws: BillStoreError.paymentTooLarge) { try store.record(one(.me, .guest(name: "Jo"), 0, "GBP"), listID: nil) }
        #expect(throws: BillStoreError.paymentRefused) { try store.record(one(.me, .guest(name: "Jo"), 1710, "gbp"), listID: nil) }
        #expect(throws: BillStoreError.paymentRefused) { try store.record(one(.me, .me, 100, "GBP"), listID: nil) }
        #expect(throws: BillStoreError.paymentRefused) { try store.record(one(.guest(name: "Jo"), .guest(name: " Jo "), 100, "GBP"), listID: nil) }
        #expect(store.settlements(listID: nil).count == 1, "Nothing written for a refused plan")
        try store.remove(settlements: [settlement])
        #expect(store.settlements(listID: nil).isEmpty)
        // A payment's bill, when it has one, is kept and read back (the Undo writes the rows back as they were).
        var linked = settlement
        linked.billID = bill.id
        try store.restore(settlements: [linked])
        #expect(store.settlements(listID: nil).map(\.billID) == [bill.id])
    }

    /// IOS-T09 (before the B5 simplification fetches them by list): a list's personal payments are that list's alone, newest
    /// first; `nil` is the payments that belong to no list (never every payment); a list with none has none. A payment's
    /// rows share one time, so their order is the store's tie order, which stays the order of every payment, newest
    /// first, filtered to the list.
    @Test func personalSettlementsFilterByListAndUnlistedNil() throws {
        let clock = BillClock()
        let store = LocalBillStore(context: context, now: { clock.now })
        let flat = UUID(), trip = UUID(), empty = UUID()
        func paid(_ amount: Int64, _ listID: UUID?, rows: Int = 1, after seconds: TimeInterval) throws -> [UUID] {
            clock.now = clock.now.addingTimeInterval(seconds)
            let row = SettlementPlan.Row(from: .guest(name: "Sam"), to: .me, amountMinor: amount, currency: "GBP")
            return try store.record(SettlementPlan(rows: Array(repeating: row, count: rows), groupID: rows > 1 ? UUID() : nil, paid: nil),
                                    listID: listID)
        }
        let unlistedOld = try paid(100, nil, after: 0)
        let flatOld = try paid(200, flat, after: 60)
        let tripOne = try paid(300, trip, after: 60)
        let flatGroup = try paid(400, flat, rows: 3, after: 60)
        let unlistedNew = try paid(500, nil, rows: 2, after: 60)
        let flatNew = try paid(600, flat, after: 60)

        /// Every payment, newest first, then the list's: what the store read before B5.
        func everyThenFiltered(_ listID: UUID?) throws -> [BillSettlementSnapshot] {
            let all = try context.fetch(FetchDescriptor<BillSettlement>(sortBy: [SortDescriptor(\BillSettlement.createdAt, order: .reverse)]))
            return all.filter { $0.listID == listID }.map { $0.snapshot() }
        }
        let shownFlat = store.settlements(listID: flat)
        #expect(Set(shownFlat.map(\.id)) == Set(flatOld + flatGroup + flatNew) && shownFlat.allSatisfy { $0.listID == flat })
        #expect(shownFlat.map(\.amountMinor) == [600, 400, 400, 400, 200], "Newest first")
        let everyFlat = try everyThenFiltered(flat), everyTrip = try everyThenFiltered(trip), everyUnlisted = try everyThenFiltered(nil)
        #expect(shownFlat == everyFlat, "The same rows in the same order, ties included")
        #expect(store.settlements(listID: trip).map(\.id) == tripOne && store.settlements(listID: trip) == everyTrip)
        let unlisted = store.settlements(listID: nil)
        #expect(Set(unlisted.map(\.id)) == Set(unlistedOld + unlistedNew) && unlisted.allSatisfy { $0.listID == nil },
                "nil is the payments of no list, not every payment")
        #expect(unlisted.map(\.amountMinor) == [500, 500, 100] && unlisted == everyUnlisted)
        #expect(store.settlements(listID: empty).isEmpty && store.settlements(listID: flat).count == 5 && store.settlements(listID: nil).count == 3)
        // Counted (B5: where only a count is needed) as they're listed.
        #expect(([flat, trip, empty, nil] as [UUID?]).map { store.settlementCount(listID: $0) } == [5, 1, 0, 3])
        // Taken back and restored, a list's payment is its list's again.
        let group = shownFlat.filter { flatGroup.contains($0.id) }
        try store.remove(settlements: [group[0]])
        #expect(store.settlements(listID: flat).map(\.amountMinor) == [600, 200] && store.settlements(listID: nil).count == 3)
        #expect(store.settlementCount(listID: flat) == 2 && store.settlementCount(listID: nil) == 3)
        try store.restore(settlements: group)
        let restored = try everyThenFiltered(flat)
        #expect(store.settlements(listID: flat) == restored && store.settlements(listID: flat).count == 5)
    }

    @Test func aPersonalPaymentIsDeletedWhole() throws {
        // The M8 milestone review: taking back one row of a payment takes back the whole payment (`remove(settlements:)`,
        // by its group); a single payment beside it stays.
        let store = LocalBillStore(context: context)
        let list = UUID()
        let converted = SettlementPlan(rows: [SettlementPlan.Row(from: .me, to: .guest(name: "Sam"), amountMinor: 2340, currency: "GBP"),
                                              SettlementPlan.Row(from: .guest(name: "Sam"), to: .me, amountMinor: 1000, currency: "EUR")],
                                       groupID: UUID(), paid: SettlementPlan.Paid(minor: 1504, currency: "GBP", fxDate: "2026-11-12"))
        let ids = try store.record(converted, listID: list)
        let single = try store.record(SettlementPlan(rows: [SettlementPlan.Row(from: .guest(name: "Jo"), to: .me, amountMinor: 500, currency: "GBP")],
                                                     groupID: nil, paid: nil), listID: list)
        let second = try #require(store.settlements(listID: list).first { $0.id == ids[1] })
        try store.remove(settlements: [second])
        #expect(store.settlements(listID: list).map(\.id) == single)
    }

    @Test func settlementGroupFieldsRoundTripThroughSwiftData() throws {
        // M8 §2.6: four optional fields on BillSettlement (CloudKit-safe), mapped by `snapshot()`; personal
        // settlements are always confirmed (nobody else is asked).
        let store = LocalBillStore(context: context)
        let list = UUID(), group = UUID()
        let converted = SettlementPlan(rows: [SettlementPlan.Row(from: .me, to: .guest(name: " Sam "), amountMinor: 2340, currency: "GBP"),
                                              SettlementPlan.Row(from: .guest(name: "Sam"), to: .me, amountMinor: 1000, currency: "EUR")],
                                       groupID: group, paid: SettlementPlan.Paid(minor: 1504, currency: "GBP", fxDate: "2026-11-12"))
        let ids = try store.record(converted, listID: list)
        let records = try context.fetch(FetchDescriptor<BillSettlement>())
        #expect(records.count == 2 && records.allSatisfy { $0.groupID == group && $0.paidAmountMinor == 1504 && $0.paidCurrency == "GBP"
            && $0.fxDate == "2026-11-12" && $0.settledAt != nil })
        let shown = store.settlements(listID: list)
        #expect(Set(shown.map(\.id)) == Set(ids) && shown.allSatisfy { $0.status == .confirmed && $0.groupID == group && $0.paidMinor == 1504 })
        #expect(shown.contains { $0.from == .me && $0.to == .guest(name: "Sam") && $0.amountMinor == 2340 })
        // Counted at once, each currency clears.
        #expect(BalanceMath.ledger(bills: [], settlements: shown).pending.isEmpty)
        // Paid fields without a group don't read (the server's shape rule, kept on the device too).
        records[0].groupID = nil
        #expect(records[0].snapshot().paidMinor == nil)
        records[0].groupID = group
        // Chunks past 10⁹: one group, no paid fields; one row: no group.
        let chunks = try #require(SettleUp.plan(BalanceRow(currency: "GBP", from: PartyKey.guest("Jo"), to: PartyKey.me, amount: 1_500_000_000),
                                                amount: 1_500_000_000,
                                                parties: [PartyKey.guest("Jo"): BalanceParty(key: PartyKey.guest("Jo"), kind: .guest, name: "Jo")]))
        let chunkIDs = try store.record(chunks, listID: nil)
        let unlisted = store.settlements(listID: nil)
        #expect(unlisted.count == 2 && Set(unlisted.compactMap(\.groupID)).count == 1 && unlisted.allSatisfy { $0.paidMinor == nil })
        try store.record(SettlementPlan(rows: [SettlementPlan.Row(from: .me, to: .guest(name: "Jo"), amountMinor: 5, currency: "GBP")],
                                        groupID: UUID(), paid: nil), listID: nil)
        #expect(store.settlements(listID: nil).contains { $0.amountMinor == 5 && $0.groupID == nil })
        // Remove takes the whole payment; restore brings it back under its own ids and fields.
        #expect(store.canRemove(shown) && store.canRestore(shown))
        try store.remove(settlements: [shown[0]])
        #expect(store.settlements(listID: list).isEmpty)
        try store.restore(settlements: shown)
        let back = store.settlements(listID: list)
        #expect(Set(back.map(\.id)) == Set(ids) && back.allSatisfy { $0.groupID == group && $0.fxDate == "2026-11-12" })
        _ = chunkIDs
        // Rows the server would refuse are refused here: a former member, more than 20 rows, members.
        #expect(throws: BillStoreError.paymentRefused) {
            try store.record(SettlementPlan(rows: [SettlementPlan.Row(from: .former, to: .me, amountMinor: 1, currency: "GBP")], groupID: nil,
                                            paid: nil), listID: nil)
        }
        #expect(throws: BillStoreError.paymentTooLarge) {
            try store.record(SettlementPlan(rows: Array(repeating: SettlementPlan.Row(from: .me, to: .guest(name: "Jo"), amountMinor: 1,
                                                                                       currency: "GBP"), count: 21), groupID: nil, paid: nil),
                             listID: nil)
        }
        #expect(throws: BillStoreError.forbidden) {
            try store.record(SettlementPlan(rows: [SettlementPlan.Row(from: .member(userID: "x"), to: .me, amountMinor: 1, currency: "GBP")],
                                            groupID: nil, paid: nil), listID: nil)
        }
        #expect(store.settlements(listID: nil).count == 3, "Nothing written for a refused plan")
    }
}
