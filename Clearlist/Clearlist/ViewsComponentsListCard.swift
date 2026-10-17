//
//  ListCard.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI

// MARK: - Progress Ring

struct ProgressRing: View {
    let progress: Double   // 0.0 … 1.0
    let color: Color
    var lineWidth: CGFloat = 3.5

    var body: some View {
        ZStack {
            Circle()
                .stroke(color.opacity(0.18), lineWidth: lineWidth)
            Circle()
                .trim(from: 0, to: max(0, min(1, progress)))
                .stroke(color, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .animation(.easeInOut(duration: 0.35), value: progress)
        }
    }
}

// MARK: - List Card

struct ListCard: View {
    let list: ClearList
    /// Open items given to the user (see `ListAssignments.openItemsForMe`).
    var yoursCount: Int = 0
    /// Observed so the budget line redraws in a newly chosen currency.
    @AppStorage(CurrencyFormat.defaultsKey, store: CurrencyFormat.sharedDefaults) private var currencySetting = ""

    private var hasBudgetBar: Bool {
        list.budget != nil && list.estimatedTotal != nil
    }

    var body: some View {
        // Color(hex:) parses the string and checkedCount walks every item, so
        // derive them (and the progress built from them) once per render.
        let accentColor = Color(hex: list.accentColorHex)
        let total = list.totalCount
        let checked = list.checkedCount
        let progress = total > 0 ? Double(checked) / Double(total) : 0

        VStack(spacing: 0) {
            // ── Main row ──────────────────────────────────────────────
            HStack(alignment: .center, spacing: 12) {

                // Emoji badge
                ZStack {
                    RoundedRectangle(cornerRadius: 13, style: .continuous)
                        .fill(accentColor.opacity(0.14))
                        .frame(width: 54, height: 54)
                    Text(list.emoji)
                        .font(.system(size: 30))
                }

                // Name + counts
                VStack(alignment: .leading, spacing: 4) {

                    HStack(spacing: 5) {
                        Text(list.name)
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(.primary)
                            .lineLimit(1)

                        if list.isPinned {
                            Image(systemName: "pin.fill")
                                .font(.system(size: 10))
                                .foregroundStyle(AppTheme.brand)
                                .accessibilityLabel("Pinned")
                        }
                    }

                    HStack(spacing: 4) {
                        Text(total > 0 ? "\(checked) of \(total) \(total == 1 ? "item" : "items")" : "No items yet")
                            .foregroundStyle(.secondary)
                        if yoursCount > 0 {
                            Text("· \(yoursCount) yours")
                                .fontWeight(.semibold)
                                .foregroundStyle(AppTheme.brand)
                        }
                    }
                    .font(.system(size: 13))

                    HStack(spacing: 4) {
                        Image(systemName: "clock")
                            .font(.system(size: 10))
                            .accessibilityHidden(true)
                        Text(list.updatedAt.relativeFormatted)
                            .font(.system(size: 12))

                        Spacer()

                        // Shared indicator — cooperative (Supabase) or legacy CKShare
                        if list.isSharedRemotely || list.cloudShareRecordName != nil {
                            Image(systemName: "person.2.fill")
                                .font(.system(size: 11))
                                .foregroundStyle(AppTheme.brand.opacity(0.7))
                                .accessibilityLabel("Shared")
                        }

                        if list.hasSchedule {
                            Image(systemName: list.isRecurring ? "arrow.triangle.2.circlepath" : "bell.badge.fill")
                                .font(.system(size: 11))
                                .foregroundStyle(AppTheme.brand.opacity(0.7))
                                .accessibilityLabel(list.isRecurring ? "Recurring" : "Reminder set")
                        }
                    }
                    .foregroundStyle(.tertiary)
                }

                // Progress ring — unified brand accent (the per-list colour lives
                // in the emoji badge as a secondary accent).
                ProgressRing(progress: progress, color: AppTheme.brand)
                    .frame(width: 40, height: 40)
                    .overlay {
                        if total > 0 {
                            Text("\(checked)")
                                .font(.system(size: 10, weight: .semibold))
                                .foregroundStyle(AppTheme.brand)
                        }
                    }
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, 14)
            .padding(.top, 13)
            .padding(.bottom, hasBudgetBar ? 10 : 13)

            // ── Budget bar (only when budget + estimated total are set) ──
            if let ratio = list.budgetUsageRatio,
               let budget = list.budget,
               let spent = list.estimatedTotal {
                budgetBar(ratio: ratio, spent: spent, budget: budget)
                    .padding(.horizontal, 14)
                    .padding(.bottom, 12)
            }
        }
        .cardStyle(accentColor: accentColor)
    }

    // MARK: Budget Bar

    @ViewBuilder
    private func budgetBar(ratio: Double, spent: Double, budget: Double) -> some View {
        let barColor = Color(hex: list.budgetStatusColor)
        let clampedRatio = ListViewSafety.budgetDisplayRatio(ratio)

        VStack(spacing: 5) {
            HStack {
                HStack(spacing: 3) {
                    Image(systemName: ratio >= 1.0
                          ? "exclamationmark.triangle.fill"
                          : CurrencyFormat.symbolName + ".fill")
                        .font(.system(size: 10, weight: .semibold))
                        .foregroundStyle(barColor)
                    Text("\((spent).asCurrency) of \((budget).asCurrency)")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(barColor)
                }
                .id(currencySetting)
                Spacer()
                Text(ratio >= 1.0 ? "Over budget" : "\(Int((1.0 - clampedRatio) * 100))% left")
                    .font(.system(size: 10))
                    .foregroundStyle(.secondary)
            }

            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule()
                        .fill(barColor.opacity(0.15))
                        .frame(height: 5)
                    Capsule()
                        .fill(barColor)
                        .frame(width: geo.size.width * clampedRatio, height: 5)
                        .animation(.easeInOut(duration: 0.35), value: clampedRatio)
                }
            }
            .frame(height: 5)
        }
    }
}

// MARK: - Preview

#Preview("List Card") {
    VStack(spacing: 12) {
        ListCard(list: ClearList(
            name: "Weekly Groceries",
            emoji: "🛒",
            listType: .grocery,
            accentColorHex: "#34C759"
        ))
        ListCard(list: ClearList(
            name: "Holiday Packing",
            emoji: "🧳",
            listType: .packing,
            accentColorHex: "#007AFF",
            isPinned: true
        ))
        ListCard(list: ClearList(
            name: "Home Supplies",
            emoji: "🏠",
            listType: .general,
            accentColorHex: "#FF9500"
        ))
    }
    .padding()
    .background(Color.secondarySystemBackground)
}
