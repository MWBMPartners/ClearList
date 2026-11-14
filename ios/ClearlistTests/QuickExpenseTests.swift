//
//  QuickExpenseTests.swift
//  ClearlistTests
//
//  Quick expenses (holiday plan M8, docs/plans/designs/M8-balances.md §2.7, §6, §11.2), the pure parts:
//  one line split equally or by shares as parts of one unit, then `BillMath.split` with its own
//  tie-breaking. The store tests (T6) join these.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct QuickExpenseTests {
    private let file = BalanceVectors.shared

    /// The expense as the stores save it: one line (c1), a place per person (a1, a2, …) and their parts.
    private func input(_ expense: QuickExpense, bill: String = "b1") -> BillMath.Input {
        let draft = expense.draft()
        let people = expense.people.indices.map { file.id("a\($0 + 1)") }
        let line = BillMath.Line(id: file.id("c1"), position: 0, quantity: 1, totalMinor: draft.lines[0].totalMinor)
        return BillMath.Input(billID: file.id(bill), participants: people, lines: [line],
                              claims: zip(people, expense.parts()).map { BillMath.Claim(lineID: line.id, participantID: $0, parts: $1) })
    }

    @Test func theTaxiSplitsAsTheVectorSays() throws {
        // B1: £40.00 three ways on bill b1, paid by Me: the extra penny goes to Sam by rank.
        let taxi = QuickExpense(name: "Taxi", amountMinor: 4000, currency: "GBP", date: "2026-11-12", payer: .me,
                                people: [.me, .member(userID: file.userID("e2")), .member(userID: file.userID("e3"))], weights: nil)
        #expect(taxi.validate() == [])
        let result = try #require(BillMath.split(input(taxi)))
        #expect(result.unclaimed.total == 0)
        #expect(["a1", "a2", "a3"].map { result.shares[file.id($0)]?.total } == [1333, 1334, 1333])
        // The same as the shared vector's claims and nets.
        let b1 = file.vector("B1")
        #expect(b1.bills[0].claims.map(\.parts) == taxi.parts())
        #expect(file.ledger(b1).nets["GBP"]?[file.key("m:e2")] == -1334)
        // £30.00 three ways is exact whatever the ids (the UI test's case).
        var thirty = taxi
        thirty.amountMinor = 3000
        let exact = try #require(BillMath.split(input(thirty, bill: "b9")))
        #expect(exact.shares.values.map(\.total) == [1000, 1000, 1000])
    }

    @Test func sharesBecomeParts() throws {
        for vector in file.recurrence.parts {
            let people = vector.weights.indices.map { BillPerson.guest(name: "Guest \($0)") }
            let expense = QuickExpense(name: "Rent", amountMinor: 100_000, currency: "GBP", date: "2026-11-12", payer: .me,
                                       people: people, weights: vector.weights)
            #expect(expense.parts() == vector.parts, "\(vector.weights)")
            #expect(expense.validate() == [], "\(vector.weights)")
            // Parts cover the line, so the whole amount is owed and nothing is left unclaimed.
            let result = try #require(BillMath.split(input(expense)))
            #expect(result.unclaimed.total == 0, "\(vector.weights)")
            #expect(result.shares.values.reduce(0) { $0 + $1.total } == 100_000, "\(vector.weights)")
        }
        // £100.00 by shares 2 : 1 : 1.
        let byShares = QuickExpense(name: "Groceries", amountMinor: 10_000, currency: "GBP", date: "2026-11-12", payer: .me,
                                    people: [.me, .guest(name: "Sam"), .guest(name: "Alex")], weights: [2, 1, 1])
        let result = try #require(BillMath.split(input(byShares)))
        #expect(["a1", "a2", "a3"].map { result.shares[file.id($0)]?.total } == [5000, 2500, 2500])
        // A share past 99 doesn't save.
        var tooMany = byShares
        tooMany.weights = [100, 1, 1]
        #expect(tooMany.validate() == [.shares])
    }
}

// MARK: - The stores (T6): a one-line bill, closed at creation (§6)

