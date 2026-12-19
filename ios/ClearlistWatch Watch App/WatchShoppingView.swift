//
//  WatchShoppingView.swift
//  ClearlistWatch
//
//  Shopping mode (docs/widgets/DESIGN.md §8.4, S54): the next item big, a 64 pt tick button (the screen's double-tap
//  control), Skip, and the rest below. Haptics: success on your own tick and on the list becoming done, a selection
//  tick when someone else ticks, an error when the phone refuses one.
//

import SwiftUI

struct WatchShoppingView: View {
    let listID: String
    @EnvironmentObject var connectivity: WatchConnectivityManager
    @State private var skipped: Set<String> = []
    @State private var ownTicks: Set<String> = []
    @State private var ownTickCount = 0
    @State private var remoteTickCount = 0
    @State private var seenToGet: Set<String>?

    private var list: WidgetListSnapshot? { connectivity.lists.first { $0.id == listID } }

    var body: some View {
        if let list {
            let look = WatchLook(styleRaw: connectivity.appStyleRaw, listHex: list.accentColorHex)
            let model = WatchShoppingModel(list)
            let current = model.current(skipping: skipped)
            content(list: list, look: look, model: model, current: current)
                .navigationTitle(list.name)
                .sensoryFeedback(.success, trigger: ownTickCount)
                .sensoryFeedback(.success, trigger: model.isDone) { old, new in !old && new }
                .sensoryFeedback(.selection, trigger: remoteTickCount)
                .sensoryFeedback(.error, trigger: connectivity.rejections)
                .onChange(of: Set(model.toGet.map(\.id))) { _, now in noteContext(now) }
                .onAppear { seenToGet = Set(model.toGet.map(\.id)) }
        } else {
            Text("List not found").foregroundStyle(.secondary)
        }
    }

    @ViewBuilder
    private func content(list: WidgetListSnapshot, look: WatchLook, model: WatchShoppingModel,
                         current: WidgetItemSnapshot?) -> some View {
        List {
            if model.isDone {
                WatchCompletionView(listName: list.name, emoji: list.emoji)
                    .frame(maxWidth: .infinity).listRowBackground(Color.clear)
            } else if let current {
                VStack(spacing: 6) {
                    HStack(spacing: 8) {
                        WatchRing(look: look, progress: model.progress, text: "\(model.left)", diameter: 48)
                        Text(WatchCopy.left(model.left)).font(look.countFont(15)).foregroundStyle(look.text)
                    }
                    Text(current.emoji).font(.system(size: 40)).accessibilityHidden(true)
                    Text(current.name).font(look.font(20, weight: .semibold)).foregroundStyle(look.text)
                        .multilineTextAlignment(.center).lineLimit(2)
                    if !current.quantityText.isEmpty {
                        Text(current.quantityText).font(look.font(13)).foregroundStyle(look.secondaryText)
                    }
                    tickButton(current, list: list, look: look)
                    if model.toGet.count > 1 {
                        Button(WatchCopy.skip) { skipped.insert(current.id) }
                            .font(look.font(13)).foregroundStyle(look.secondaryText).buttonStyle(.plain)
                    }
                }
                .frame(maxWidth: .infinity).listRowBackground(Color.clear)
            }
            let rest = model.rest(after: model.isDone ? nil : current)
            ForEach(rest) { item in
                HStack(spacing: 8) {
                    WatchMarker(look: look, item: item)
                    Text(item.emoji).accessibilityHidden(true)
                    Text(item.name).font(look.font(look.rowSize)).foregroundStyle(item.isPending == true ? look.secondaryText : look.text)
                        .lineLimit(2)
                }
                .watchRow(look)
            }
        }
    }

    private func tickButton(_ item: WidgetItemSnapshot, list: WidgetListSnapshot, look: WatchLook) -> some View {
        Button {
            ownTicks.insert(item.id)
            ownTickCount += 1
            connectivity.toggleItem(listID: list.id, itemID: item.id, currentlyChecked: false)
        } label: {
            Image(systemName: "checkmark").font(.system(size: 26, weight: .bold)).foregroundStyle(look.onAccent)
                .frame(width: 64, height: 64).background(look.accent, in: Circle())
        }
        .buttonStyle(.plain)
        .disabled(!connectivity.isReadyForChanges || !list.allowsChanges)
        .handGestureShortcut(.primaryAction)
        .accessibilityLabel("Tick \(item.name)")
    }

    /// A new context arrived with this to-get set: an item that left it and wasn't this Watch's own tick is someone else's.
    private func noteContext(_ now: Set<String>) {
        defer { seenToGet = now }
        guard let before = seenToGet else { return }
        if WatchShoppingModel.someoneElseTicked(before: before, after: now, own: ownTicks) { remoteTickCount += 1 }
    }
}
