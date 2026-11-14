//
//  BillEditorFormTests.swift
//  ClearlistTests
//
//  The M7 screens' review fixes (holiday plan M7, docs/plans/designs/M7-bills.md §5, §7.2): an edit applies
//  only the user's own changes onto the bill as it is now, is checked whole before anything is queued and
//  carries on from where it stopped; saved guests with one name stay two people; the claim screen's rows come
//  from one pass over the claims; orange text is dark enough; and the small refusals around them. Android
//  ports these under the same names.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// A store that fails one chosen call once, to test carrying on after a failed save.
@MainActor
final class FlakyBillStore: BillStore {
    let inner: LocalBillStore
    var failOnce: Set<String> = []
    struct Failure: Error {}

    init(_ inner: LocalBillStore) { self.inner = inner }
    private func check(_ name: String) throws { if failOnce.remove(name) != nil { throw Failure() } }

    func bills(listID: UUID) -> [BillSnapshot] { inner.bills(listID: listID) }
    func bill(id: UUID) -> BillSnapshot? { inner.bill(id: id) }
    func canManage(_ bill: BillSnapshot) -> Bool { inner.canManage(bill) }
    func canClaim(for participant: UUID, in bill: BillSnapshot) -> Bool { inner.canClaim(for: participant, in: bill) }
    func myParticipantID(in bill: BillSnapshot) -> UUID? { inner.myParticipantID(in: bill) }
    func create(draft: BillDraft, listID: UUID?, people: [BillPerson], payer: BillPerson?, mode: BillMode) throws -> BillSnapshot {
        try inner.create(draft: draft, listID: listID, people: people, payer: payer, mode: mode)
    }
    func setClaim(parts: Int64, line: UUID, participant: UUID, bill: UUID) throws {
        try inner.setClaim(parts: parts, line: line, participant: participant, bill: bill)
    }
    func setClaims(_ claims: [BillMath.Claim], bill: UUID) throws { try inner.setClaims(claims, bill: bill) }
    func update(bill: BillSnapshot) throws { try check("update"); try inner.update(bill: bill) }
    func addParticipant(_ person: BillPerson, bill: UUID) throws -> UUID {
        try check("addParticipant"); return try inner.addParticipant(person, bill: bill)
    }
    func removeParticipant(_ participant: UUID, bill: UUID) throws {
        try check("removeParticipant"); try inner.removeParticipant(participant, bill: bill)
    }
    func addLine(_ line: BillDraft.Line, bill: UUID) throws -> UUID { try check("addLine"); return try inner.addLine(line, bill: bill) }
    func updateLine(_ line: BillSnapshot.Line, bill: UUID) throws { try check("updateLine"); try inner.updateLine(line, bill: bill) }
    func removeLine(_ line: UUID, bill: UUID) throws { try check("removeLine"); try inner.removeLine(line, bill: bill) }
    func close(bill: UUID) throws { try inner.close(bill: bill) }
    func reopen(bill: UUID) throws { try inner.reopen(bill: bill) }
    func delete(bill: UUID) throws { try inner.delete(bill: bill) }
    // M8's (`BillStore` gained them), forwarded.
    func settlements(listID: UUID?) -> [BillSettlementSnapshot] { inner.settlements(listID: listID) }
    func record(_ plan: SettlementPlan, listID: UUID?) throws -> [UUID] { try inner.record(plan, listID: listID) }
    func canRemove(_ settlements: [BillSettlementSnapshot]) -> Bool { inner.canRemove(settlements) }
    func canRestore(_ settlements: [BillSettlementSnapshot]) -> Bool { inner.canRestore(settlements) }
    func remove(settlements: [BillSettlementSnapshot]) throws { try inner.remove(settlements: settlements) }
    func restore(settlements: [BillSettlementSnapshot]) throws { try inner.restore(settlements: settlements) }
    func createExpense(_ expense: QuickExpense, listID: UUID?) throws -> BillSnapshot { try inner.createExpense(expense, listID: listID) }
    func updateExpense(_ expense: QuickExpense, bill: UUID) throws { try inner.updateExpense(expense, bill: bill) }
    // M9d's ("I didn't have any"), forwarded.
    func canMarkHadNone(for participant: UUID, in bill: BillSnapshot) -> Bool { inner.canMarkHadNone(for: participant, in: bill) }
    func setHadNone(_ hadNone: Bool, line: UUID, participant: UUID, bill: UUID) throws {
        try inner.setHadNone(hadNone, line: line, participant: participant, bill: bill)
    }
}

@MainActor
@Suite struct BillEditorFormTests {
    private let gb = Locale(identifier: "en_GB")
    private let unit = BillMath.partsPerUnit
    private let container: ModelContainer
    private let context: ModelContext
    private let store: LocalBillStore

