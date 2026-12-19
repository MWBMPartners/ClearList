//
//  WatchChoresView.swift
//  ClearlistWatch
//
//  My Chores (docs/widgets/DESIGN.md §8.5, S56, W35): a child's chores on lists where ticks wait for approval. A
//  two-segment ring (ticked, then waiting at 40 %) with "n chores left", then the rows. A tick queues a `toggle`; the
//  phone's rules make it pending, and the clock shows straight away (`WatchToggle`). Double-tap ticks the top chore.
//

import SwiftUI

struct WatchChoresView: View {
    @EnvironmentObject var connectivity: WatchConnectivityManager
    @State private var ticks = 0

    private var look: WatchLook { WatchLook(styleRaw: connectivity.appStyleRaw) }
    private var model: ChoresModel { ChoresModel.make(lists: connectivity.lists, mode: .myChores, now: .now) }

    var body: some View {
        let model = model
        let top = model.mine.first { WatchTick.isOffered($0.item) && $0.list.allowsChanges }
        List {
            if model.pane == .noChores {
                Text(WatchCopy.noChores).font(look.font(look.rowSize)).foregroundStyle(look.secondaryText)
                    .listRowBackground(Color.clear)
            } else {
                header(model).listRowBackground(Color.clear)
                ForEach(model.mine, id: \.key) { row in
                    let isTop = row.key == top?.key
                    Group {
                        if isTop { choreRow(row).handGestureShortcut(.primaryAction) } else { choreRow(row) }
                    }
                    .watchRow(look)
                }
            }
        }
        .navigationTitle(look.label(WatchCopy.myChores))
        .sensoryFeedback(.success, trigger: ticks)
        .sensoryFeedback(.error, trigger: connectivity.rejections)
    }

    private func header(_ model: ChoresModel) -> some View {
        HStack(spacing: 10) {
            WatchTwoSegmentRing(look: look, done: model.done, waiting: model.waiting, total: model.total)
            Text(WatchCopy.choresLeft(model.left)).font(look.countFont(15)).foregroundStyle(look.text)
        }
    }

    private func choreRow(_ row: WidgetListedItem) -> some View {
        Button {
            ticks += 1
            connectivity.toggleItem(listID: row.list.id, itemID: row.item.id, currentlyChecked: row.item.isChecked)
        } label: {
            HStack(spacing: 8) {
                WatchMarker(look: look, item: row.item)
                Text(row.item.emoji).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 1) {
                    Text(row.item.name).font(look.font(look.rowSize)).foregroundStyle(look.text).lineLimit(2)
                    Text(row.list.name).font(look.font(12)).foregroundStyle(look.secondaryText).lineLimit(1)
                }
                Spacer(minLength: 0)
            }
        }
        .buttonStyle(.plain)
        .disabled(!WatchTick.isOffered(row.item) || !row.list.allowsChanges || !connectivity.isReadyForChanges)
        .accessibilityLabel(row.item.name)
        .accessibilityValue(row.item.isPending == true ? "Waiting for approval" : "To do")
    }
}

/// The chores ring: ticked, then waiting for approval at 40 % opacity.
struct WatchTwoSegmentRing: View {
    let look: WatchLook
    let done: Int, waiting: Int, total: Int
    var diameter: CGFloat = 36

    var body: some View {
        let t = Double(max(total, 1))
        let first = Double(done) / t
        let second = Double(waiting) / t
        ZStack {
            Circle().stroke(look.track, lineWidth: 4)
            Circle().trim(from: first, to: min(first + second, 1)).stroke(look.accent.opacity(0.4), lineWidth: 4)
                .rotationEffect(.degrees(-90))
            Circle().trim(from: 0, to: first).stroke(look.accent, style: StrokeStyle(lineWidth: 4, lineCap: .round))
                .rotationEffect(.degrees(-90))
        }
        .frame(width: diameter, height: diameter)
        .accessibilityHidden(true)
    }
}
