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
                let unchecked = snap.items.filter { !$0.isChecked }
                let checked = snap.items.filter { $0.isChecked }

                List {
                    // Rows that can't be tapped say why, rather than only dimming.
                    if let reason = Self.unavailableNote(ready: connectivity.isReadyForChanges, allowsChanges: snap.allowsChanges) {
                        Section {
                            Text(reason)
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                                .accessibilityIdentifier("watch-list-unavailable")
                        }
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
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                Spacer()
                                ProgressView(
                                    value: Double(checked.count),
                                    total: Double(snap.items.count)
                                )
                                .tint(Color(hex: snap.accentColorHex))
                                .frame(width: 60)
                            }
                        }
                    }

                    // Unchecked items
                    if !unchecked.isEmpty {
                        Section("To Get") {
                            ForEach(unchecked) { item in
                                WatchItemRow(
                                    item: item,
                                    accentHex: snap.accentColorHex,
                                    onToggle: {
                                        connectivity.toggleItem(
                                            listID: snap.id,
                                            itemID: item.id,
                                            currentlyChecked: item.isChecked
                                        )
                                    }
                                )
                                .disabled(!connectivity.isReadyForChanges || !snap.allowsChanges)
                            }
                        }
                    }

                    // Checked items
                    if !checked.isEmpty {
                        Section("Collected (\(checked.count))") {
                            ForEach(checked) { item in
                                WatchItemRow(
                                    item: item,
                                    accentHex: snap.accentColorHex,
                                    onToggle: {
                                        connectivity.toggleItem(
                                            listID: snap.id,
                                            itemID: item.id,
                                            currentlyChecked: item.isChecked
                                        )
                                    }
                                )
                                .disabled(!connectivity.isReadyForChanges || !snap.allowsChanges)
                            }
                        }
                    }
                }
            } else {
                Text("List not found")
                    .foregroundStyle(.secondary)
            }
        }
        .navigationTitle(snapshot?.name ?? "List")
    }
}

// MARK: - Item Row

struct WatchItemRow: View {
    let item: WidgetItemSnapshot
    let accentHex: String
    let onToggle: () -> Void

    var body: some View {
        Button(action: onToggle) {
            HStack(spacing: 8) {
                Image(systemName: item.isChecked ? "checkmark.circle.fill" : item.isPending == true ? "clock" : "circle")
                    .foregroundStyle(item.isChecked ? .green : Color(hex: accentHex))
                    .font(.system(size: 18))
                    .accessibilityHidden(true)

                Text(item.emoji)
                    .font(.system(size: 14))
                    .accessibilityHidden(true)

                VStack(alignment: .leading, spacing: 1) {
                    Text(item.name)
                        .font(.footnote.weight(.medium))
                        .lineLimit(2)
                        .strikethrough(item.isChecked)
                        .foregroundStyle(item.isChecked ? .secondary : .primary)

                    if !item.quantityText.isEmpty {
                        Text(item.quantityText)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer()
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(item.isPending == true)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(item.quantityText.isEmpty ? item.name : "\(item.name), \(item.quantityText)")
        .accessibilityValue(item.isChecked ? "Collected" : item.isPending == true ? "Waiting for approval" : "To get")
        .accessibilityHint(item.isChecked ? "Double-tap to put it back." : "Double-tap to collect it.")
        .accessibilityAddTraits(.isButton)
    }
}