    init() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        container = try ModelContainer(for: Bill.self, BillLine.self, BillParticipant.self, BillClaim.self, BillSettlement.self,
                                       ClearList.self, ListItem.self, configurations: config)
        context = ModelContext(container)
        store = LocalBillStore(context: context)
    }

    /// Dishoom: Pasta £12.00, 2 × Wine £30.00 (£15.00 each); You and Sam (a guest); You paid.
    private func makeBill() throws -> BillSnapshot {
        var draft = BillDraft(currency: "GBP")
        draft.merchant = "Dishoom"
        draft.billDate = "2026-11-07"
        draft.lines = [BillDraft.Line(name: "Pasta", quantity: 1, totalMinor: 1200),
                       BillDraft.Line(name: "Wine", quantity: 2, unitPriceMinor: 1500, totalMinor: 3000)]
        return try store.create(draft: draft, listID: nil, people: [.me, .guest(name: "Sam")], payer: .me, mode: .onePaid)
    }

    private func opened(_ bill: BillSnapshot) -> BillEditorForm {
        BillEditorForm(bill: bill, names: BillNames(), locale: gb)
    }

    private func current(_ bill: BillSnapshot) throws -> BillSnapshot { try #require(store.bill(id: bill.id)) }

    // MARK: B1: only the user's own changes

    @Test func anEditAppliesOnlyTheUsersOwnChanges() throws {
        let bill = try makeBill()
        var form = opened(bill)   // the editor opens
        // Meanwhile another manager adds a line and changes the tip.
        try store.addLine(BillDraft.Line(name: "Tiramisu", quantity: 1, totalMinor: 700), bill: bill.id)
        var theirs = try current(bill)
        theirs.tip = BillMath.Extra(amountMinor: 500, split: .equal)
        try store.update(bill: theirs)
        // The user fixes the merchant.
        form.merchant = "Dishoom Shoreditch"

        let plan = try form.plan(against: try current(bill), locale: gb)
        #expect(plan.steps == [.header([.merchant("Dishoom Shoreditch")])], "one header change, nothing else: \(plan.steps)")
        let outcome = try form.save(through: store, bill: bill.id, locale: gb)
        #expect(outcome.skipped.isEmpty)
        let saved = try current(bill)
        #expect(saved.merchant == "Dishoom Shoreditch")
        #expect(saved.lines.map(\.name).contains("Tiramisu"), "their line stays")
        #expect(saved.tip == BillMath.Extra(amountMinor: 500, split: .equal), "their tip stays")
        #expect(saved.lines.count == 3)
    }

    @Test func linesAreEditedFieldByField() throws {
        let bill = try makeBill()
        var form = opened(bill)
        let pasta = bill.lines[0]
        // Someone else changes Pasta's price; the user renames it.
        var theirs = pasta
        theirs.totalMinor = 1400
        try store.updateLine(theirs, bill: bill.id)
        form.lines[0].name = "Linguine"
        let plan = try form.plan(against: try current(bill), locale: gb)
        #expect(plan.steps == [.updateLine(pasta.id, BillLineChange(name: "Linguine"))])
        _ = try form.save(through: store, bill: bill.id, locale: gb)
        let saved = try #require(try current(bill).line(pasta.id))
        #expect(saved.name == "Linguine" && saved.totalMinor == 1400, "their price stays, my name lands")
    }

    @Test func anEditToALineSomeoneDeletedIsSkippedWithAnExplanation() throws {
        let bill = try makeBill()
        var form = opened(bill)
        try store.removeLine(bill.lines[0].id, bill: bill.id)
        form.lines[0].totalText = "13.00"
        form.merchant = "Dishoom Soho"
        let outcome = try form.save(through: store, bill: bill.id, locale: gb)
        #expect(outcome.skipped == ["“Pasta” was removed by someone else, so your change to it was skipped."])
        let saved = try current(bill)
        #expect(saved.lines.map(\.name) == ["Wine"], "not brought back")
        #expect(saved.merchant == "Dishoom Soho")
    }

    @Test func aLineTheUserRemovedGoesAndOneSomeoneElseAddedStays() throws {
        let bill = try makeBill()
        var form = opened(bill)
        try store.addLine(BillDraft.Line(name: "Tiramisu", quantity: 1, totalMinor: 700), bill: bill.id)
        form.lines.removeAll { $0.name == "Wine" }
        form.lines.append(.init(name: "Naan", quantity: 1, totalText: "3.00"))
        _ = try form.save(through: store, bill: bill.id, locale: gb)
        #expect(Set(try current(bill).lines.map(\.name)) == ["Pasta", "Tiramisu", "Naan"])
    }

    @Test func peopleAreAddedAndRemovedOnlyByTheUsersChanges() throws {
        let bill = try makeBill()
        var form = opened(bill)
        let theirs = try store.addParticipant(.guest(name: "Ola"), bill: bill.id)   // someone else's guest
        _ = form.addGuest("Kim")
        let sam = try #require(form.people.firstIndex { $0.name == "Sam" })
        form.people[sam].included = false
        let outcome = try form.save(through: store, bill: bill.id, locale: gb)
        #expect(outcome.skipped.isEmpty)
        let names = try current(bill).participants.compactMap(\.name).sorted()
        #expect(names == ["Kim", "Ola"], "Sam off, Kim on, Ola untouched: \(names)")
        #expect(try current(bill).participant(theirs) != nil)
    }

    @Test func editLineSendsOnlyTheFieldsChangedThere() throws {
        let bill = try makeBill()
        let wine = bill.lines[1]
        var theirs = wine
        theirs.name = "House Red"
        try store.updateLine(theirs, bill: bill.id)
        var edited = wine
        edited.totalMinor = 3200
        edited.unitPriceMinor = nil
        try BillLineChange.save(original: wine, edited: edited, bill: bill.id, through: store)
        let saved = try #require(try current(bill).line(wine.id))
        #expect(saved.name == "House Red" && saved.totalMinor == 3200, "their rename stays, my price lands")
        try store.removeLine(wine.id, bill: bill.id)
        #expect(throws: BillEditError.lineRemoved("Wine")) {
            try BillLineChange.save(original: wine, edited: edited, bill: bill.id, through: store)
        }
    }

    // MARK: S3: checked whole, in order, and resumable

    @Test func theWholeEditIsCheckedBeforeAnythingIsApplied() throws {
        let bill = try makeBill()
        let wine = bill.lines[1]
        let me = try #require(store.myParticipantID(in: bill))
        try store.setClaim(parts: 2 * unit, line: wine.id, participant: me, bill: bill.id)

        // A quantity below the claims.
        var form = opened(bill)
        form.merchant = "Changed"
        form.lines[1].quantity = 1
        #expect(throws: BillStoreError.unclaimFirst(line: "Wine")) { try form.save(through: store, bill: bill.id, locale: gb) }
        #expect(try current(bill).merchant == "Dishoom", "nothing was applied first")

        // Past the 10⁹ bound.
        form = opened(bill)
        form.merchant = "Changed"
        form.lines[0].totalText = "10000000.00"
        #expect(throws: BillStoreError.tooLarge) { try form.save(through: store, bill: bill.id, locale: gb) }
        #expect(try current(bill).merchant == "Dishoom")

        // Past 300 lines.
        form = opened(bill)
        form.merchant = "Changed"
        for index in 0..<300 { form.lines.append(.init(name: "L\(index)", quantity: 1, totalText: "1.00")) }
        #expect(throws: BillStoreError.tooManyLines) { try form.save(through: store, bill: bill.id, locale: gb) }
        #expect(try current(bill).lines.count == 2)

        // Past 50 people.
        form = opened(bill)
        for index in 0..<50 { form.addGuest("G\(index)") }
        #expect(throws: BillStoreError.tooManyPeople) { try form.save(through: store, bill: bill.id, locale: gb) }
        #expect(try current(bill).participants.count == 2)

        // A discount over the lines.
        form = opened(bill)
        form.discountText = "100.00"
        #expect(throws: BillEditError.discountTooBig) { try form.save(through: store, bill: bill.id, locale: gb) }
        #expect(try current(bill).discount.amountMinor == 0)
    }

    /// The plan's "lowered totals first" (`updates.sort`): near the 10⁹ bound a raised line that comes first in the form waits for the
    /// lowered one after it. Without the sort the edit is refused as too large (M7 Android review S5).
    @Test func aRaisedLineBeforeALoweredOneNearTheBoundSaves() throws {
        var draft = BillDraft(currency: "GBP")
        draft.lines = [BillDraft.Line(name: "Banquet", quantity: 1, totalMinor: 500_000_000),
                       BillDraft.Line(name: "Wine", quantity: 1, totalMinor: 499_000_000)]
        let bill = try store.create(draft: draft, listID: nil, people: [.me], payer: nil, mode: .payAtTable)

        // Banquet up by 100 000.00 and Wine down by the same: 999 000 000 before and after, 1 099 000 000 in between.
        var form = opened(bill)
        form.lines[0].totalText = "6000000.00"
        form.lines[1].totalText = "3990000.00"
        let updates = try form.plan(against: current(bill), locale: gb).steps.compactMap { step -> UUID? in
            if case let .updateLine(id, _) = step { id } else { nil }
        }
        #expect(updates == [bill.lines[1].id, bill.lines[0].id], "the lowered line is updated first")
        _ = try form.save(through: store, bill: bill.id, locale: gb)
        #expect(try current(bill).lines.map(\.totalMinor) == [600_000_000, 399_000_000])
    }

    /// Save Bill is off once the bill is saved, while the editor closes (Android's editor made two bills from two taps).
    @Test func saveBillIsOffOnceTheBillIsSaved() {
        var form = BillEditorForm()
        form.lines = [.init(name: "Tea", quantity: 1, totalText: "2.50")]
        var latch = BillSaveLatch()
        #expect(latch.allows(form, locale: gb))
        latch.landed()
        #expect(!latch.allows(form, locale: gb), "a second tap would save the same lines as another bill")
        #expect(!BillSaveLatch().allows(BillEditorForm(), locale: gb), "and an empty form can't be saved at all")
    }

    @Test func stepsRunInAnOrderWhereEveryStateIsValid() throws {
        let bill = try makeBill()
        let pasta = bill.lines[0].id, wine = bill.lines[1].id
        var withDiscount = bill
        withDiscount.discount = BillMath.Extra(amountMinor: 3800, split: .proRata)
        try store.update(bill: withDiscount)

        // Discount and Pasta go down, Wine goes up: the discount first (it depends on the lines), then the
        // decrease, then the increase.
        var form = opened(try current(bill))
        form.discountText = "10.00"
        form.lines[0].totalText = "9.00"
        form.lines[1].totalText = "35.00"
        let sam = try #require(form.people.firstIndex { $0.name == "Sam" })
        form.people[sam].included = false
        _ = form.addGuest("Kim")
        let steps = try form.plan(against: try current(bill), locale: gb).steps
        let samID = try #require(form.people[sam].participantID)
        #expect(steps == [
            .removePerson(samID),
            .addPerson(.guest("Kim")),
            .header([.extraAmount(.discount, 1000)]),
            .updateLine(pasta, BillLineChange(totalMinor: 900)),
            .updateLine(wine, BillLineChange(totalMinor: 3500, unitPrice: .some(nil))),
        ], "\(steps)")

        // A discount that rises waits for the lines that rise.
        var rising = opened(try current(bill))
        rising.discountText = "45.00"
        rising.lines[1].totalText = "40.00"
        let order = try rising.plan(against: try current(bill), locale: gb).steps
        #expect(order == [.updateLine(wine, BillLineChange(totalMinor: 4000, unitPrice: .some(nil))),
                          .header([.extraAmount(.discount, 4500)])], "\(order)")
    }

    @Test func savingAgainAfterAFailureCarriesOnWithoutDuplicates() throws {
        let bill = try makeBill()
        let flaky = FlakyBillStore(store)
        var form = opened(bill)
        _ = form.addGuest("Kim")
        form.merchant = "Dishoom Soho"
        form.lines[0].totalText = "13.00"
        form.lines.append(.init(name: "Naan", quantity: 1, totalText: "3.00"))
        flaky.failOnce = ["updateLine"]
        #expect(throws: FlakyBillStore.Failure.self) { try form.save(through: flaky, bill: bill.id, locale: gb) }
        let half = try current(bill)
        #expect(half.participants.filter { $0.name == "Kim" }.count == 1 && half.merchant == "Dishoom Soho")
        let kim = try #require(form.people.first { $0.name == "Kim" })
        #expect(kim.participantID != nil, "the new place's id is written back into the form")

        let retry = try form.plan(against: half, locale: gb)
        #expect(retry.steps.count == 2, "only what is left: \(retry.steps)")
        _ = try form.save(through: flaky, bill: bill.id, locale: gb)
        let done = try current(bill)
        #expect(done.participants.filter { $0.name == "Kim" }.count == 1, "Kim isn't added twice")
        #expect(done.lines.filter { $0.name == "Naan" }.count == 1)
        #expect(done.lines.first { $0.name == "Pasta" }?.totalMinor == 1300)
        // A third Save has nothing left to do.
        #expect(try form.plan(against: done, locale: gb).isEmpty)
    }

    // MARK: S7: two guests with one name

    @Test func twoGuestsWithOneNameStayTwoPeopleInTheEditor() throws {
        let bill = try makeBill()
        let second = try store.addParticipant(.guest(name: "Sam"), bill: bill.id)
        let saved = try current(bill)
        var form = opened(saved)
        #expect(Set(form.people.map(\.id)).count == form.people.count, "ids: \(form.people.map(\.id))")
        #expect(form.people.filter(\.isGuest).count == 2)
        // Take the second Sam off: the first stays, and the right place is removed.
        let index = try #require(form.people.firstIndex { $0.participantID == second })
        form.people[index].included = false
        _ = try form.save(through: store, bill: bill.id, locale: gb)
        let after = try current(bill)
        #expect(after.participant(second) == nil && after.participants.filter { $0.name == "Sam" }.count == 1)
        // The payer resolves to the right Sam.
        var paying = opened(try current(bill))
        let first = try #require(paying.people.first { $0.isGuest })
        paying.payer = first.key
        _ = try paying.save(through: store, bill: bill.id, locale: gb)
        #expect(try current(bill).payerParticipantID == first.participantID)
    }

    // MARK: N7

    @Test func amountsPastTheBoundShowTheBoundAndMoreThan300LinesCantBeSaved() {
        var form = BillEditorForm(draft: BillDraft(currency: "GBP"), people: [.init(key: .me, name: "You")], locale: gb)
        form.lines = [.init(name: "A", quantity: 1, totalText: "10000000.01")]
        form.tipText = "10000000"
        form.clampOversizedAmounts(locale: gb)
        #expect(form.lines[0].totalText == "10000000.00", "shows what is used")
        #expect(form.tipText == "10000000", "exactly the bound is left as typed")
        #expect(form.minor(form.lines[0].totalText, locale: gb) == 1_000_000_000)

        form.lines = (0..<301).map { .init(name: "L\($0)", quantity: 1, totalText: "1.00") }
        #expect(form.hasTooManyLines && !form.canSave(locale: gb))
        form.lines.removeLast()
        // M8 §2.9: the tip left at the bound and £300.00 of lines pass the gross cap (Σ lines + service +
        // tip + tax ≤ 1,000,000,000), so that bill can't be saved; with the gross total at the bound, or
        // no tip, 300 lines can.
        #expect(!form.hasTooManyLines && form.problems(locale: gb).contains(.tooLarge) && !form.canSave(locale: gb))
        form.tipText = "9999700"
        #expect(form.billTotal(locale: gb) == 1_000_000_000 && form.canSave(locale: gb), "the gross total is exactly the bound")
        form.tipText = "0"
        #expect(!form.hasTooManyLines && form.canSave(locale: gb))
    }

    @Test func theDatePickerStartsIn1970() {
        #expect(BillDates.string(from: BillDates.earliest) == "1970-01-01")
        #expect(BillDates.string(from: BillDates.earliest.addingTimeInterval(-86_400 * 2)) == nil)
    }

    // MARK: N3, N4, N5, N6

    @Test func theBannerJustDismissedStaysDismissed() throws {
        let defaults = try #require(UserDefaults(suiteName: "BillEditorFormTests-\(UUID().uuidString)"))
        for _ in 0..<BillBannerStore.limit { BillBannerStore.dismiss(UUID(uuidString: "FFFFFFFF-\(UUID().uuidString.dropFirst(9))")!, defaults) }
        let newest = UUID(uuidString: "00000000-0000-4000-8000-000000000001")!
        BillBannerStore.dismiss(newest, defaults)
        #expect(BillBannerStore.dismissed(defaults).contains(newest))
        #expect(BillBannerStore.ordered(defaults).count == BillBannerStore.limit)
        #expect(BillBannerStore.ordered(defaults).last == newest)
        // The set form (older call sites) counts new ids as the newest too.
        var ids = BillBannerStore.dismissed(defaults)
        let later = UUID(uuidString: "00000000-0000-4000-8000-000000000002")!
        ids.insert(later)
        BillBannerStore.save(ids, defaults)
        #expect(BillBannerStore.dismissed(defaults).contains(later) && BillBannerStore.dismissed(defaults).contains(newest))
    }

    @Test func aDemotedManagerClaimsForThemselvesAgain() throws {
        let bill = try makeBill()
        let me = try #require(store.myParticipantID(in: bill))
        let sam = try #require(bill.participants.first { $0.isGuest }).id
        #expect(BillClaimTarget.resolve(claimingFor: sam, manages: true, in: bill, myID: me) == sam)
        #expect(BillClaimTarget.resolve(claimingFor: sam, manages: false, in: bill, myID: me) == me)
        #expect(BillClaimTarget.resolve(claimingFor: UUID(), manages: true, in: bill, myID: me) == me)
        #expect(BillClaimTarget.resolve(claimingFor: nil, manages: true, in: bill, myID: me) == me)
    }

    @Test func refusalsReachTheScreensOfTheirListAndBill() {
        let list = UUID(), bill = UUID()
        let forBill = BillSyncError(listID: list, billID: bill, message: "x")
        let forList = BillSyncError(listID: list, billID: nil, message: "y")
        #expect(forBill.concerns(listID: list, billID: bill) && forBill.concerns(listID: list, billID: nil))
        #expect(!forBill.concerns(listID: list, billID: UUID()), "another bill's claim screen")
        #expect(forList.concerns(listID: list, billID: bill) && forList.concerns(listID: list, billID: nil))
        #expect(!forBill.concerns(listID: UUID(), billID: bill) && !forBill.concerns(listID: nil, billID: nil), "personal bills have none")
    }

    @Test func theScanFallbackIsThePlainServerMessage() {
        let plain = BillScanService.fallbackMessage(for: SupabaseError.httpError(statusCode: 422, message: "This bill is too large to split."))
        #expect(plain == "This bill is too large to split.")
        #expect(!plain.hasPrefix("Supabase error"))
        let locked = BillScanService.fallbackMessage(for: SupabaseError.httpError(statusCode: 403, message: SupabaseError.accountUnavailable))
        #expect(locked == SupabaseError.accountUnavailableMessage)
    }

    // MARK: S4

    @Test func theTotalCardOfThePayerReadsInTheThirdPersonForSomeoneElse() throws {
        var bill = BillSnapshot(id: UUID())
        let mine = UUID(), sams = UUID(), line = UUID()
        bill.participants = [.init(id: mine, kind: .member(userID: "me-id"), name: nil, position: 0),
                             .init(id: sams, kind: .member(userID: "sam-id"), name: "Sam", position: 1)]
        bill.lines = [.init(id: line, name: "Dal", quantity: 2, unitPriceMinor: nil, totalMinor: 2000, position: 0)]
        bill.claims = [.init(lineID: line, participantID: mine, parts: unit), .init(lineID: line, participantID: sams, parts: unit)]
        bill.payerParticipantID = sams
        let names = BillNames(members: ["sam-id": "Sam"], myUserID: "me-id")
        let result = try #require(bill.result)
        #expect(BillText.oweLine(bill, result: result, person: sams, names: names, locale: gb) == "Everyone else owes Sam £10.00")
        bill.payerParticipantID = mine
        let mineResult = try #require(bill.result)
        #expect(BillText.oweLine(bill, result: mineResult, person: mine, names: names, locale: gb) == "Everyone else owes you £10.00")
    }

    // MARK: S6

    @Test func warningTextHasAtLeast4Point5ToOneOnTheRowAndOnWhite() {
        func channels(_ hex: String) -> [Double] {
            let value = UInt32(hex.dropFirst(), radix: 16) ?? 0
            return [Double(value >> 16 & 0xFF), Double(value >> 8 & 0xFF), Double(value & 0xFF)]
        }
        func luminance(_ c: [Double]) -> Double {
            let l = c.map { v -> Double in let x = v / 255; return x <= 0.03928 ? x / 12.92 : pow((x + 0.055) / 1.055, 2.4) }
            return 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2]
        }
        func ratio(_ a: [Double], _ b: [Double]) -> Double {
            let (x, y) = (luminance(a), luminance(b))
            return (max(x, y) + 0.05) / (min(x, y) + 0.05)
        }
        let text = channels(WarningTextColor.lightHex)
        let white = [255.0, 255, 255]
        let orange = [255.0, 149, 0]
        let row = zip(white, orange).map { $0 * 0.88 + $1 * 0.12 }   // the 12 % highlight on a white card
        #expect(ratio(text, row) >= 4.5, "on the highlighted row: \(ratio(text, row))")
        #expect(ratio(text, white) >= 4.5, "on white: \(ratio(text, white))")
        #expect(ratio(orange, row) < 3, "the bright orange stays for non-text accents only")
    }

    // MARK: S5: the rows, from one pass

    /// The per-row computation the screen used before the index, kept as the reference.
    private func referenceUnclaimed(_ bill: BillSnapshot, line: UUID) -> Int64 {
        if bill.problems.contains(.overclaimed(lineID: line)) { return bill.line(line).map { $0.quantity * BillMath.partsPerUnit } ?? 0 }
        return BillMath.available(for: UUID(), line: line, in: bill.input)
    }

    private func referenceClaimers(_ bill: BillSnapshot, line: UUID, names: BillNames) -> String {
        names.ordered(bill).compactMap { person -> String? in
            let parts = bill.parts(of: person.id, line: line)
            return parts > 0 ? "\(names.name(person)) \(BillText.units(parts))" : nil
        }.joined(separator: " · ")
    }

    private func referenceValue(_ bill: BillSnapshot, line: BillSnapshot.Line, for participant: UUID?, names: BillNames) -> String {
        let parts = participant.map { bill.parts(of: $0, line: line.id) } ?? 0
        var value: String
        if let participant, let person = bill.participant(participant), !names.isMe(person) {
            value = "\(names.name(person)) has \(BillText.units(parts)) of \(line.quantity)"
        } else {
            value = "You have \(BillText.units(parts)) of \(line.quantity)"
        }
        let rest = referenceUnclaimed(bill, line: line.id)
        if rest > 0 { value += ", \(BillText.units(rest)) unclaimed" }
        return value
    }

    @Test func theRowsFromOnePassMatchThePerRowComputationOnRandomBills() {
        var seed: UInt64 = 0x9E37_79B9_7F4A_7C15
        func next(_ bound: Int) -> Int {
            seed = seed &* 6364136223846793005 &+ 1442695040888963407
            return Int((seed >> 33) % UInt64(bound))
        }
        for round in 0..<60 {
            var bill = BillSnapshot(id: UUID())
            bill.participants = (0..<(1 + next(7))).map { i in
                .init(id: UUID(), kind: i == 0 ? .me : (i % 3 == 0 ? .guest : .member(userID: "u\(i)")), name: "P\(i)", position: next(5))
            }
            bill.lines = (0..<(1 + next(9))).map { i in
                .init(id: UUID(), name: "L\(i)", quantity: [1, 1, 2, 3, 5, 0, 1000][next(7)], unitPriceMinor: nil,
                      totalMinor: Int64(100 * (1 + next(30))), position: next(4))
            }
            for _ in 0..<next(40) {
                let lineID = next(12) == 0 ? UUID() : bill.lines[next(bill.lines.count)].id
                let who = next(12) == 0 ? UUID() : bill.participants[next(bill.participants.count)].id
                let parts = [0, -5, unit, unit / 2, unit / 3, 2 * unit, 3 * unit][next(7)]
                bill.claims.append(.init(lineID: lineID, participantID: who, parts: parts))
            }
            let names = BillNames(members: ["u1": "Una", "u2": "Ed"], myUserID: round % 2 == 0 ? "u1" : nil)
            let context = BillRowContext(bill, names: names)
            let target = bill.participants[next(bill.participants.count)].id
            for line in bill.lines {
                #expect(context.unclaimedParts(line: line.id) == referenceUnclaimed(bill, line: line.id), "round \(round) unclaimed")
                #expect(context.claimers(line: line.id) == referenceClaimers(bill, line: line.id, names: names), "round \(round) claimers")
                #expect(context.parts(of: target, line: line.id) == bill.parts(of: target, line: line.id), "round \(round) parts")
                #expect(context.lineValue(line: line, for: target) == referenceValue(bill, line: line, for: target, names: names),
                        "round \(round) value")
                #expect(context.lineValue(line: line, for: nil) == referenceValue(bill, line: line, for: nil, names: names))
            }
        }
    }

    @Test func aFullRedrawsRowDataAtTheCapsTakesWellUnderASecond() {
        var bill = BillSnapshot(id: UUID())
        bill.participants = (0..<50).map { .init(id: UUID(), kind: .guest, name: "G\($0)", position: $0) }
        bill.lines = (0..<300).map { .init(id: UUID(), name: "L\($0)", quantity: 50, unitPriceMinor: nil, totalMinor: 1000, position: $0) }
        bill.claims = bill.lines.flatMap { line in
            bill.participants.map { BillMath.Claim(lineID: line.id, participantID: $0.id, parts: unit) }
        }
        #expect(bill.claims.count == 15_000)
        let names = BillNames()
        let target = bill.participants[0].id
        let clock = ContinuousClock()
        var sink = 0
        let elapsed = clock.measure {
            let context = BillRowContext(bill, names: names)
            for line in bill.lines {
                sink += context.unclaimedParts(line: line.id) > 0 ? 1 : 0
                sink += context.claimers(line: line.id).count
                sink += context.lineValue(line: line, for: target).count
                sink += Int(context.parts(of: target, line: line.id))
            }
        }
        print("M7 rows at the caps (300 lines x 50 people, 15,000 claims): \(elapsed) (\(sink))")
        #expect(elapsed < .milliseconds(500), "took \(elapsed)")
    }
}

