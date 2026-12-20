//
//  WatchApprovalsView.swift
//  ClearlistWatch
//
//  Ticks to Approve (docs/widgets/DESIGN.md §8.5, W33, W35): for an admin of a shared list with the approval rule, the
//  ticks other people made. Approve and Reject go to the phone; the row leaves at once, and comes back with an alert
//  if the phone refuses. Double-tap approves the top row.
//

import SwiftUI

struct WatchApprovalsView: View {
    @EnvironmentObject var connectivity: WatchConnectivityManager

    private var look: WatchLook { WatchLook(styleRaw: connectivity.appStyleRaw) }
    private var rows: [WidgetListedItem] {
        ChoresModel.make(lists: connectivity.lists, mode: .toApprove, now: .now).approvals
    }

    var body: some View {
        let rows = rows
        List {
            if rows.isEmpty {
                Text(WatchCopy.nothingToApprove).font(look.font(look.rowSize)).foregroundStyle(look.secondaryText)
                    .listRowBackground(Color.clear)
            } else {
                Text(WatchCopy.ticksToApprove(rows.count)).font(look.countFont(15)).foregroundStyle(look.text)
                    .listRowBackground(Color.clear)
                ForEach(Array(rows.enumerated()), id: \.element.item.id) { index, row in
                    WatchApprovalRow(look: look, row: row, isTop: index == 0)
                        .watchRow(look)
                }
            }
        }
        .navigationTitle(look.label(WatchCopy.approve))
        .sensoryFeedback(.error, trigger: connectivity.rejections)
    }
}

struct WatchApprovalRow: View {
    let look: WatchLook
    let row: WidgetListedItem
    let isTop: Bool
    @EnvironmentObject var connectivity: WatchConnectivityManager
    @State private var sent = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Text(row.item.emoji).accessibilityHidden(true)
                Text(row.item.name).font(look.font(look.rowSize, weight: .semibold)).foregroundStyle(look.text).lineLimit(2)
            }
            Text(caption).font(look.font(12)).foregroundStyle(look.secondaryText).lineLimit(1)
            HStack(spacing: 12) {
                Button { send("reject") } label: { Image(systemName: "xmark.circle").font(.system(size: 24)) }
                    .accessibilityLabel("\(WatchCopy.reject) \(row.item.name)")
                    .foregroundStyle(look.secondaryText)
                    .frame(minWidth: 44, minHeight: 44)
                if isTop {
                    approve.handGestureShortcut(.primaryAction)
                } else {
                    approve
                }
            }
            .buttonStyle(.plain)
        }
        .sensoryFeedback(.success, trigger: sent)
    }

    private var approve: some View {
        Button { send("confirm") } label: { Image(systemName: "checkmark.circle.fill").font(.system(size: 24)) }
            .accessibilityLabel("\(WatchCopy.approve) \(row.item.name)")
            .foregroundStyle(look.accent)
            .frame(minWidth: 44, minHeight: 44)
    }

    /// "by Sam · Chores": who ticked it, and the list.
    private var caption: String {
        let who = ListWidgetModel.firstWord(row.item.pendingBy).map { WatchCopy.by($0) }
        return [who, row.list.name].compactMap { $0 }.joined(separator: " · ")
    }

    private func send(_ action: String) {
        sent += 1
        connectivity.review(listID: row.list.id, itemIDs: [row.item.id], action: action)
    }
}
