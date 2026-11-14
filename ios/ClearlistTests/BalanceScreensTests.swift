//
//  BalanceScreensTests.swift
//  ClearlistTests
//
//  The logic behind the Balances screen, its buttons and the Add Expense form (holiday plan M8,
//  docs/plans/designs/M8-balances.md §3.5, §9.3, §9.5, §9.10): what "Waiting to Be Confirmed" says and offers by who
//  you are, that a payment's rows are one row and one answer, that a waiting payment is never shown as paid, and
//  where a tapped alert goes. Android ports these under the same names (`BalanceScreensTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct BalanceScreensTests {
    private let me = "aaaaaaaa-0000-0000-0000-000000000001"
    private let sam = "aaaaaaaa-0000-0000-0000-000000000002"
    private let alex = "aaaaaaaa-0000-0000-0000-000000000003"
    private let olive = "aaaaaaaa-0000-0000-0000-000000000004"
    private let vera = "aaaaaaaa-0000-0000-0000-000000000005"
    private let paula = "aaaaaaaa-0000-0000-0000-000000000006"
    private let en = Locale(identifier: "en_GB")
    private let day = Date(timeIntervalSince1970: 1_794_000_000)

    private var names: BalanceNames {
        BalanceNames(myKey: PartyKey.member(me),
                     members: [sam: "Sam", alex: "Alex", olive: "Olive", vera: "Vera", paula: "Paula"],
                     onList: [me, sam, alex, olive, vera, paula])
    }

    private func settlement(from: String, to: String, _ amount: Int64, currency: String = "GBP", by: String? = nil,
                            group: UUID? = nil, paid: (Int64, String)? = nil, at: Double = 0, id: UUID = UUID(),
                            status: BillSettlementStatus = .pending) -> BillSettlementSnapshot {
        var row = BillSettlementSnapshot(id: id, listID: UUID(), billID: nil, from: .member(userID: from), to: .member(userID: to),
                                         amountMinor: amount, currency: currency, settledAt: day.addingTimeInterval(at),
                                         createdBy: by ?? from, createdAt: day.addingTimeInterval(at))
        row.groupID = group
        row.status = status
        if let paid { row.paidMinor = paid.0; row.paidCurrency = paid.1; row.fxDate = "2026-11-12" }
        return row
    }

    private func rows(_ live: [BillSettlementSnapshot], declined: [BillSettlementSnapshot] = [], as user: String? = nil) -> [PaymentRow] {
        let ledger = BalanceMath.ledger(bills: [], settlements: live)
        let who = user ?? me
        return PaymentRows.rows(live: live, declined: declined, me: who, names: names(for: who), ledger: ledger, locale: en)
    }

    private func names(for user: String) -> BalanceNames {
        BalanceNames(myKey: PartyKey.member(user), members: [me: "You", sam: "Sam", alex: "Alex", olive: "Olive", vera: "Vera", paula: "Paula"])
    }

    // MARK: Waiting to Be Confirmed

    @Test func aPaymentToldToMeAsksMeToConfirmIt() {
        let row = rows([settlement(from: alex, to: me, 2340)])[0]
        #expect(row.text == "Alex says they paid you £23.40")
        #expect(row.role == .toConfirm && row.canConfirm && row.canDecline && !row.canCancel && !row.canDismiss)
        #expect(row.declineLabel == "I haven't received it")
        #expect(row.declineTitle == "Tell Alex you haven't received it?" && row.declineButton == "I Haven't Received It")
        #expect(row.promptMessage == "Confirm it once the money has arrived.")
    }

    @Test func aPaymentSomeoneElseRecordedForMeNamesBoth() {
        let row = rows([settlement(from: vera, to: me, 2340, by: olive)])[0]
        #expect(row.text == "Olive says Vera paid you £23.40")
        #expect(row.canConfirm)
    }

    @Test func aConvertedSettleUpAsksTheOtherPersonToConfirmTheTotal() {
        let group = UUID()
        let live = [settlement(from: me, to: alex, 2340, by: alex, group: group, paid: (2799, "GBP")),
                    settlement(from: alex, to: me, 1000, currency: "EUR", by: alex, group: group, paid: (2799, "GBP"))]
        let all = rows(live)
        #expect(all.count == 1, "A group is one row")
        let row = all[0]
        #expect(row.text == "Alex says you're settled up: £27.99 in total")
        #expect(row.rows.count == 2 && row.converted && row.canConfirm)
        #expect(row.declineLabel == "Not Yet" && row.declineTitle == "Tell Alex you're not settled up?" && row.declineButton == "Not Settled")
        #expect(row.promptMessage == "Confirm it if that's right.")
    }

    @Test func aPaymentIRecordedWaitsAndCanOnlyBeCancelled() {
        let mine = rows([settlement(from: me, to: sam, 2340)])[0]
        #expect(mine.text == "£23.40 sent, waiting for Sam to confirm")
        #expect(mine.role == .waiting && mine.canCancel && !mine.canConfirm && !mine.canDecline)
        #expect(mine.confirmerName == "Sam")
        let forOthers = rows([settlement(from: vera, to: paula, 2340, by: me)])[0]
        #expect(forOthers.text == "Vera paid Paula £23.40, waiting for Paula to confirm" && forOthers.canCancel)
        let group = UUID()
        let converted = rows([settlement(from: me, to: sam, 2340, by: me, group: group, paid: (2799, "GBP")),
                              settlement(from: sam, to: me, 1000, currency: "EUR", by: me, group: group, paid: (2799, "GBP"))])[0]
        #expect(converted.text == "Settled up as £27.99, waiting for Sam to confirm" && converted.canCancel)
    }

    @Test func anotherPersonsWaitingPaymentHasNoActions() {
        let row = rows([settlement(from: vera, to: paula, 2340, by: vera)])[0]
        #expect(row.text == "Vera paid Paula £23.40, waiting to be confirmed")
        #expect(row.role == .others && !row.canConfirm && !row.canDecline && !row.canCancel && !row.canDismiss)
    }

    @Test func aGroupIsOneRowWithItsChunksAddedUp() {
        let group = UUID()
        let live = [settlement(from: alex, to: me, 1_000_000_000, group: group), settlement(from: alex, to: me, 1_000_000_000, group: group),
                    settlement(from: alex, to: me, 500_000_000, group: group), settlement(from: sam, to: me, 700)]
        let all = rows(live)
        #expect(all.count == 2)
        let chunks = all.first { $0.rows.count == 3 }
        #expect(chunks?.text == "Alex says they paid you £25,000,000.00")
        #expect(chunks?.rows.map(\.amountMinor).reduce(0, +) == 2_500_000_000)
    }

    @Test func declinedPaymentsShowToTheirPayerWithDismiss() {
        let declined = settlement(from: me, to: sam, 2340)
        let row = rows([], declined: [declined])[0]
        #expect(row.text == "Sam hasn't received your £23.40 yet")
        #expect(row.role == .declined && row.canDismiss && !row.canConfirm && !row.canCancel)
        let group = UUID()
        let converted = rows([], declined: [settlement(from: me, to: sam, 2340, by: me, group: group, paid: (2799, "GBP")),
                                            settlement(from: sam, to: me, 1000, currency: "EUR", by: me, group: group, paid: (2799, "GBP"))])
        #expect(converted.count == 1 && converted[0].text == "Sam hasn't agreed to your settle-up of £27.99 yet")
    }

    @Test func waitingRowsAreOrderedMineToAnswerThenMineWaitingThenDeclinedThenOthers() {
        let others = settlement(from: vera, to: paula, 100, at: 400)
        let waiting = settlement(from: me, to: sam, 200, at: 300)
        let toAnswer = settlement(from: alex, to: me, 300, at: 100)
        let newer = settlement(from: olive, to: me, 400, at: 200)
        let declined = settlement(from: me, to: sam, 500, at: 500)
        let order = rows([others, waiting, toAnswer, newer], declined: [declined]).map(\.role)
        #expect(order == [.toConfirm, .toConfirm, .waiting, .declined, .others])
        let toConfirm = rows([toAnswer, newer])
        #expect(toConfirm.map(\.id) == [newer.id, toAnswer.id], "Newest first within a role")
    }

    @Test func aConfirmedPaymentIsNeverUnderWaitingToBeConfirmed() {
        let confirmed = settlement(from: alex, to: me, 2340, status: .confirmed)
        #expect(rows([confirmed]).isEmpty)
        // A pending payment to a guest counts at once, so nobody is asked either.
        var toGuest = settlement(from: me, to: sam, 100)
        toGuest.to = .guest(name: "Sam")
        #expect(rows([toGuest]).isEmpty)
        #expect(rows([settlement(from: alex, to: me, 2340), confirmed]).count == 1)
    }

    @Test func aWaitingPaymentIsNotInTheHistoryOrTheBalances() {
        let pending = settlement(from: me, to: sam, 2340, at: 10)
        let confirmed = settlement(from: me, to: sam, 500, at: 5, status: .confirmed)
        #expect(BalanceHistory.rows([pending, confirmed]).map(\.id) == [confirmed.id], "Only what counts is history")
        let waitingOnly = BalanceMath.ledger(bills: [], settlements: [pending])
        #expect(waitingOnly.nets.isEmpty && waitingOnly.pending.map(\.amount) == [2340])
        let both = BalanceMath.ledger(bills: [], settlements: [pending, confirmed])
        #expect(both.nets["GBP"]?[PartyKey.member(me)] == 500 && both.nets["GBP"]?[PartyKey.member(sam)] == -500, "Only the confirmed one nets")
    }

    @Test func aSettleUpRowKeepsWhatsLeftWhileAPaymentWaits() {
        let ledger = BalanceMath.ledger(bills: [], settlements: [settlement(from: me, to: sam, 1000, status: .pending)])
        let row = BalanceRow(currency: "GBP", Transfer(from: PartyKey.member(me), to: PartyKey.member(sam), amount: 2340))
        #expect(BalanceRowState.remaining(row, in: ledger) == 1340)
        let all = BalanceRow(currency: "GBP", Transfer(from: PartyKey.member(me), to: PartyKey.member(sam), amount: 1000))
        #expect(BalanceRowState.remaining(all, in: ledger) == 0, "Nothing to settle again while it's on its way")
        // The debt shrank after the payment was sent (a claim came off): still nothing, never a negative amount (T12 review).
        let less = BalanceRow(currency: "GBP", Transfer(from: PartyKey.member(me), to: PartyKey.member(sam), amount: 600))
        #expect(BalanceRowState.remaining(less, in: ledger) == 0)
        #expect(BalanceText.rowPending(1000, currency: "GBP", locale: en) == "£10.00 waiting to be confirmed")
        #expect(BalanceRowState.pairHasPending(PartyKey.member(me), PartyKey.member(sam), in: ledger))
        #expect(!BalanceRowState.pairHasPending(PartyKey.member(me), PartyKey.member(alex), in: ledger))
    }

    // MARK: A tapped alert

    @Test func theAlertRouteFindsTheRowOrItsGroup() {
        let group = UUID(), single = UUID()
        let live = [settlement(from: alex, to: me, 100, group: group), settlement(from: alex, to: me, 200, group: group),
                    settlement(from: sam, to: me, 300, id: single)]
        #expect(SettlementAlertRoute.match(single.uuidString.lowercased(), in: live)?.id == single)
        #expect(SettlementAlertRoute.match(group.uuidString.lowercased(), in: live)?.groupID == group, "A group's id names the payment")
        #expect(SettlementAlertRoute.match(live[1].id.uuidString.lowercased(), in: live)?.id == live[1].id)
        #expect(SettlementAlertRoute.match(UUID().uuidString.lowercased(), in: live) == nil, "Not loaded yet: keep waiting")
        #expect(SettlementAlertRoute.match("", in: live) == nil && SettlementAlertRoute.match("nonsense", in: live) == nil)
    }

    /// The screen on top's wait for a tapped alert's payment (`BalanceSheets`, T8 review: the route had no test): it
    /// keeps looking while the list's payments load, opens Balances on the payment (a group's id for a group), forgets
    /// the key after 40 looks, and keeps it when the screen goes.
    @Test func theAlertRouteWaitsForThePaymentThenFocusesItsGroup() async {
        let group = UUID(), single = UUID()
        let rows = [settlement(from: alex, to: me, 100, group: group), settlement(from: alex, to: me, 200, group: group),
                    settlement(from: sam, to: me, 300, id: single)]
        var looks = 0, pauses = 0
        let found = await SettlementAlertRoute.wait(for: rows[1].id.uuidString.lowercased(), known: {
            looks += 1
            return looks < 3 ? [] : rows   // loaded on the third look
        }, pause: { pauses += 1; return true })
        #expect(found == .found(focus: group) && looks == 3 && pauses == 2, "A group's row opens the whole payment")
        let alone = await SettlementAlertRoute.wait(for: single.uuidString.uppercased(), known: { rows }, pause: { true })
        #expect(alone == .found(focus: single))
        looks = 0
        let never = await SettlementAlertRoute.wait(for: UUID().uuidString, known: { looks += 1; return rows }, pause: { true })
        #expect(never == .gaveUp && looks == 40, "20 s of looks, then the key is forgotten")
        let gone = await SettlementAlertRoute.wait(for: UUID().uuidString, known: { rows }, pause: { false })
        #expect(gone == .cancelled, "The screen went: the key stays for the next one")
    }

    /// What the prompt opens (§9.10): a refused record's payment first (waiting for it to load), then the tapped
    /// alert's when it's mine to answer, even if asked before, then the first one this session hasn't asked about.
    @Test func thePromptOpensTheRequestThenTheAlertsPaymentThenTheFirstUnasked() {
        let list = UUID(), other = UUID(), group = UUID()
        var waiting = settlement(from: alex, to: me, 100, group: group)
        waiting.listID = list
        var older = settlement(from: sam, to: me, 300, at: -60)
        older.listID = list
        var mine = settlement(from: me, to: sam, 50)
        mine.listID = list
        let live = [waiting, older, mine]
        let canAnswer: (BillSettlementSnapshot) -> Bool = { BillSettlementSnapshot.userID($0.to) == self.me }
        let toConfirm = [older, waiting]
        func choose(request: SettlementPromptRequest? = nil, focus: UUID? = nil, considered: Bool = false,
                    asked: Set<UUID> = []) -> PaymentPromptChoice {
            PaymentPromptChoice.choose(request: request, listIDs: [list], focus: focus, focusConsidered: considered, live: live,
                                       canAnswer: canAnswer, toConfirm: toConfirm, asked: asked)
        }
        let request = SettlementPromptRequest(listID: list, settlementID: waiting.id)
        #expect(choose(request: request, focus: older.id) == .request(waiting, request), "A refused record's payment comes first")
        let early = SettlementPromptRequest(listID: list, settlementID: UUID())
        #expect(choose(request: early, focus: older.id) == .waitingForRequest, "…once it has loaded; nothing else meanwhile")
        let elsewhere = SettlementPromptRequest(listID: other, settlementID: UUID())
        #expect(choose(request: elsewhere) == .next(older), "Another scope's request isn't this screen's")
        #expect(choose(focus: group, asked: [group, older.id]) == .focus(waiting), "The alert's payment, by its group, even if asked")
        #expect(choose(focus: mine.id) == .next(older), "Not mine to answer: the usual prompt")
        #expect(choose(focus: group, considered: true) == .next(older), "The alert's prompt is considered once")
        #expect(choose(asked: [older.id]) == .next(waiting) && choose(asked: [older.id, group]) == .none)
    }

    @Test func thePromptAsksOncePerPaymentPerSession() {
        PaymentPromptMemory.reset()
        defer { PaymentPromptMemory.reset() }
        let group = UUID()
        let first = settlement(from: alex, to: me, 100, group: group), second = settlement(from: alex, to: me, 200, group: group)
        let other = settlement(from: sam, to: me, 300)
        #expect(PaymentPromptMemory.next(from: [first, other])?.id == first.id)
        PaymentPromptMemory.markAsked(second)
        #expect(PaymentPromptMemory.next(from: [first, other])?.id == other.id, "The group was asked about through its other row")
        PaymentPromptMemory.markAsked(other)
        #expect(PaymentPromptMemory.next(from: [first, other]) == nil)
    }

    // MARK: The buttons

    private final class Answers: PaymentAnswering {
        var confirmed: [BillSettlementSnapshot] = []
        var declined: [BillSettlementSnapshot] = []
        func confirm(settlement: BillSettlementSnapshot) throws { confirmed.append(settlement) }
        func decline(settlement: BillSettlementSnapshot) throws { declined.append(settlement) }
    }

    private func localStore() throws -> LocalBillStore {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: Bill.self, BillLine.self, BillParticipant.self, BillClaim.self, BillSettlement.self,
                                           ClearList.self, ListItem.self, configurations: config)
        return LocalBillStore(context: ModelContext(container))
    }

    @Test func confirmAndDeclineAnswerTheWholeGroupWithOneCall() throws {
        let group = UUID()
        let live = [settlement(from: me, to: alex, 2340, by: alex, group: group, paid: (2799, "GBP")),
                    settlement(from: alex, to: me, 1000, currency: "EUR", by: alex, group: group, paid: (2799, "GBP"))]
        let row = rows(live)[0]
        let answers = Answers()
        let actions = BalanceActions(store: try localStore(), answerer: answers)
        let toast = try actions.confirm(row)
        #expect(toast.message == "Payment confirmed." && toast.undo == nil)
        #expect(answers.confirmed.count == 1 && answers.confirmed[0].groupID == group, "One answer covers the group")
        try actions.decline(row)
        #expect(answers.declined.count == 1 && answers.confirmed.count == 1)
    }

    @Test func onlyTheOneWhoConfirmsItCanAnswer() throws {
        let answers = Answers()
        let actions = BalanceActions(store: try localStore(), answerer: answers)
        let mine = rows([settlement(from: me, to: sam, 100)])[0]
        let others = rows([settlement(from: vera, to: paula, 100)])[0]
        #expect(throws: BillStoreError.paymentForbidden) { try actions.confirm(mine) }
        #expect(throws: BillStoreError.paymentForbidden) { try actions.decline(others) }
        #expect(answers.confirmed.isEmpty && answers.declined.isEmpty)
        let personal = BalanceActions(store: try localStore(), answerer: nil)
        let waiting = rows([settlement(from: alex, to: me, 100)])[0]
        #expect(throws: BillStoreError.paymentForbidden) { try personal.confirm(waiting) }
    }

    @Test func cancelTakesBackEveryRowOfAGroupAndUndoBringsThemBack() throws {
        let store = try localStore()
        let plan = SettlementPlan(rows: [SettlementPlan.Row(from: .me, to: .guest(name: "Sam"), amountMinor: 2340, currency: "GBP"),
                                         SettlementPlan.Row(from: .guest(name: "Sam"), to: .me, amountMinor: 1000, currency: "EUR")],
                                  groupID: UUID(), paid: SettlementPlan.Paid(minor: 2799, currency: "GBP", fxDate: "2026-11-12"))
        let list = UUID()
        try store.record(plan, listID: list)
        let recorded = store.settlements(listID: list)
        #expect(recorded.count == 2)
        let row = PaymentRow(id: recorded[0].id, rows: recorded, role: .waiting, converted: true, text: "x", payerName: "You",
                             confirmerName: "Sam", date: nil)
        let actions = BalanceActions(store: store, answerer: nil)
        let toast = try actions.cancel(row)
        #expect(toast.message == "Payment cancelled." && toast.undo?.count == 2)
        #expect(store.settlements(listID: list).isEmpty, "Every row went")
        try actions.restore(try #require(toast.undo))
        #expect(store.settlements(listID: list).count == 2, "Undo brings the whole payment back")
        let removed = try actions.remove(store.settlements(listID: list))
        #expect(removed.message == "Payment removed." && store.settlements(listID: list).isEmpty)
        let notMine = PaymentRow(id: recorded[0].id, rows: recorded, role: .others, converted: true, text: "x", payerName: "", confirmerName: "", date: nil)
        #expect(throws: BillStoreError.paymentForbidden) { try actions.cancel(notMine) }
    }

    /// On a shared list the toast's Undo is offered only to someone who may bring the payment back (D34, T8 review: a
    /// personal store always may, so the test above can't tell): the owner removes Alex's payment to Sam, no Undo.
    @Test func theOwnerRemovesSomeoneElsesPaymentWithoutAnUndo() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        device.role = "owner"
        await device.start()
        let list = UUID()
        let theirs = device.server.putSettlement(list: list, from: alex, to: sam, amount: 400, status: "confirmed", createdBy: alex,
                                                 confirmedBy: sam)
        let toMe = device.server.putSettlement(list: list, from: sam, to: device.me, amount: 100, status: "confirmed", createdBy: sam,
                                               confirmedBy: device.me)
        await device.bills.refresh(listIDs: [list])
        let actions = BalanceActions(store: device.bills, answerer: device.bills)
        let removed = try actions.remove([try #require(device.bills.settlements(listID: list).first { $0.id == theirs })])
        #expect(removed.message == "Payment removed." && removed.undo == nil, "The owner undoes it but never brings it back")
        let mine = try actions.remove([try #require(device.bills.settlements(listID: list).first { $0.id == toMe })])
        #expect(mine.undo?.map(\.id) == [toMe], "Its recipient can")
        try actions.restore(try #require(mine.undo))
        await device.bills.settle()
        #expect(device.bills.settlements(listID: list).map(\.id) == [toMe] && device.bills.lastError == nil)
    }

    /// Edit Expense reads back the shares it was saved with, also when they don't divide one unit evenly (T8 review:
    /// 10 and 7 shares came back "Equally", and saving made them equal).
    @Test func anEditedExpenseKeepsItsShares() throws {
        #expect(ExpenseForm.weights(recovering: QuickSplit.parts(weights: [10, 7])) == [10, 7])
        #expect(ExpenseForm.weights(recovering: QuickSplit.parts(weights: [2, 1, 1])) == [2, 1, 1])
        #expect(ExpenseForm.weights(recovering: QuickSplit.parts(weights: [99, 98, 1])) == [99, 98, 1])
        #expect(ExpenseForm.weights(recovering: QuickSplit.parts(weights: [4, 2])) == [2, 1], "The same split, its smallest shares")
        #expect(ExpenseForm.weights(recovering: [360_360, 360_359]) == nil, "Not an editor's shares")
        let store = try localStore()
        let dinner = QuickExpense(name: "Dinner", amountMinor: 1700, currency: "GBP", date: "2026-11-12", payer: .me,
                                  people: [.me, .guest(name: "Sam")], weights: [10, 7])
        let saved = try store.createExpense(dinner, listID: nil)
        let form = ExpenseForm(editing: try #require(store.bill(id: saved.id)), names: BillNames(), others: [], today: "2026-11-12")
        #expect(form.byShares && form.included.map(\.shares) == [10, 7])
        #expect(form.expense()?.weights == [10, 7], "Saved again as it was")
    }

    // MARK: Add Expense

    private func taxiForm() -> ExpenseForm {
        var form = ExpenseForm(currency: "GBP", date: "2026-11-12", people: [.init(key: .me, name: "You")])
        form.name = "Taxi"
        form.amountText = "30.00"
        form.addGuest("Sam")
        form.addGuest("Alex")
        return form
    }

    @Test func theTaxiFormSavesAnExpenseSplitThreeWays() throws {
        let form = taxiForm()
        #expect(form.problems().isEmpty)
        let expense = try #require(form.expense())
        #expect(expense.amountMinor == 3000 && expense.payer == .me)
        #expect(expense.people == [.me, .guest(name: "Sam"), .guest(name: "Alex")] && expense.weights == nil)
        #expect(Set(form.amounts(billID: UUID()).values) == [1000], "£30.00 three ways is exact")
        #expect(form.footer { _ in "x" } == "Everyone in the split owes you their share.")
    }

    @Test func sharesBecomeWeightsAndTheirAmounts() throws {
        var form = taxiForm()
        form.amountText = "100.00"
        form.byShares = true
        form.people[0].shares = 2
        let expense = try #require(form.expense())
        #expect(expense.weights == [2, 1, 1])
        let amounts = form.amounts(billID: UUID())
        #expect(amounts[.me] == 5000 && amounts[.guest(name: "Sam")] == 2500 && amounts[.guest(name: "Alex")] == 2500)
        #expect(ExpenseForm.sharesText(1) == "1 share" && ExpenseForm.sharesText(3) == "3 shares")
    }

    @Test func aFormSavesOnlyWithANameAnAmountAndSomeoneInTheSplit() {
        var form = taxiForm()
        form.name = "  "
        #expect(form.problems() == [.name])
        form = taxiForm()
        form.amountText = "abc"
        #expect(form.problems().contains(.amount))
        form = taxiForm()
        form.amountText = "0"
        #expect(form.problems() == [.amount])
        form = taxiForm()
        for index in form.people.indices { form.people[index].included = false }
        #expect(form.problems().contains(.people))
        #expect(form.footer { _ in "x" } == "Choose who it's split between.")
        #expect(form.amounts(billID: UUID()).isEmpty)
    }

    @Test func aPayerOutsideTheSplitIsStillTheExpensesPayer() throws {
        var form = taxiForm()
        form.payer = .guest(name: "Sam")
        form.people[1].included = false
        let expense = try #require(form.expense())
        #expect(expense.payer == .guest(name: "Sam") && !expense.people.contains(.guest(name: "Sam")))
        #expect(form.footer { _ in "Sam" } == "Everyone in the split owes Sam their share.")
        #expect(form.amounts(billID: UUID())[.guest(name: "Sam")] == nil)
    }

    @Test func aGuestAddedTwiceIsOneGuest() {
        var form = taxiForm()
        let again = form.addGuest("sam")
        #expect(!again && form.people.count == 3)
        let blank = form.addGuest("   ")
        #expect(!blank)
    }
}