private let samMember = "00000000-0000-4000-8000-00000000005a"
private let alexMember = "00000000-0000-4000-8000-0000000000a1"
private func writesSummary(_ requests: [BillServer.Request]) -> [String] {
    requests.map { "\($0.method) \($0.path.replacingOccurrences(of: "/rest/v1/", with: ""))" }
}

extension QuickExpenseTests {
    @Test func aSharedExpenseQueuesOneLineThenClosesTheBill() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let list = UUID()
        #expect(device.bills.canCreateExpense(listID: list))
        let taxi = QuickExpense(name: "Taxi", amountMinor: 3000, currency: "GBP", date: "2026-11-12", payer: .me,
                                people: [.me, .member(userID: samMember), .guest(name: "Jo")], weights: nil)
        device.server.offline = true
        let bill = try device.bills.createExpense(taxi, listID: list)
        #expect(device.bills.outbox.map { "\($0.kind.rawValue) \($0.table)" } == [
            "insert bills", "insertMany bill_participants", "insertMany bill_lines", "claim bill_claims", "claim bill_claims",
            "claim bill_claims", "patch bills", "patch bills",
        ])
        #expect((device.bills.outbox.last?.body as? NSDictionary) == ["status": "closed"], "Closed last, alone (a barrier)")
        #expect(SharedBills.isBarrier(try #require(device.bills.outbox.last)))
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(!shown.isOpen && shown.source == .expense && shown.lines.count == 1 && shown.payer?.userID == device.me, "Shown closed at once")
        device.server.offline = false
        device.server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        #expect(writesSummary(device.server.writes) == ["POST bills", "POST bill_participants", "POST bill_participants", "POST bill_lines",
                                                        "POST bill_claims", "POST bill_claims", "POST bill_claims", "PATCH bills", "PATCH bills"],
                "No announcement: it's closed and nobody picks")
        let insert = try #require(device.server.writes.first?.body as? [String: Any])
        #expect(insert["source"] as? String == "expense" && insert["status"] as? String == "open" && insert["merchant"] as? String == "Taxi")
        #expect(insert["bill_date"] as? String == "2026-11-12" && (insert["service_minor"] as? NSNumber)?.int64Value == 0)
        let line = try #require((device.server.writes[3].body as? [[String: Any]])?.first)
        #expect(line["name"] as? String == "Taxi" && (line["quantity"] as? NSNumber)?.int64Value == 1
            && (line["total_minor"] as? NSNumber)?.int64Value == 3000)
        let parts = device.server.writes.filter { $0.path == "/rest/v1/bill_claims" }.compactMap { ($0.body as? [String: Any])?["parts"] as? Int64 }
        #expect(parts.sorted() == [240_240, 240_240, 240_240])
        let stored = try #require(device.server.row("bills", bill.id.uuidString.lowercased()))
        #expect(stored["status"] as? String == "closed" && device.bills.outbox.isEmpty && device.bills.lastError == nil)
        // Everyone in the split owes the payer their share: Sam and Jo owe me.
        let ledger = BalanceMath.ledger(bills: device.bills.bills(listID: list), settlements: [])
        #expect(ledger.nets["GBP"]?[PartyKey.member(device.me)] == 2000 && ledger.unclaimed.isEmpty)
        #expect(BillText.billToPick(in: device.bills.bills(listID: list), myUserID: samMember, dismissed: []) == nil)
        // Viewers don't add expenses; on a server without M8, nobody does (its CHECK refuses `expense`).
        device.role = "viewer"
        #expect(throws: BillStoreError.forbidden) { try device.bills.createExpense(taxi, listID: list) }
    }

    @Test func aSharedExpenseEditReopensChangesAndCloses() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let list = UUID()
        let dinner = QuickExpense(name: "Dinner", amountMinor: 9000, currency: "GBP", date: "2026-11-12", payer: .member(userID: samMember),
                                  people: [.me, .member(userID: samMember), .guest(name: "Jo")], weights: nil)
        let bill = try device.bills.createExpense(dinner, listID: list)
        await device.bills.settle()
        let jo = try #require(device.bills.bill(id: bill.id)?.participants.first { $0.isGuest })
        // Jo goes, Alex joins, by shares 2 : 1 : 1, £100.00, and I paid.
        var edited = dinner
        edited.amountMinor = 10_000
        edited.payer = .me
        edited.people = [.me, .member(userID: samMember), .member(userID: alexMember)]
        edited.weights = [2, 1, 1]
        device.server.clearLog()
        try device.bills.updateExpense(edited, bill: bill.id)
        #expect(device.bills.outbox.first.map { $0.body as? NSDictionary } == ["status": "open"], "Reopened first, alone")
        #expect(device.bills.outbox.last.map { $0.body as? NSDictionary } == ["status": "closed"], "Closed again last, alone")
        await device.bills.settle()
        #expect(writesSummary(device.server.writes) == ["PATCH bills", "PATCH bill_lines", "POST bill_participants", "POST bill_claims",
                                                        "POST bill_claims", "POST bill_claims", "POST bill_claims", "PATCH bills",
                                                        "PATCH bill_participants", "PATCH bills"])
        #expect((device.server.writes[1].body as? NSDictionary) == ["total_minor": 10_000], "The one line's new amount")
        let zero = device.server.writes.filter { $0.path == "/rest/v1/bill_claims" }.compactMap { $0.body as? [String: Any] }
            .first { ($0["participant_id"] as? String) == jo.id.uuidString.lowercased() }
        #expect(zero?["parts"] as? Int64 == 0, "Jo's claim goes to 0 before Jo's place goes")
        #expect(device.server.writes[8].query == "id=eq.\(jo.id.uuidString.lowercased())", "After the payer moved and the claims")
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(!shown.isOpen && shown.participants.count == 3 && shown.payer?.userID == device.me && device.bills.lastError == nil)
        let result = try #require(BillMath.split(shown.input))
        #expect(shown.participants.map { result.shares[$0.id]?.total ?? 0 }.sorted() == [2500, 2500, 5000])
        // Only an expense is edited this way, and only by its managers.
        device.role = "editor"
        let other = try await device.createBill(on: list)
        #expect(throws: BillStoreError.forbidden) { try device.bills.updateExpense(edited, bill: other.id) }
    }

    @Test func aPayerOutsideTheSplitOwesNothing() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let list = UUID()
        // Sam paid £30.00 for Alex and me.
        let tickets = QuickExpense(name: "Tickets", amountMinor: 3000, currency: "GBP", date: "2026-11-12", payer: .member(userID: samMember),
                                   people: [.me, .member(userID: alexMember)], weights: nil)
        let bill = try device.bills.createExpense(tickets, listID: list)
        await device.bills.settle()
        let shown = try #require(device.bills.bill(id: bill.id))
        let sam = try #require(shown.participants.first { $0.userID == samMember })
        #expect(shown.participants.count == 3 && shown.payerParticipantID == sam.id, "The payer has a place…")
        #expect(!shown.claims.contains { $0.participantID == sam.id }, "…and no claims")
        let ledger = BalanceMath.ledger(bills: [shown], settlements: [])
        #expect(ledger.nets["GBP"] == [PartyKey.member(samMember): 3000, PartyKey.member(device.me): -1500, PartyKey.member(alexMember): -1500])
        // Personal: the same, You on every bill.
        let container = try ModelContainer(for: Bill.self, BillLine.self, BillParticipant.self, BillClaim.self, BillSettlement.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let store = LocalBillStore(context: ModelContext(container))
        let personal = try store.createExpense(QuickExpense(name: "Tickets", amountMinor: 3000, currency: "GBP", date: "2026-11-12",
                                                            payer: .guest(name: "Sam"), people: [.guest(name: "Alex"), .guest(name: "Jo")],
                                                            weights: nil), listID: nil)
        #expect(personal.participants.map(\.kind) == [.guest, .guest, .guest, .me] && personal.participants.last?.position == 3)
        let personalLedger = BalanceMath.ledger(bills: [personal], settlements: [])
        #expect(personalLedger.nets["GBP"]?[PartyKey.guest("Sam")] == 3000 && personalLedger.nets["GBP"]?[PartyKey.me] == nil)
    }

    @Test func aPersonalExpenseIsSavedClosed() throws {
        let container = try ModelContainer(for: Bill.self, BillLine.self, BillParticipant.self, BillClaim.self, BillSettlement.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let store = LocalBillStore(context: context)
        let list = UUID()
        let taxi = QuickExpense(name: "Taxi", amountMinor: 3000, currency: "GBP", date: "2026-11-12", payer: .me,
                                people: [.me, .guest(name: "Sam"), .guest(name: "Alex")], weights: nil)
        let bill = try store.createExpense(taxi, listID: list)
        #expect(!bill.isOpen && bill.closedAt != nil && bill.source == .expense && bill.listID == list)
        #expect(bill.lines.map(\.totalMinor) == [3000] && bill.lines.map(\.quantity) == [1] && bill.merchant == "Taxi")
        #expect(bill.participants.map(\.kind) == [.me, .guest, .guest] && bill.payerParticipantID == bill.participants[0].id)
        #expect(bill.claims.map(\.parts) == [240_240, 240_240, 240_240].sorted())
        #expect(try context.fetchCount(FetchDescriptor<Bill>()) == 1, "One write")
        let ledger = BalanceMath.ledger(bills: store.bills(listID: list), settlements: [])
        #expect(ledger.nets["GBP"]?[PartyKey.me] == 2000 && ledger.nets["GBP"]?[PartyKey.guest("Sam")] == -1000)
        // An edit keeps who stays, rewrites the shares, and stays closed.
        var edited = taxi
        edited.people = [.me, .guest(name: "Sam")]
        edited.weights = [1, 3]
        try store.updateExpense(edited, bill: bill.id)
        let after = try #require(store.bill(id: bill.id))
        #expect(!after.isOpen && after.participants.map(\.id) == Array(bill.participants.prefix(2)).map(\.id) && after.lines[0].id == bill.lines[0].id)
        #expect(try #require(BillMath.split(after.input)).shares[after.participants[1].id]?.total == 2250)
        // A bill that isn't an expense isn't edited as one; members don't exist on personal bills.
        let scanned = try store.create(draft: BillDraft(currency: "GBP"), listID: list, people: [.me], payer: .me, mode: .onePaid)
        #expect(throws: BillStoreError.forbidden) { try store.updateExpense(edited, bill: scanned.id) }
        var shared = taxi
        shared.people = [.me, .member(userID: samMember)]
        #expect(throws: BillStoreError.forbidden) { try store.createExpense(shared, listID: list) }
        var empty = taxi
        empty.amountMinor = 0
        #expect(throws: BillStoreError.tooLarge) { try store.createExpense(empty, listID: list) }
    }

    @Test func thePreviewsPenniesAreTheOnesStored() async throws {
        // The M8 milestone review (the iOS review's finding 11): £10.00 three ways leaves a tied penny. The sheet's
        // preview and the saved bill must give it to the same person, on either store, whatever the bill's id.
        let container = try ModelContainer(for: Bill.self, BillLine.self, BillParticipant.self, BillClaim.self, BillSettlement.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let local = LocalBillStore(context: ModelContext(container))
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let sharedList = UUID()
        func stored(_ bill: BillSnapshot, me: String?) throws -> [BillPerson: Int64] {
            let result = try #require(BillMath.split(bill.input))
            var amounts: [BillPerson: Int64] = [:]
            for place in bill.participants {
                let person: BillPerson?
                switch place.kind {
                case .me: person = BillPerson.me
                case .member(let user): person = user == me ? BillPerson.me : BillPerson.member(userID: user)
                case .guest: person = place.name.map { BillPerson.guest(name: $0) }
                case .former: person = nil
                }
                if let person, let share = result.shares[place.id], share.total != 0 { amounts[person] = share.total }
            }
            return amounts
        }
        for round in 0..<12 {
            for shared in [false, true] {
                var form = ExpenseForm(currency: "GBP", date: "2026-11-12", people: [
                    .init(key: .me, name: "You"), .init(key: .guest(name: "Sam"), name: "Sam"), .init(key: .guest(name: "Alex"), name: "Alex"),
                ])
                form.name = "Taxi \(round)"
                form.amountText = "10.00"
                let billID = UUID()
                let preview = form.amounts(billID: billID)
                #expect(preview.values.sorted() == [333, 333, 334])
                var expense = try #require(form.expense())
                expense.billID = billID
                let bill = try shared ? device.bills.createExpense(expense, listID: sharedList) : local.createExpense(expense, listID: nil)
                #expect(bill.id == billID, "Saved under the id it was previewed with")
                #expect(try stored(bill, me: device.me) == preview, "round \(round), shared \(shared)")
            }
        }
        // Without a previewed id (a caller other than the sheet), the stores pick their own, as before.
        let taxi = QuickExpense(name: "Taxi", amountMinor: 1000, currency: "GBP", date: "2026-11-12", payer: .me,
                                people: [.me, .guest(name: "Sam"), .guest(name: "Alex")], weights: nil)
        let saved = try local.createExpense(taxi, listID: nil)
        #expect(taxi.billID == nil && local.bill(id: saved.id) != nil)
        // An edited expense previews with the places it keeps.
        let edit = ExpenseForm(editing: saved, names: BillNames(), others: [], today: "2026-11-12")
        #expect(Set(edit.heldPlaces.values) == Set(saved.participants.map(\.id)))
        let storedEdit = try stored(saved, me: nil)
        #expect(edit.amounts(billID: saved.id) == storedEdit)
    }

    @Test func aNewExpensesPlacesAreDerivedAsOnAndroid() {
        // ExpenseForm.placeID: SHA-256 of "expense-place|<bill>|<person>", as a version-4 UUID; Android pins the same values.
        let bill = UUID(uuidString: "00000000-0000-4000-8000-0000000000B1")!
        #expect(ExpenseForm.placeID(billID: bill, person: .me).uuidString.lowercased() == "8bd7de19-06bf-4246-bc29-1eec1289fcfc")
        #expect(ExpenseForm.placeID(billID: bill, person: .member(userID: "AAAAAAAA-0000-0000-0000-000000000002")).uuidString.lowercased()
            == "d26f0f6c-8864-42fb-9c28-f7cd065a742e")
        #expect(ExpenseForm.placeID(billID: bill, person: .guest(name: "Sam")).uuidString.lowercased() == "199c8ba9-b7cd-4daf-afa8-0c881a8632da")
        #expect(ExpenseForm.placeID(billID: UUID(), person: .guest(name: "Sam")) != ExpenseForm.placeID(billID: bill, person: .guest(name: "Sam")))
    }

    @Test func expensesAndRecurringBillsNeverAskToPick() {
        func bill(_ source: BillSource) -> BillSnapshot {
            var bill = BillSnapshot(id: UUID())
            bill.source = source
            bill.status = .open
            bill.lines = [BillSnapshot.Line(id: UUID(), name: "Rent", quantity: 1, totalMinor: 120_000, position: 0)]
            bill.participants = [BillSnapshot.Participant(id: UUID(), kind: .member(userID: samMember), position: 0)]
            return bill
        }
        // Reopened by a manager, with someone on it who claimed nothing (the payer outside the split).
        #expect(BillText.billToPick(in: [bill(.expense)], myUserID: samMember, dismissed: []) == nil)
        #expect(BillText.billToPick(in: [bill(.recurring)], myUserID: samMember, dismissed: []) == nil)
        #expect(BillText.billToPick(in: [bill(.manual)], myUserID: samMember, dismissed: []) != nil, "A bill to pick still asks")
        #expect(BillText.billToPick(in: [bill(.scan)], myUserID: samMember, dismissed: []) != nil)
    }
}
