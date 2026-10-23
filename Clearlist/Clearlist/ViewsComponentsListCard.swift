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

// MARK: - Home List Row

/// One list on the Lists screen, drawn the current style's way: Native a
/// grouped row with an emoji tile, Ledger a ruled entry with a large count,
/// Tint a card washed in the list's colour, Soft a row with a progress bar (or
/// a pinned card), Compact a dense row with a colour square.
struct HomeListRow: View {
    let list: ClearList
    /// Open items given to the user (see `ListAssignments.openItemsForMe`).
    var yoursCount: Int = 0
    /// Soft draws pinned lists as cards in a grid.
    var asCard = false
    /// Compact marks the list the quick-add field adds to.
    var isHighlighted = false
    /// Soft rows inside a grouped card draw their own divider.
    var showsDivider = false
    /// The list is open beside Lists (a wide layout). Rows show it through
    /// their row background (see HomeRowChrome); Soft's cards and Compact's
    /// quick-add highlight need to know here.
    var isSelected = false

    var body: some View {
        // Counts walk every item, so derive them once per render.
        let theme = Theme.current
        let colors = theme.listColors(list.accentColorHex)
        let summary = Summary(list: list, total: list.totalCount, checked: list.checkedCount, yours: yoursCount)

        switch theme.style {
        case .native: native(theme, summary)
        case .ledger: ledger(theme, summary)
        case .tint: tint(theme, colors, summary)
        case .soft:
            if asCard { softCard(theme, summary) } else { soft(theme, colors, summary) }
        case .compact: compact(theme, summary)
        }
    }

    // MARK: Styles

    private func native(_ theme: Theme, _ summary: Summary) -> some View {
        HStack(spacing: 12) {
            ListMarker(list: list, size: 30)
            Text(list.name)
                .font(.app(size: 17))
                .foregroundStyle(theme.text)
                .lineLimit(1)
            Spacer(minLength: 8)
            if summary.yours > 0 {
                Text("\(summary.yours) yours")
                    .font(.app(size: 13, weight: .semibold))
                    .foregroundStyle(theme.accent)
            }
            HStack(spacing: 6) {
                ListAccessMarks(list: list, size: 14)
                Text("\(summary.remaining)").font(.app(size: 17)).monospacedDigit()
            }
            .foregroundStyle(theme.textSecondary)
            Image(systemName: "chevron.right")
                .font(.app(size: 14, weight: .semibold))
                .foregroundStyle(theme.textTertiary.opacity(0.7))
                .accessibilityHidden(true)
        }
        .frame(minHeight: 56)
        .contentShape(Rectangle())
    }

