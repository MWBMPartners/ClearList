//
//  BillPresentationTests.swift
//  ClearlistTests
//
//  What the bill screens say (holiday plan M7, docs/plans/designs/M7-bills.md §5.4, §5.5, §5.7, §8.2): line
//  titles, who has what, VoiceOver's value, the summary text, the bills list's "where you stand", the pick
//  banner, and the editor's form (amounts as typed text, totals and warnings, people and the payer). The
//  claim, editor and list screens are views over exactly these; Android ports the tests under the same names.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct BillPresentationTests {
    private let gb = Locale(identifier: "en_GB")
    private let unit = BillMath.partsPerUnit

    private let sam = UUID(), me = UUID(), jo = UUID()
    private let pasta = UUID(), wine = UUID(), cake = UUID()

    /// Dishoom, 7 Nov 2026: Pasta £30.00 (Sam), 2 × Wine £20.00 (You have one, one unclaimed), Cake £10.00
    /// (unclaimed). Sam paid. Jo is a guest.
    private func bill(mode: BillMode = .onePaid, payer: UUID? = nil) -> BillSnapshot {
        var bill = BillSnapshot(id: UUID())
        bill.merchant = "Dishoom"
        bill.billDate = "2026-11-07"
        bill.currency = "GBP"
        bill.mode = mode
        bill.payerParticipantID = payer ?? sam
        bill.createdAt = Date(timeIntervalSince1970: 1_800_000_000)
        bill.participants = [
            .init(id: sam, kind: .member(userID: "sam-id"), name: "Samuel", position: 0),
            .init(id: me, kind: .me, name: nil, position: 1),
            .init(id: jo, kind: .guest, name: "Jo", position: 2),
        ]
        bill.lines = [
            .init(id: pasta, name: "Pasta", quantity: 1, unitPriceMinor: nil, totalMinor: 3000, position: 0),
            .init(id: wine, name: "Wine", quantity: 2, unitPriceMinor: 1000, totalMinor: 2000, position: 1),
            .init(id: cake, name: "Cake", quantity: 1, unitPriceMinor: nil, totalMinor: 1000, position: 2),
        ]
        bill.claims = [
            .init(lineID: pasta, participantID: sam, parts: unit),
            .init(lineID: wine, participantID: me, parts: unit),
        ]
        return bill
    }

    private var names: BillNames { BillNames(members: ["SAM-ID": "Sam"], myUserID: nil) }

    @Test func lineTitlesShowQuantityAndUnitPrice() {
        let bill = bill()
        #expect(BillText.lineTitle(bill.lines[0], currency: "GBP", locale: gb) == "Pasta")
        #expect(BillText.lineTitle(bill.lines[1], currency: "GBP", locale: gb) == "2 × Wine · £10.00")
        var peroni = BillSnapshot.Line(id: UUID(), name: "Peroni", quantity: 3, unitPriceMinor: nil, totalMinor: 1650, position: 0)
        #expect(BillText.lineTitle(peroni, currency: "GBP", locale: gb) == "3 × Peroni · £5.50", "total ÷ quantity when exact")
        peroni.totalMinor = 1651
        #expect(BillText.lineTitle(peroni, currency: "GBP", locale: gb) == "3 × Peroni", "no price of one when it doesn't divide")
    }

    @Test func namesFollowTheRules() {
        let bill = bill()
        #expect(names.name(bill.participants[0]) == "Sam", "the list's name beats the stamped one, ids compare in lowercase")
        #expect(names.name(bill.participants[1]) == "You")
        #expect(names.name(bill.participants[2]) == "Jo")
        let theirs = BillNames(members: [:], myUserID: nil)
        #expect(theirs.name(bill.participants[0]) == "Samuel", "without a list name, the stamped one")
        let former = BillSnapshot.Participant(id: UUID(), kind: .former, name: "Gone", position: 3)
        #expect(names.name(former) == "Former member")
        let asSam = BillNames(members: [:], myUserID: "Sam-ID")
        #expect(asSam.name(bill.participants[0]) == "You", "a member whose id is the device user's is You")
        #expect(asSam.ordered(bill).first?.id == sam, "the device user's place is listed first")
    }

    @Test func claimersAndUnclaimedReadForTheRow() {
        var bill = bill()
        bill.claims.append(.init(lineID: wine, participantID: sam, parts: unit / 2))
        #expect(BillText.claimers(bill, line: wine, names: names) == "You 1 · Sam ½", "you first, as the design shows it")
        #expect(BillText.unclaimedParts(bill, line: wine) == unit / 2)
        #expect(BillText.unclaimed(unit / 2) == "½ unclaimed")
        #expect(BillText.unclaimedParts(bill, line: pasta) == 0)
        #expect(BillText.unclaimedParts(bill, line: cake) == unit)
        #expect(BillText.claimers(bill, line: cake, names: names).isEmpty)
    }

    @Test func voiceOverValueNamesWhoHasWhat() {
        let bill = bill()
        let wineLine = bill.lines[1]
        #expect(BillText.lineValue(bill, line: wineLine, for: me, names: names) == "You have 1 of 2, 1 unclaimed")
        #expect(BillText.lineValue(bill, line: wineLine, for: jo, names: names) == "Jo has 0 of 2, 1 unclaimed")
        #expect(BillText.lineValue(bill, line: bill.lines[0], for: sam, names: names) == "Sam has 1 of 1")
        #expect(BillText.lineValue(bill, line: bill.lines[0], for: nil, names: names) == "You have 0 of 1")
    }

    @Test func adjustableActionsStepByWholeUnits() {
        // The row's VoiceOver increment/decrement are these two functions (BillMath §2.5).
        #expect(BillMath.nextWholeUnitParts(current: unit / 2, available: 3 * unit) == unit)
        #expect(BillMath.nextWholeUnitParts(current: 3 * unit, available: 3 * unit) == 3 * unit, "never cycles")
        #expect(BillMath.previousWholeUnitParts(current: unit + 5) == unit)
        #expect(BillMath.previousWholeUnitParts(current: unit) == 0)
    }

    @Test func progressAndTotalsReadAsMoney() throws {
        let bill = bill()
        let result = try #require(bill.result)
        #expect(result.total == 6000)
        #expect(BillText.progress(result, currency: "GBP", locale: gb) == "£40.00 of £60.00 claimed")
        #expect(BillText.totalTitle(2000, currency: "GBP", name: nil, locale: gb) == "Your total £20.00")
        #expect(BillText.totalTitle(2000, currency: "GBP", name: "Jo", locale: gb) == "Jo's total £20.00")
        #expect(BillText.cashLine(2420, currency: "GBP", locale: gb) == "Put in £24.50")
        #expect(BillText.cashLine(2450, currency: "GBP", locale: gb) == nil, "already cash friendly")
        #expect(BillText.cashLine(2420, currency: "KWD", locale: gb) != nil, "a currency with a step of one major unit")
    }

    @Test func oweLinesFollowThePayer() throws {
        let bill = bill()
        let result = try #require(bill.result)
        #expect(BillText.oweLine(bill, result: result, person: me, names: names, locale: gb) == "You owe Sam £10.00")
        #expect(BillText.oweLine(bill, result: result, person: jo, names: names, locale: gb) == nil, "owing nothing says nothing")
        #expect(BillText.oweLine(bill, result: result, person: sam, names: names, locale: gb) == "Everyone else owes Sam £10.00",
                "Sam isn't the device's user, so the payer's card is about Sam")
        let mineToo = BillNames(members: ["SAM-ID": "Sam"], myUserID: "sam-id")
        #expect(BillText.oweLine(bill, result: result, person: sam, names: mineToo, locale: gb) == "Everyone else owes you £10.00")
        var another = bill
        another.claims.append(.init(lineID: cake, participantID: jo, parts: unit))
        let more = try #require(another.result)
        #expect(BillText.oweLine(another, result: more, person: jo, names: names, locale: gb) == "Jo owes Sam £10.00")
        let table = self.bill(mode: .payAtTable)
        #expect(BillText.oweLine(table, result: try #require(table.result), person: me, names: names, locale: gb) == nil)
    }

    @Test func theSummaryTextMatchesTheDesign() throws {
        let bill = bill()
        let text = BillText.summary(bill, result: try #require(bill.result), names: names, locale: gb)
        #expect(text == """
        Dishoom · 7 Nov 2026
        Total £60.00 · paid by Sam

        Sam £30.00
        You £10.00
        Jo £0.00
        Unclaimed £20.00

        Calculated from the receipt; check before paying.
        """)
        var table = self.bill(mode: .payAtTable)
        table.merchant = nil
        table.billDate = nil
        table.claims = [.init(lineID: pasta, participantID: me, parts: unit), .init(lineID: wine, participantID: me, parts: 2 * unit),
                        .init(lineID: cake, participantID: jo, parts: unit)]
        table.lines[0].totalMinor = 2420 - 2000
        let tableText = BillText.summary(table, result: try #require(table.result), names: names, locale: gb)
        #expect(tableText.hasPrefix("Bill\nTotal £34.20\n"), "no merchant, no date, no payer in pay-at-table")
        #expect(tableText.contains("You £24.20 (put in £24.50)"))
        #expect(!tableText.contains("Unclaimed"), "the row is left out when nothing is unclaimed")
    }

    @Test func theBillsListShowsWhereYouStand() throws {
        let bill = bill()
        let result = bill.result
        #expect(BillText.position(bill, result: result, me: me, names: names, locale: gb) == "You owe Sam £10.00")
        #expect(BillText.position(bill, result: result, me: sam, names: names, locale: gb) == "You're owed £10.00")
        #expect(BillText.position(bill, result: result, me: jo, names: names, locale: gb) == "£20.00 unclaimed")
        var settled = bill
        settled.claims = [.init(lineID: pasta, participantID: sam, parts: unit), .init(lineID: wine, participantID: sam, parts: 2 * unit),
                          .init(lineID: cake, participantID: sam, parts: unit)]
        #expect(BillText.position(settled, result: settled.result, me: sam, names: names, locale: gb) == "You're even")
        #expect(BillText.dateText("2026-11-07", locale: gb) == "7 Nov 2026")
        #expect(BillText.dateText(nil, locale: gb) == nil)
    }

    @Test func thePickBannerShowsTheNewestUnpickedOpenBill() {
        var old = bill()
        old.claims = []
        old.createdAt = Date(timeIntervalSince1970: 1_700_000_000)
        var new = old
        new.id = UUID()
        new.createdAt = Date(timeIntervalSince1970: 1_800_000_000)
        #expect(BillText.billToPick(in: [old, new], myUserID: nil, dismissed: [])?.id == new.id, "the newest")
        #expect(BillText.billToPick(in: [old, new], myUserID: nil, dismissed: [new.id])?.id == old.id, "a dismissed one is skipped")
        var picked = new
        picked.claims = [.init(lineID: pasta, participantID: me, parts: unit)]
        #expect(BillText.billToPick(in: [picked], myUserID: nil, dismissed: []) == nil, "once you've picked something")
        var closed = new
        closed.status = .closed
        #expect(BillText.billToPick(in: [closed], myUserID: nil, dismissed: []) == nil)
        var notOn = new
        notOn.participants.removeAll { $0.id == me }
        #expect(BillText.billToPick(in: [notOn], myUserID: nil, dismissed: []) == nil, "not on the bill")
        #expect(BillText.billToPick(in: [notOn], myUserID: "SAM-ID", dismissed: [])?.id == notOn.id, "a member, by lowercase id")
        #expect(BillText.pickText(merchant: "Dishoom") == "Pick what you had at Dishoom")
        #expect(BillText.pickText(merchant: nil) == "Pick what you had")
    }

    @Test func dismissedBannersAreRemembered() throws {
        let defaults = try #require(UserDefaults(suiteName: "BillPresentationTests-\(UUID().uuidString)"))
        let id = UUID()
        #expect(BillBannerStore.dismissed(defaults).isEmpty)
        BillBannerStore.save([id], defaults)
        #expect(BillBannerStore.dismissed(defaults) == [id])
    }

    // MARK: Editor form

    private func draft() -> BillDraft {
        var draft = BillDraft(currency: "GBP", source: .scan)
        draft.merchant = "Dishoom"
        draft.billDate = "2026-11-07"
        draft.lines = [BillDraft.Line(name: "Pasta", quantity: 1, totalMinor: 1200),
                       BillDraft.Line(name: "Wine", quantity: 2, unitPriceMinor: 1500, totalMinor: 3000)]
        draft.service = BillMath.Extra(amountMinor: 420, split: .equal)
        draft.receiptTotalMinor = 4620
        return draft
    }

    @Test func amountsAreEditedAsPlainText() {
        #expect(BillAmountText.plain(1250, code: "GBP", locale: gb) == "12.50")
        #expect(BillAmountText.plain(5, code: "GBP", locale: gb) == "0.05")
        #expect(BillAmountText.plain(1500, code: "JPY", locale: gb) == "1500")
        #expect(BillAmountText.plain(1234, code: "KWD", locale: gb) == "1.234")
        #expect(BillAmountText.plain(0, code: "GBP", locale: gb, blankZero: true).isEmpty)
        #expect(BillAmountText.plain(1250, code: "EUR", locale: Locale(identifier: "de_DE")) == "12,50")
    }

    @Test func theEditorFormRoundTripsADraft() throws {
        let draft = draft()
        let form = BillEditorForm(draft: draft, locale: gb)
        #expect(form.lines.map(\.totalText) == ["12.00", "30.00"])
        #expect(form.serviceText == "4.20")
        #expect(form.tipText.isEmpty)
        #expect(form.serviceSplit == .equal)
        let out = form.draft(locale: gb)
        #expect(out.lines.map(\.name) == ["Pasta", "Wine"])
        #expect(out.lines.map(\.totalMinor) == [1200, 3000])
        #expect(out.lines[1].unitPriceMinor == 1500, "the scan's price of one stays while it adds up")
        #expect(out.service == draft.service)
        #expect(out.billDate == "2026-11-07")
        #expect(out.receiptTotalMinor == 4620)
        var edited = form
        edited.lines[1].totalText = "31.00"
        #expect(edited.draft(locale: gb).lines[1].unitPriceMinor == nil, "an edited total drops a price of one that no longer fits")
        var german = BillEditorForm(draft: draft, locale: Locale(identifier: "de_DE"))
        #expect(german.lines[0].totalText == "12,00")
        #expect(german.draft(locale: Locale(identifier: "de_DE")).lines.map(\.totalMinor) == [1200, 3000])
        german.lines[0].totalText = "abc"
        #expect(!german.amountsParse(locale: Locale(identifier: "de_DE")))
    }

    @Test func theEditorFormTotalsAndWarnings() {
        var form = BillEditorForm(draft: draft(), locale: gb)
        #expect(form.linesTotal(locale: gb) == 4200)
        #expect(form.billTotal(locale: gb) == 4620)
        #expect(form.problems(locale: gb).isEmpty, "the printed total agrees")
        form.tipText = "1.00"
        #expect(form.problems(locale: gb) == [.totalMismatch(printed: 4620, computed: 4720)])
        form.discountText = "50.00"
        #expect(form.problems(locale: gb).contains(.discountExceedsItems))
        form.discountText = ""
        form.lines[0].totalText = "2000000000"
        #expect(form.problems(locale: gb).contains(.tooLarge))
        #expect(!form.canSave(locale: gb), "too large can't be saved")
        form.lines[0].totalText = "12.00"
        #expect(form.canSave(locale: gb))
        form.lines.removeAll()
        #expect(!form.canSave(locale: gb), "no lines")
        form.lines = [.init(name: "   ", quantity: 1, totalText: "5")]
        #expect(!form.canSave(locale: gb), "a line needs a name")
    }

    @Test func theEditorFormKeepsPeopleAndThePayer() {
        var form = BillEditorForm(draft: BillDraft(currency: "GBP"), people: [.init(key: .me, name: "You"),
                                                                              .init(key: .member("sam-id"), name: "Sam")], locale: gb)
        #expect(form.billPeople == [.me, .member(userID: "sam-id")])
        #expect(form.effectivePayer == .me)
        let added = form.addGuest("  Jo  ")
        let again = form.addGuest("jo")
        let blank = form.addGuest("   ")
        #expect(added)
        #expect(!again, "the same guest isn't added twice")
        #expect(!blank)
        #expect(form.billPeople.last == .guest(name: "Jo"))
        form.payer = .member("sam-id")
        #expect(form.effectivePayer == .member("sam-id"))
        form.people[1].included = false
        #expect(form.effectivePayer == .me, "a payer who isn't on the bill falls back to you")
        #expect(form.billPeople == [.me, .guest(name: "Jo")])
        let long = form.addGuest(String(repeating: "x", count: 100))
        #expect(long)
        #expect(form.people.last?.name.count == ServerBounds.billGuestNameLength)
    }

    @Test func theEditorFormOpensASavedBill() {
        let saved = bill()
        let form = BillEditorForm(bill: saved, names: names,
                                  others: [.init(key: .member("ann-id"), name: "Ann", included: false)], locale: gb)
        #expect(form.lines.map(\.name) == ["Pasta", "Wine", "Cake"])
        #expect(form.people.map(\.name) == ["You", "Sam", "Jo", "Ann"], "you first, then by position, then the members not on it")
        #expect(form.people.map(\.included) == [true, true, true, false])
        #expect(form.people[0].hasClaims && form.people[1].hasClaims && !form.people[2].hasClaims)
        #expect(form.payer == .member("sam-id"))
        #expect(form.currencyFromReceipt, "a saved bill never asks to check its currency")
        #expect(form.mode == .onePaid)
    }

    @Test func datesRoundTripAsCalendarDays() throws {
        let date = try #require(BillDates.date(from: "2026-11-07"))
        #expect(BillDates.string(from: date) == "2026-11-07")
        #expect(BillDates.date(from: "2026-02-30") == nil)
        #expect(BillDates.date(from: "nonsense") == nil)
        #expect(BillDates.string(from: Date(timeIntervalSince1970: -86_400 * 400)) == nil, "before 1970 isn't a bill date")
    }
}
