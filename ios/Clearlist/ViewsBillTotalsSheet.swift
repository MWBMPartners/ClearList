//
//  ViewsBillTotalsSheet.swift
//  Clearlist
//
//  Everyone's Totals, and the card "Share as Image" draws (holiday plan M7, docs/plans/designs/M7-bills.md
//  §5.5): what each person owes, what they put in at the table, and what nobody has claimed yet.
//

import SwiftUI

struct BillTotalsSheet: View {
    let bill: BillSnapshot
    let names: BillNames

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if let result = bill.result {
                    Section {
                        ForEach(names.ordered(bill)) { person in
                            let amount = result.shares[person.id]?.total ?? 0
                            personRow(person, amount: amount)
                        }
                        if result.unclaimed.total != 0 {
                            row(name: "Unclaimed", badge: false, amount: result.unclaimed.total, cash: nil)
                                .accessibilityIdentifier("bill-people-unclaimed")
                        }
                    } footer: {
                        let over = BillMath.cashOver(result, step: BillText.cashStep(bill.currency))
                        if bill.mode == .payAtTable, over > 0 {
                            Text("Rounded up for cash: \(MinorUnits.text(over, code: bill.currency)) over the bill.")
                                .accessibilityIdentifier("bill-cash-over")
                        }
                    }
                    .styledRow()
                }
            }
            .styledList()
            .navigationTitle("Everyone's Totals")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                        .fontWeight(.semibold)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .billRefusalAlert(listID: bill.listID, billID: bill.id)
    }

    private func personRow(_ person: BillSnapshot.Participant, amount: Int64) -> some View {
        let cash = bill.mode == .payAtTable ? BillText.cashLine(amount, currency: bill.currency) : nil
        return row(name: names.name(person), badge: person.isGuest, amount: amount, cash: cash)
            .accessibilityIdentifier("bill-people-\(names.name(person))")
    }

    private func row(name: String, badge: Bool, amount: Int64, cash: String?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .firstTextBaseline) {
                Text(name).font(.app(.body))
                if badge { GuestBadge() }
                Spacer(minLength: 8)
                Text(MinorUnits.text(amount, code: bill.currency))
                    .font(.app(.body, weight: .semibold))
                    .monospacedDigit()
            }
            if let cash {
                Text(cash).font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// The summary as a picture (360 pt wide, on the style's surface), rendered by `ImageRenderer` for Share as Image.
struct BillSummaryCard: View {
    let text: String

    var body: some View {
        let theme = Theme.current
        let lines = text.components(separatedBy: "\n")
        VStack(alignment: .leading, spacing: 4) {
            ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                if line.isEmpty {
                    Spacer().frame(height: 8)
                } else {
                    Text(line)
                        .font(index == 0 ? .app(.title3, weight: .bold)
                              : line == lines.last ? .app(.footnote) : .app(.body))
                        .foregroundStyle(line == lines.last ? theme.textSecondary : theme.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .padding(20)
        .frame(width: 360, alignment: .leading)
        .background(theme.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }
}