// MARK: - Who Had What (grocery splits, M9.9)

/// The grocery split's editor: each line starts with the people the matching gave it to, and what's shown and
/// saved follows who is on the bill. Android's `BillEditorViewModelTest` ports these names.
@MainActor
@Suite struct GroceryAssignmentFormTests {
    private let gb = Locale(identifier: "en_GB")
    private let sam = "00000000-0000-4000-8000-00000000005a"
    private let jo = "00000000-0000-4000-8000-00000000005b"

    /// Milk (Sam's), Bread (shared by You and Jo), Eggs (Pat's, a guest), Rice (nobody's); You, Sam, Jo and Pat on the bill.
    private func form() -> (BillEditorForm, [BillDraft.Line]) {
        var draft = BillDraft(currency: "GBP", source: .scan)
        draft.receiptID = UUID()
        draft.lines = [
            BillDraft.Line(name: "Milk", quantity: 1, totalMinor: 175, claimants: [.member(userID: sam)]),
            BillDraft.Line(name: "Bread", quantity: 2, unitPriceMinor: 140, totalMinor: 280, claimants: [.me, .member(userID: jo)]),
            BillDraft.Line(name: "Eggs", quantity: 1, totalMinor: 325, claimants: [.guest(name: "Pat")]),
            BillDraft.Line(name: "Rice", quantity: 1, totalMinor: 99),
        ]
        let people: [BillEditorForm.Person] = [
            .init(key: .me, name: "You"), .init(key: .member(sam), name: "Sam"), .init(key: .member(jo), name: "Jo"),
            .init(key: .guest("Pat"), name: "Pat"),
        ]
        return (BillEditorForm(draft: draft, people: people, grocery: .init(matchedLines: 3, totalLines: 4, offline: false), locale: gb), draft.lines)
    }

