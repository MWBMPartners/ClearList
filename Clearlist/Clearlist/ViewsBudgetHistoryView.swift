//
//  ViewsBudgetHistoryView.swift
//  Clearlist
//
//  Shows budget carryover history for permanent lists.
//  "You saved £12 last week, carried over" — makes the budget feature more visible.
//

import SwiftUI
import Combine
import SwiftData
import Charts

// MARK: - Budget Week Summary

struct BudgetWeekSummary: Identifiable {
    let id = UUID()
    let weekStart: Date
    let weekEnd: Date
    let budget: Double
    let spent: Double

    var savings: Double { budget - spent }
    var isOverBudget: Bool { spent > budget }
    var usagePercent: Double { budget > 0 ? (spent / budget) * 100 : 0 }

    var weekLabel: String {
        let formatter = DateFormatter()
        formatter.dateFormat = "d MMM"
        formatter.locale = Locale(identifier: "en_GB")
        return "w/c \(formatter.string(from: weekStart))"
    }
}

// MARK: - Budget History View

struct BudgetHistoryView: View {
    let list: ClearList

    @Environment(\.modelContext) private var modelContext

    @State private var weekSummaries: [BudgetWeekSummary] = []

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 16) {
                carryoverCard
                if !weekSummaries.isEmpty {
                    chartSection
                    weeklySummariesSection
                }
            }
            .padding(16)
        }
        .background(Color.systemGroupedBackground)
        .navigationTitle("Budget History")
        .task {
            buildWeekSummaries()
        }
    }

    // MARK: - Carryover Card

    private var carryoverCard: some View {
        VStack(spacing: 12) {
            HStack {
                Image(systemName: "banknote")
                    .foregroundStyle(.green)
                Text("Running Balance")
                    .font(.system(size: 16, weight: .semibold))
                Spacer()
            }

            let carryover = list.budgetCarryover ?? 0
            HStack(alignment: .firstTextBaseline) {
                Text(carryover >= 0 ? "+" : "")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(carryover >= 0 ? .green : .red)
                +
                Text(formatCurrency(abs(carryover)))
                    .font(.system(size: 28, weight: .bold))
                    .foregroundStyle(carryover >= 0 ? .green : .red)
                Spacer()
            }

            Text(carryover >= 0
                 ? "Cumulative savings from staying under budget"
                 : "Cumulative overspend across weeks"
            )
            .font(.system(size: 12))
            .foregroundStyle(.secondary)

            if let budget = list.budget {
                Divider()
                HStack {
                    Label("Weekly budget", systemImage: "target")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Text(formatCurrency(budget))
                        .font(.system(size: 13, weight: .semibold))
                }
            }
        }
        .padding(16)
        .background(Color.systemBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    // MARK: - Chart

    @ViewBuilder
    private var chartSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Weekly Spending vs Budget")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(.secondary)

            Chart(weekSummaries) { week in
                BarMark(
                    x: .value("Week", week.weekLabel),
                    y: .value("Spent", week.spent)
                )
                .foregroundStyle(week.isOverBudget ? Color.red.opacity(0.7) : Color.blue.opacity(0.7))

                if let budget = list.budget {
                    RuleMark(y: .value("Budget", budget))
                        .lineStyle(.init(lineWidth: 1.5, dash: [5, 3]))
                        .foregroundStyle(.orange)
                        .annotation(position: .top, alignment: .trailing) {
                            Text("Budget")
                                .font(.system(size: 10))
                                .foregroundStyle(.orange)
                        }
                }
            }
            .frame(height: 200)
            .chartYAxis {
                AxisMarks(position: .leading) { value in
                    AxisValueLabel {
                        if let v = value.as(Double.self) {
                            Text("£\(v, specifier: "%.0f")")
                                .font(.system(size: 10))
                        }
                    }
                }
            }
        }
        .padding(16)
        .background(Color.systemBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    // MARK: - Weekly Summaries

    private var weeklySummariesSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Weekly Breakdown")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(.secondary)

            ForEach(weekSummaries) { week in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(week.weekLabel)
                            .font(.system(size: 14, weight: .medium))
                        Text("Spent \(formatCurrency(week.spent))")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    }

                    Spacer()

                    VStack(alignment: .trailing, spacing: 2) {
                        Text(week.isOverBudget
                             ? "-\(formatCurrency(abs(week.savings)))"
                             : "+\(formatCurrency(week.savings))"
                        )
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(week.isOverBudget ? .red : .green)

                        Text("\(Int(week.usagePercent))% of budget")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.vertical, 6)

                if week.id != weekSummaries.last?.id {
                    Divider()
                }
            }
        }
        .padding(16)
        .background(Color.systemBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    // MARK: - Build Data

    private func buildWeekSummaries() {
        guard let budget = list.budget, budget > 0 else { return }

        let calendar = Calendar.current
        let now = Date()

        // Look back 8 weeks
        var summaries: [BudgetWeekSummary] = []
        for weeksAgo in 0..<8 {
            guard let weekStart = calendar.date(byAdding: .weekOfYear, value: -weeksAgo, to: now),
                  let weekInterval = calendar.dateInterval(of: .weekOfYear, for: weekStart) else { continue }

            // Get receipts in this week
            let start = weekInterval.start
            let end = weekInterval.end
            let spent = AnalyticsService.totalSpend(from: start, to: end, in: modelContext)

            summaries.append(BudgetWeekSummary(
                weekStart: start,
                weekEnd: end,
                budget: budget,
                spent: spent
            ))
        }

        weekSummaries = summaries.reversed() // chronological order
    }

    // MARK: - Formatting

    private func formatCurrency(_ value: Double) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = "GBP"
        return formatter.string(from: NSNumber(value: value)) ?? "£\(String(format: "%.2f", value))"
    }
}
