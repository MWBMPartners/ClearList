//
//  WatchListDetailView.swift
//  ClearlistWatch
//
//  Shows items in a list with large tap targets for quick check-off.
//  Shows WatchCompletionView as a header once every item is checked; the Done
//  section stays so an accidental last tap can be undone.
//

import SwiftUI

struct WatchListDetailView: View {
    let listID: String
    @EnvironmentObject var connectivity: WatchConnectivityManager
    /// Counts own ticks, for the success haptic (S54).
    @State private var ticks = 0

    private var snapshot: WidgetListSnapshot? {
        connectivity.lists.first(where: { $0.id == listID })
    }

    /// Why every row is dimmed: the phone isn't connected yet, or the list is view-only. Nil when taps work.
    static func unavailableNote(ready: Bool, allowsChanges: Bool) -> String? {
        if !allowsChanges { return "View only." }
        if !ready { return "Waiting for your iPhone." }
        return nil
    }

    var body: some View {
        Group {
            if let snap = snapshot {
                let look = WatchLook(styleRaw: connectivity.appStyleRaw, listHex: snap.accentColorHex)
                let unchecked = snap.items.filter { !$0.isChecked }
                let checked = snap.items.filter { $0.isChecked }
                let ready = connectivity.isReadyForChanges

                List {
                    // Rows that can't be tapped say why, rather than only dimming.
                    if let reason = Self.unavailableNote(ready: ready, allowsChanges: snap.allowsChanges) {
                        Section {
                            Text(reason)
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                                .accessibilityIdentifier("watch-list-unavailable")
                        }
                    }

                    // "Tick Next" (W35): the first item the rules let this person tick. The one double-tap control.
                    if let next = WatchTick.next(in: snap) {
                        Button { tick(next, in: snap) } label: {
                            HStack(spacing: 8) {
                                Image(systemName: "checkmark.circle").foregroundStyle(look.accent)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(WatchCopy.tickNext).font(look.font(12, weight: .semibold)).foregroundStyle(look.secondaryText)
                                    Text(next.name).font(look.font(look.rowSize, weight: .semibold)).foregroundStyle(look.text).lineLimit(2)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                        .disabled(!ready)
                        .handGestureShortcut(.primaryAction)
                        .watchRow(look)
                        .accessibilityIdentifier("watch-tick-next")
                    }

                    // Completion or progress header
                    if unchecked.isEmpty && !snap.items.isEmpty {
                        Section {
                            WatchCompletionView(listName: snap.name, emoji: snap.emoji)
                                .frame(maxWidth: .infinity)
                                .listRowBackground(Color.clear)
                        }
                    } else if !snap.items.isEmpty {
                        Section {
                            HStack {
                                Text("\(checked.count) of \(snap.items.count)")
                                    .font(look.countFont(12))
                                    .foregroundStyle(look.secondaryText)
                                Spacer()
                                ProgressView(
                                    value: Double(checked.count),
                                    total: Double(snap.items.count)
                                )
                                .tint(look.accent)
                                .frame(width: 60)
                            }
                        }
                    }

                    // Unchecked items
                    if !unchecked.isEmpty {
                        Section(look.label("To Get")) {
                            ForEach(unchecked) { item in
                                row(item, in: snap, look: look, ready: ready)
                            }
                        }
                    }

                    // Checked items
                    if !checked.isEmpty {
                        Section(look.label("Collected (\(checked.count))")) {
                            ForEach(checked) { item in
                                row(item, in: snap, look: look, ready: ready)
                            }
                        }
                    }

                    if connectivity.waitingCount > 0 {
                        Text(WatchCopy.waitingToSend(connectivity.waitingCount))
                            .font(.footnote).foregroundStyle(.secondary)
                            .accessibilityIdentifier("watch-waiting-to-send")
                    }
                }
                .toolbar {
                    ToolbarItemGroup(placement: .bottomBar) {
                        if !snap.items.isEmpty && snap.allowsChanges {
                            NavigationLink(value: WatchRoute.shopping(snap.id)) { Image(systemName: "cart") }
                                .accessibilityLabel(WatchCopy.shop)
                        }
                        if WatchTick.canAdd(snap) { WatchAddItemView(listID: snap.id) }
                    }
                }
                .sensoryFeedback(.success, trigger: ticks)
                .sensoryFeedback(.error, trigger: connectivity.rejections)
            } else {
                Text("List not found")
                    .foregroundStyle(.secondary)
            }
        }
        .navigationTitle(snapshot?.name ?? "List")
    }

    private func row(_ item: WidgetItemSnapshot, in snap: WidgetListSnapshot, look: WatchLook, ready: Bool) -> some View {
        WatchItemRow(item: item, look: look, onToggle: { tick(item, in: snap) })
            .disabled(!ready || !snap.allowsChanges || !WatchTick.isOffered(item))
            .watchRow(look)
    }

    private func tick(_ item: WidgetItemSnapshot, in snap: WidgetListSnapshot) {
        ticks += 1
        connectivity.toggleItem(listID: snap.id, itemID: item.id, currentlyChecked: item.isChecked)
    }
}

// MARK: - Item Row

struct WatchItemRow: View {
    let item: WidgetItemSnapshot
    let look: WatchLook
    let onToggle: () -> Void

    var body: some View {
        Button(action: onToggle) {
            HStack(spacing: 8) {
                WatchMarker(look: look, item: item)

                Text(item.emoji)
                    .font(.system(size: 14))
                    .accessibilityHidden(true)

                VStack(alignment: .leading, spacing: 1) {
                    Text(item.name)
                        .font(look.font(look.rowSize - 3, weight: .medium))
                        .lineLimit(2)
                        .strikethrough(item.isChecked)
                        .foregroundStyle(item.isChecked ? look.tickedText : look.text)

                    if !item.quantityText.isEmpty {
                        Text(item.quantityText)
                            .font(.caption2)
                            .foregroundStyle(look.secondaryText)
                    }
                }

                Spacer()
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(item.quantityText.isEmpty ? item.name : "\(item.name), \(item.quantityText)")
        .accessibilityValue(item.isChecked ? "Collected" : item.isPending == true ? "Waiting for approval" : "To get")
        .accessibilityHint(item.isChecked ? "Double-tap to put it back." : "Double-tap to collect it.")
        .accessibilityAddTraits(.isButton)
    }
}