    @Test func groceryAssignmentsFollowWhoIsThere() {
        var (form, lines) = form()
        #expect(form.isGrocerySplit)
        #expect(form.lines.map { form.assignees(of: $0).map(\.name) } == [["Sam"], ["You", "Jo"], ["Pat"], []])
        // The draft carries them, and the receipt.
        let draft = form.draft(locale: gb)
        #expect(draft.receiptID != nil)
        #expect(draft.lines.map(\.claimants) == [[.member(userID: sam)], [.me, .member(userID: jo)], [.guest(name: "Pat")], []])

        // Sam taken off the bill: his line is unclaimed and goes out so; Bread keeps You and Jo.
        form.people[1].included = false
        #expect(form.assignees(of: form.lines[0]).isEmpty)
        #expect(form.draft(locale: gb).lines.map(\.claimants)[0].isEmpty)
        #expect(form.assignmentText(for: form.lines[0]) == "Unclaimed")
        // Put back, he has it again: the choice was kept.
        form.people[1].included = true
        #expect(form.assignees(of: form.lines[0]).map(\.name) == ["Sam"])

        // A guest removed from the bill takes her line with her; nobody else's changes.
        form.people.removeAll { $0.key == .guest("Pat") }
        #expect(form.draft(locale: gb).lines.map(\.claimants) == [[.member(userID: sam)], [.me, .member(userID: jo)], [], []])

        // Choosing: one person, Everyone (all on the bill), Unclaimed; someone off the bill can't be chosen.
        let rice = form.lines[3].id
        form.assign(rice, to: [.member(sam)])
        #expect(form.assignees(of: form.lines[3]).map(\.name) == ["Sam"] && form.isOnlyAssignee(form.people[1], of: form.lines[3]))
        form.assignEveryone(rice)
        #expect(form.assignees(of: form.lines[3]).map(\.name) == ["You", "Sam", "Jo"] && form.isEveryoneAssigned(form.lines[3]))
        form.assign(rice, to: [.guest("Pat"), .me])
        #expect(form.assignees(of: form.lines[3]).map(\.name) == ["You"], "Pat isn't on the bill any more")
        #expect(form.lines[3].assigned == [.me], "a person who isn't on the bill isn't given the line, even for later")
        // Everyone is everyone on the bill: Jo off it isn't given the line, and isn't when she's back.
        form.people[2].included = false
        form.assignEveryone(rice)
        #expect(form.lines[3].assigned == [.me, .member(sam)])
        form.people[2].included = true
        #expect(form.assignees(of: form.lines[3]).map(\.name) == ["You", "Sam"])
        form.assign(rice, to: [])
        #expect(form.assignees(of: form.lines[3]).isEmpty && !form.isEveryoneAssigned(form.lines[3]))
        _ = lines
        // A bill that isn't a grocery split has no receipt and no assignments.
        var plain = BillDraft(currency: "GBP")
        plain.lines = [BillDraft.Line(name: "Milk", quantity: 1, totalMinor: 175, claimants: [.me])]
        let manual = BillEditorForm(draft: plain, people: [.init(key: .me, name: "You")], grocery: .init(matchedLines: 1, totalLines: 1, offline: false), locale: gb)
        #expect(!manual.isGrocerySplit && manual.grocery == nil)
    }

