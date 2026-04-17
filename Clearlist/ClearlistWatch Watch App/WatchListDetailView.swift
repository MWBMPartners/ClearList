//
//  WatchListDetailView.swift
//  ClearlistWatch
//
//  Shows items in a list with large tap targets for quick check-off.
//  Navigates to WatchCompletionView when all items are checked.
//

import SwiftUI

struct WatchListDetailView: View {
    let listID: String
    @EnvironmentObject var connectivity: WatchConnectivityManager

    private var snapshot: WidgetListSnapshot? {
        connectivity.lists.first(where: { $0.id == listID })
    }

    var body: some View {
        Group {
            if let snap = snapshot {
                let unchecked = snap.items.filter { !$0.isChecked }
                let checked = snap.items.filter { $0.isChecked }

                if unchecked.isEmpty && !snap.items.isEmpty {
                    WatchCompletionView(listName: snap.name, emoji: snap.emoji)
                } else {
                    List {
                        // Progress header
                        if !snap.items.isEmpty {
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
                                }
                            }
                        }

                        // Checked items
                        if !checked.isEmpty {
                            Section("Done (\(checked.count))") {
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
                                }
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

    @State private var hapticTrigger = false

    var body: some View {
        if #available(watchOS 10.0, *) {
            rowButton
                .sensoryFeedback(.success, trigger: hapticTrigger)
        } else {
            rowButton
        }
    }

    @ViewBuilder
    private var rowButton: some View {
        Button(action: {
            hapticTrigger.toggle()
            onToggle()
        }) {
            HStack(spacing: 8) {
                Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(item.isChecked ? .green : Color(hex: accentHex))
                    .font(.system(size: 18))

                Text(item.emoji)
                    .font(.system(size: 14))

                VStack(alignment: .leading, spacing: 1) {
                    Text(item.name)
                        .font(.system(size: 14, weight: .medium))
                        .lineLimit(1)
                        .strikethrough(item.isChecked)
                        .foregroundStyle(item.isChecked ? .secondary : .primary)

                    if !item.quantityText.isEmpty {
                        Text(item.quantityText)
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer()
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
