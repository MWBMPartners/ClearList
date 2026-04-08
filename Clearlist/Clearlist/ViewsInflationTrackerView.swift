//
//  ViewsInflationTrackerView.swift
//  Clearlist
//
//  Receipt Insights / Inflation Tracker — shows month-over-month price
//  changes, category-level inflation, and per-item price trends.
//

import SwiftUI
import Combine
import SwiftData
import Charts

// MARK: - Inflation Tracker View

struct InflationTrackerView: View {

    @Environment(\.modelContext) private var modelContext

    @State private var summary: InflationSummary?
    @State private var selectedMonths = 3
    @State private var isLoading = true

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 16) {
                monthsPicker

                if isLoading {
                    ProgressView()
                        .padding(40)
                } else if let summary {
                    overallCard(summary)
                    if !summary.basketInflation.isEmpty {
                        basketTrendChart(summary)
                    }
                    if !summary.categoryInflation.isEmpty {
                        categorySection(summary)
                    }
                    if !summary.biggestIncreases.isEmpty {
                        itemsSection(
                            title: "Biggest Price Increases",
                            icon: "arrow.up.right",
                            color: .red,
                            items: summary.biggestIncreases
                        )
                    }
                    if !summary.biggestDecreases.isEmpty {
                        itemsSection(
                            title: "Biggest Price Drops",
                            icon: "arrow.down.right",
                            color: .green,
                            items: summary.biggestDecreases
                        )
                    }
                } else {
                    emptyState
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
        }
        .background(Color.systemGroupedBackground)
        .navigationTitle("Price Trends")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .task { loadData() }
        .onChange(of: selectedMonths) { _, _ in loadData() }
    }

    // MARK: Months Picker

    private var monthsPicker: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach([1, 3, 6, 12], id: \.self) { months in
                    Button {
                        withAnimation { selectedMonths = months }
                    } label: {
                        Text(months == 1 ? "1M" : months == 12 ? "1Y" : "\(months)M")
                            .font(.system(size: 13, weight: .semibold))
                            .padding(.horizontal, 14)
                            .padding(.vertical, 6)
                            .background(
                                selectedMonths == months ? accentColor.opacity(0.15) : Color.clear,
                                in: Capsule()
                            )
                            .foregroundStyle(selectedMonths == months ? accentColor : .secondary)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: Overall Card

    private func overallCard(_ summary: InflationSummary) -> some View {
        VStack(spacing: 12) {
            Text("Your Grocery Basket")
                .font(.headline)

            HStack(alignment: .firstTextBaseline, spacing: 4) {
                Text(String(format: "%+.1f%%", summary.overallChangePercent))
                    .font(.system(size: 36, weight: .bold, design: .rounded))
                    .foregroundStyle(inflationColor(summary.overallChangePercent))

                Text("vs \(summary.periodLabel) ago")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }

            HStack(spacing: 20) {
                VStack {
                    Text("\(summary.totalItemsTracked)")
                        .font(.system(size: 18, weight: .semibold))
                    Text("Items tracked")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                VStack {
                    Text("\(summary.stableItems)")
                        .font(.system(size: 18, weight: .semibold))
                    Text("Stable prices")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                VStack {
                    Text("\(summary.biggestIncreases.count)")
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(.red)
                    Text("Increased")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                VStack {
                    Text("\(summary.biggestDecreases.count)")
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(.green)
                    Text("Decreased")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14))
    }

    // MARK: Basket Trend Chart

    private func basketTrendChart(_ summary: InflationSummary) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Monthly Basket Cost Change")
                .font(.system(size: 14, weight: .semibold))

            Chart(summary.basketInflation) { point in
                BarMark(
                    x: .value("Month", point.periodLabel),
                    y: .value("Change %", point.changePercent)
                )
                .foregroundStyle(point.changePercent >= 0 ? Color.red.opacity(0.7) : Color.green.opacity(0.7))
                .cornerRadius(4)
            }
            .chartYAxis {
                AxisMarks(position: .leading) { value in
                    AxisGridLine()
                    AxisValueLabel {
                        if let v = value.as(Double.self) {
                            Text(String(format: "%.0f%%", v))
                                .font(.system(size: 10))
                        }
                    }
                }
            }
            .frame(height: 180)
        }
        .padding(14)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14))
    }

    // MARK: Category Section

    private func categorySection(_ summary: InflationSummary) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("By Category")
                .font(.system(size: 14, weight: .semibold))

            ForEach(summary.categoryInflation) { cat in
                HStack {
                    Text(cat.category.emoji)
                    Text(cat.category.displayName)
                        .font(.system(size: 14))
                    Spacer()
                    Text(String(format: "%+.1f%%", cat.changePercent))
                        .font(.system(size: 14, weight: .semibold, design: .monospaced))
                        .foregroundStyle(inflationColor(cat.changePercent))
                }
                .padding(.vertical, 4)
            }
        }
        .padding(14)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14))
    }

    // MARK: Items Section

    private func itemsSection(
        title: String,
        icon: String,
        color: Color,
        items: [ItemInflationDetail]
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: icon)
                    .foregroundStyle(color)
                Text(title)
                    .font(.system(size: 14, weight: .semibold))
            }

            ForEach(items) { item in
                HStack {
                    Text(item.emoji)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(item.itemName)
                            .font(.system(size: 14, weight: .medium))
                        HStack(spacing: 4) {
                            Text(formatPrice(item.previousPrice))
                                .strikethrough()
                                .foregroundStyle(.secondary)
                            Image(systemName: "arrow.right")
                                .font(.system(size: 9))
                                .foregroundStyle(.secondary)
                            Text(formatPrice(item.currentPrice))
                                .foregroundStyle(color)
                        }
                        .font(.system(size: 12))
                    }
                    Spacer()
                    Text(String(format: "%+.1f%%", item.changePercent))
                        .font(.system(size: 14, weight: .semibold, design: .monospaced))
                        .foregroundStyle(color)
                }
                .padding(.vertical, 4)
            }
        }
        .padding(14)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14))
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 12) {
            Image(systemName: "chart.line.uptrend.xyaxis")
                .font(.system(size: 40))
                .foregroundStyle(.secondary)
            Text("Not Enough Data Yet")
                .font(.headline)
            Text("Scan receipts over time to see how your grocery prices are changing. You need receipts from at least two different time periods.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(40)
    }

    // MARK: Helpers

    private func loadData() {
        isLoading = true
        summary = InflationTrackerService.summary(months: selectedMonths, in: modelContext)
        isLoading = false
    }

    private func inflationColor(_ percent: Double) -> Color {
        if percent >= 5 { return .red }
        if percent <= -5 { return .green }
        return .primary
    }

    private func formatPrice(_ price: Double) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = "GBP"
        return formatter.string(from: NSNumber(value: price)) ?? String(format: "%.2f", price)
    }
}