    @Test func assignmentLabelsReadOneTwoOrShared() {
        var (form, _) = form()
        func text(_ index: Int) -> String { form.assignmentText(for: form.lines[index]) }
        #expect(text(3) == "Unclaimed")
        #expect(text(0) == "Sam")
        #expect(text(1) == "You & Jo")
        let rice = form.lines[3].id
        form.assign(rice, to: [.me, .member(sam), .member(jo)])
        #expect(text(3) == "Shared by 3")
        form.assign(rice, to: [.me, .member(sam), .member(jo), .guest("Pat")])
        #expect(text(3) == "Shared by 4")
        // Two names are listed in the people's order, whatever order they were chosen in.
        form.assign(rice, to: [.member(jo), .me])
        #expect(text(3) == "You & Jo")
    }

    @Test func editingAQuantityKeepsTheAssignment() {
        var (form, _) = form()
        form.lines[1].quantity = 3
        form.lines[1].totalText = "4.20"
        form.lines[0].name = "Whole milk"
        let draft = form.draft(locale: gb)
        #expect(draft.lines[1].quantity == 3 && draft.lines[1].totalMinor == 420 && draft.lines[1].unitPriceMinor == 140)
        #expect(draft.lines[1].claimants == [.me, .member(userID: jo)])
        #expect(draft.lines[0].name == "Whole milk" && draft.lines[0].claimants == [.member(userID: sam)])
        // A line cleared of its name is left out, with its people.
        form.lines[2].name = ""
        #expect(form.draft(locale: gb).lines.map(\.name) == ["Whole milk", "Bread", "Rice"])
        #expect(form.draft(locale: gb).lines.flatMap(\.claimants) == [.member(userID: sam), .me, .member(userID: jo)])
    }
}