    private func ledger(_ theme: Theme, _ summary: Summary) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(list.name)
                    .font(.app(size: 19, weight: .medium))
                    .foregroundStyle(theme.text)
                    .lineLimit(1)
                Text(summary.ledgerLine)
                    .font(.app(size: 13))
                    .foregroundStyle(theme.textSecondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            ListAccessMarks(list: list, size: 14)
                .foregroundStyle(theme.textSecondary)
            Text("\(summary.remaining)")
                .font(.appNumber(size: 19))
                .foregroundStyle(summary.remaining == 0 ? theme.textTertiary : theme.text)
        }
        .padding(.vertical, 14)
        .contentShape(Rectangle())
    }

    private func tint(_ theme: Theme, _ colors: ListColors, _ summary: Summary) -> some View {
        HStack(spacing: 14) {
            ListMarker(list: list, size: 40)
            VStack(alignment: .leading, spacing: 1) {
                Text(list.name)
                    .font(.app(size: 17, weight: .semibold))
                    .foregroundStyle(theme.text)
                    .lineLimit(1)
                Text(summary.tintLine)
                    .font(.app(size: 13))
                    .foregroundStyle(colors.ink)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            ListAccessMarks(list: list, size: 14)
                .foregroundStyle(colors.ink)
            if list.isPinned {
                Image(systemName: "pin.fill")
                    .font(.app(size: 14))
                    .foregroundStyle(colors.tile)
                    .accessibilityLabel("Pinned")
            }
        }
        .padding(.vertical, 14)
        .padding(.horizontal, 16)
        .background(colors.wash, in: RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous))
        .contentShape(Rectangle())
    }

    private func soft(_ theme: Theme, _ colors: ListColors, _ summary: Summary) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                ListMarker(list: list)
                Text(list.name)
                    .font(.app(size: 17, weight: .semibold))
                    .foregroundStyle(theme.text)
                    .lineLimit(1)
                Spacer(minLength: 8)
                ListAccessMarks(list: list, size: 13)
                    .foregroundStyle(theme.textSecondary)
                Text(summary.total == 0 ? "Empty" : "\(summary.checked)/\(summary.total)")
                    .font(.app(size: 14))
                    .foregroundStyle(theme.textSecondary)
                    .monospacedDigit()
            }
            if summary.total > 0 {
                StyleProgressBar(progress: summary.progress, color: colors.base, height: 4)
                    .padding(.leading, 20)
            }
        }
        .padding(.vertical, 16)
        .padding(.horizontal, 18)
        .overlay(alignment: .bottom) {
            if showsDivider { Rectangle().fill(theme.separator).frame(height: 1).padding(.horizontal, 18) }
        }
        .contentShape(Rectangle())
    }

    private func softCard(_ theme: Theme, _ summary: Summary) -> some View {
        VStack(alignment: .leading, spacing: 22) {
            HStack(alignment: .top) {
                ListMarker(list: list)
                Spacer(minLength: 4)
                ListAccessMarks(list: list, size: 13)
                    .foregroundStyle(theme.textSecondary)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(list.name)
                    .font(.app(size: 17, weight: .semibold))
                    .foregroundStyle(theme.text)
                    .lineLimit(1)
                Text(summary.softLine)
                    .font(.app(size: 13))
                    .foregroundStyle(theme.textSecondary)
                    .lineLimit(1)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(isSelected ? theme.openRowFill : theme.surface,
                    in: RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous))
        .contentShape(Rectangle())
    }

    private func compact(_ theme: Theme, _ summary: Summary) -> some View {
        HStack(spacing: 12) {
            ListMarker(list: list)
            Text(list.name)
                .font(.app(size: 15, weight: .semibold))
                .foregroundStyle(theme.text)
                .lineLimit(1)
            Spacer(minLength: 8)
            if summary.yours > 0 {
                Text("\(summary.yours) yours")
                    .font(.appNumber(size: 12))
                    .foregroundStyle(theme.accent)
            }
            ListAccessMarks(list: list, size: 13)
                .foregroundStyle(theme.textTertiary)
            Text(summary.remaining == 0 ? "—" : "\(summary.remaining)")
                .font(.appNumber(size: 13))
                .foregroundStyle(summary.remaining == 0 ? theme.textTertiary : theme.textSecondary)
                .frame(minWidth: 28, alignment: .trailing)
                .accessibilityLabel("\(summary.remaining) to get")
        }
        .padding(.horizontal, 12)
        .frame(height: 48)
        // The open list's amber (from the row background) wins over the quick-add grey.
        .background(isHighlighted && !isSelected ? theme.field : .clear,
                    in: RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous))
        .contentShape(Rectangle())
    }
}

// MARK: - Summary

/// The counts and phrases a list row shows.
private struct Summary {
    let list: ClearList
    let total: Int
    let checked: Int
    let yours: Int

    var remaining: Int { max(0, total - checked) }
    var progress: Double { total > 0 ? Double(checked) / Double(total) : 0 }
    /// Shared with people (a list synced only for the owner's AI isn't).
    var isShared: Bool { list.isSharedWithPeople || list.cloudShareRecordName != nil }

    /// "to get", "to do" or "left", by what the list is for.
    private var verb: String {
        switch list.listType {
        case .todo: return "to do"
        case .general: return "left"
        default: return "to get"
        }
    }

    /// The first other member's name on a shared list, if known.
    private var otherMember: String? {
        let me = (SupabaseManager.shared.currentUserId ?? "").lowercased()
        return SharedListSyncEngine.shared.membersByList[list.id]?
            .first { $0.userId.lowercased() != me }?.displayName
    }

    private var yoursSuffix: String { yours > 0 ? " · \(yours) yours" : "" }

    /// "Shared · 51 min. ago"
    var ledgerLine: String {
        (isShared ? "Shared · " : "") + list.updatedAt.relativeFormatted + yoursSuffix
    }

    /// "1 to get · with Aleesha", "Nothing yet"
    var tintLine: String {
        guard total > 0 else { return "Nothing yet" }
        guard remaining > 0 else { return "All done" }
        let who = isShared ? (otherMember.map { " · with \($0)" } ?? " · shared") : ""
        return "\(remaining) \(verb)\(who)\(yoursSuffix)"
    }

    /// "1 item · shared", "Empty"
    var softLine: String {
        guard total > 0 else { return "Empty" }
        guard remaining > 0 else { return "All done" }
        return "\(remaining) \(remaining == 1 ? "item" : "items")\(isShared ? " · shared" : "")\(yoursSuffix)"
    }
}
