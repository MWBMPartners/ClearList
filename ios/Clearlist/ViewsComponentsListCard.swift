//
//  ListCard.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftData
import SwiftUI

// MARK: - Home List Row

/// One list on the Lists screen, drawn the current style's way: Native a
/// grouped row with an emoji tile, Ledger a ruled entry with a large count,
/// Tint a card washed in the list's colour, Soft a row with a progress bar (or
/// a pinned card), Compact a dense row with a colour square.
struct HomeListRow: View {
    let list: ClearList
    /// The user, to count the open items given to them (see `ListAssignments.openItemsForMe`); nil counts none. The row
    /// does the counting, so it's done again when this list changes and not each time the screen around it is drawn.
    var me: ListAssignments.Me?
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
    @Environment(\.modelContext) private var modelContext

    var body: some View {
        // A list sync or iCloud deleted can reach its row for a frame before Lists drops it; a saved deletion leaves
        // it unreadable (see ListMarker), so the row draws nothing.
        if ListViewSafety.isAvailable(list, in: modelContext) { row }
    }

    @ViewBuilder private var row: some View {
        // Counts walk every item, so derive them once per render, from one read of the items (reading them is the slow part).
        let theme = Theme.current
        let colors = theme.listColors(list.accentColorHex)
        let items = list.items
        let yours = me.map { ListAssignments.openItemsForMe(on: list, items: items, myUserID: $0.userID, myHouseholdName: $0.householdName) }
        let summary = Summary(list: list, total: items.count { !$0.isCrossedOut }, checked: items.count { $0.isChecked }, yours: yours ?? 0)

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
            HStack(spacing: 4) {
                Text(list.name)
                    .appFont(size: 17)
                    .foregroundStyle(theme.text)
                    .lineLimit(2)
                PrivateListMark(list: list)
            }
            Spacer(minLength: 8)
            if summary.yours > 0 {
                Text("\(summary.yours) yours")
                    .appFont(size: 13, weight: .semibold)
                    .foregroundStyle(theme.accent)
            }
            HStack(spacing: 6) {
                if summary.isShared {
                    Image(systemName: "person.2").appFont(size: 14).accessibilityLabel("Shared")
                }
                Text("\(summary.remaining)").appFont(size: 17).monospacedDigit()
            }
            .foregroundStyle(theme.textSecondary)
            Image(systemName: "chevron.right")
                .appFont(size: 14, weight: .semibold)
                .foregroundStyle(theme.textTertiary.opacity(0.7))
                .accessibilityHidden(true)
        }
        .frame(minHeight: 56)
        .contentShape(Rectangle())
    }

    private func ledger(_ theme: Theme, _ summary: Summary) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 4) {
                    Text(list.name)
                        .appFont(size: 19, weight: .medium)
                        .foregroundStyle(theme.text)
                        .lineLimit(2)
                    PrivateListMark(list: list)
                }
                Text(summary.ledgerLine)
                    .appFont(size: 13)
                    .foregroundStyle(theme.textSecondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            Text("\(summary.remaining)")
                .appNumberFont(size: 19)
                .foregroundStyle(summary.remaining == 0 ? theme.textTertiary : theme.text)
        }
        .padding(.vertical, 14)
        .contentShape(Rectangle())
    }

    private func tint(_ theme: Theme, _ colors: ListColors, _ summary: Summary) -> some View {
        HStack(spacing: 14) {
            ListMarker(list: list, size: 40)
            VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: 4) {
                    Text(list.name)
                        .appFont(size: 17, weight: .semibold)
                        .foregroundStyle(theme.text)
                        .lineLimit(2)
                    PrivateListMark(list: list)
                }
                ListPeople(of: list.id) { people in
                    Text(summary.tintLine(with: people))
                        .appFont(size: 13)
                        .foregroundStyle(colors.ink)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 8)
            if list.isPinned {
                Image(systemName: "pin.fill")
                    .appFont(size: 14)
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
                HStack(spacing: 4) {
                    Text(list.name)
                        .appFont(size: 17, weight: .semibold)
                        .foregroundStyle(theme.text)
                        .lineLimit(2)
                    PrivateListMark(list: list)
                }
                Spacer(minLength: 8)
                Text(summary.total == 0 ? "Empty" : "\(summary.checked)/\(summary.total)")
                    .appFont(size: 14)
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
            ListMarker(list: list)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 4) {
                    Text(list.name)
                        .appFont(size: 17, weight: .semibold)
                        .foregroundStyle(theme.text)
                        .lineLimit(2)
                    PrivateListMark(list: list)
                }
                Text(summary.softLine)
                    .appFont(size: 13)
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
            HStack(spacing: 4) {
                Text(list.name)
                    .appFont(size: 15, weight: .semibold)
                    .foregroundStyle(theme.text)
                    .lineLimit(2)
                PrivateListMark(list: list)
            }
            Spacer(minLength: 8)
            if summary.yours > 0 {
                Text("\(summary.yours) yours")
                    .appNumberFont(size: 12)
                    .foregroundStyle(theme.accent)
            }
            if summary.isShared {
                Image(systemName: "person.2")
                    .appFont(size: 13)
                    .foregroundStyle(theme.textTertiary)
                    .accessibilityLabel("Shared")
            }
            Text(summary.remaining == 0 ? "—" : "\(summary.remaining)")
                .appNumberFont(size: 13)
                .foregroundStyle(summary.remaining == 0 ? theme.textTertiary : theme.textSecondary)
                .frame(minWidth: 28, alignment: .trailing)
                .accessibilityLabel("\(summary.remaining) to get")
        }
        .padding(.horizontal, 12)
        .frame(minHeight: 48)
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
    var isShared: Bool { list.isSharedRemotely || list.cloudShareRecordName != nil }

    /// "to get", "to do" or "left", by what the list is for.
    private var verb: String {
        switch list.listType {
        case .todo: return "to do"
        case .general: return "left"
        default: return "to get"
        }
    }

    private var yoursSuffix: String { yours > 0 ? " · \(yours) yours" : "" }

    /// "Shared · 51 min. ago"
    var ledgerLine: String {
        (isShared ? "Shared · " : "") + list.updatedAt.relativeFormatted + yoursSuffix
    }

    /// "1 to get · with Aleesha" (the first other person on a shared list, once known), "Nothing yet"
    func tintLine(with people: [ListShareMember]) -> String {
        guard total > 0 else { return "Nothing yet" }
        guard remaining > 0 else { return "All done" }
        let me = (SupabaseManager.shared.currentUserId ?? "").lowercased()
        let other = people.first { $0.userId.lowercased() != me }?.displayName
        let who = isShared ? (other.map { " · with \($0)" } ?? " · shared") : ""
        return "\(remaining) \(verb)\(who)\(yoursSuffix)"
    }

    /// "1 item · shared", "Empty"
    var softLine: String {
        guard total > 0 else { return "Empty" }
        guard remaining > 0 else { return "All done" }
        return "\(remaining) \(remaining == 1 ? "item" : "items")\(isShared ? " · shared" : "")\(yoursSuffix)"
    }
}
