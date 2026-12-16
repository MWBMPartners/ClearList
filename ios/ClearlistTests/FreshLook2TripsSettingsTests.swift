//
//  FreshLook2TripsSettingsTests.swift
//  ClearlistTests
//
//  Fresh look, pass 2 (trips, bills, settings, extensions): the words and rules those fixes added.
//

import Foundation
import Testing
@testable import Clearlist

struct FreshLook2TripsWordsTests {
    @Test func theWeatherDetailSaysLastYearForOneSample() {
        #expect(WeatherSheetText.typicalDetail(samples: 1) == "Typical for this time of year, from the same dates last year.")
        #expect(WeatherSheetText.typicalDetail(samples: 3) == "Typical for this time of year, from the same dates in the last 3 years.")
    }

    @Test func tripAndBillCountsInflect() {
        #expect(TripText.planCount(0) == "No plans yet")
        #expect(TripText.planCount(1) == "1 plan")
        #expect(TripText.planCount(12) == "12 plans")
        #expect(TripText.stopCount(1) == "1 stop")
        #expect(TripText.stopCount(2) == "2 stops")
        #expect(TripText.dayCount(1) == "1 day")
        #expect(TripText.dayCount(4) == "4 days")
        #expect(ExpenseForm.sharesText(1) == "1 share")
        #expect(ExpenseForm.sharesText(3) == "3 shares")
        #expect(VoteText.value(VoteTally(count: 1, mine: false)) == "1 vote")
        #expect(VoteText.value(VoteTally(count: 3, mine: false)) == "3 votes")
        #expect(VoteText.value(VoteTally(count: 3, mine: true)) == "3 votes, including yours")
        #expect(BookingText.addLabel(plans: 1, proposals: 0) == "Add 1 Plan")
        #expect(BookingText.addLabel(plans: 3, proposals: 2) == "Add 3 Plans")
    }

    @Test func theOptimiseHeaderIsTitleCase() {
        #expect(OptimiseText.newOrder == "New Order")
    }

    @Test func theFieldHintsNameTheBound() {
        #expect(ExpenseForm.nameHint == "Add a name.")
        #expect(ExpenseForm.amountHint(currency: "GBP", locale: Locale(identifier: "en_GB"))
                == "Enter an amount above 0 and up to £10,000,000.00.")
    }
}

struct BillComplianceTests {
    @Test func aBillSaysWhereItsLinesCameFrom() {
        #expect(BillText.compliance(for: .scan) == "Calculated from the receipt; check before paying.")
        #expect(BillText.compliance(for: .manual) == "Calculated from the lines you entered; check before paying.")
        #expect(BillText.compliance(for: .expense) == nil)
        #expect(BillText.compliance(for: .recurring) == nil)
    }

    @Test func balancesSayBillsWhenThereIsNoReceipt() {
        #expect(BalanceText.complianceText(sources: []) == "Calculated from the receipts; check before paying.")
        #expect(BalanceText.complianceText(sources: [.scan, .expense]) == "Calculated from the receipts; check before paying.")
        #expect(BalanceText.complianceText(sources: [.expense, .recurring]) == "Calculated from the bills; check before paying.")
    }

    @Test func aNewBillIsKeptBehindAQuestionOnlyWhenItHoldsSomething() {
        var form = BillEditorForm()
        #expect(!form.hasEntries)
        form.lines = [.init()]
        #expect(!form.hasEntries, "A blank line is nothing to lose")
        form.lines[0].name = "Pasta"
        #expect(form.hasEntries)
        form.lines = []
        form.merchant = "  "
        #expect(!form.hasEntries)
        form.merchant = "Dishoom"
        #expect(form.hasEntries)
        form.merchant = ""
        form.source = .scan
        #expect(form.hasEntries, "A scan cost one of the month's reads")
    }
}

struct WidgetSpokenSummaryTests {
    private func list(budget: Double? = nil, spend: Double? = nil, checked: Int = 3, total: Int = 8) -> WidgetListSnapshot {
        let items = (0..<total).map {
            WidgetItemSnapshot(id: "\($0)", name: "Item \($0)", emoji: "🥛", quantity: 1, unit: "", isChecked: $0 < checked, category: nil)
        }
        return WidgetListSnapshot(id: "g", name: "Groceries", emoji: "🛒", accentColorHex: "#34C759", isPinned: false,
                                  budget: budget, estimatedSpend: spend, items: items)
    }

    @Test func aListReadsAsOneSentence() {
        #expect(list().spokenSummary == "Groceries, 3 of 8 collected")
    }

    @Test func aBudgetReadsAsPercentUsed() {
        #expect(list(budget: 200, spend: 90).spokenSummary == "Groceries, 45 percent of budget used")
        #expect(list(budget: 100, spend: 150).spokenSummary == "Groceries, 150 percent of budget used")
    }
}
