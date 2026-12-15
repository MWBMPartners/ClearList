//
//  ViewsOptimiseDaySheet.swift
//  Clearlist
//
//  "Optimise Day" (holiday plan M9a, docs/plans/designs/M9a-now-next-map-optimise.md §4.6): a sheet from the Day
//  screen's toolbar. It checks travel times (cache, the `places` function, straight-line estimates), shows the day in
//  the quickest order with the time it saves, and applies it on "Use This Order". The Day screen shows the undo toast.
//    optimise-sheet, optimise-close, optimise-loading, optimise-saving, optimise-row-<uuid>, optimise-moved-<uuid>,
//    optimise-apply, optimise-cancel, optimise-already, optimise-done, optimise-rules, optimise-estimates,
//    optimise-changed
//

import SwiftData
import SwiftUI

struct OptimiseDaySheet: View {
    let stop: ClearList
    let lists: [ClearList]
    let day: String
    /// The runner; the app's by default, a fake in tests.
    var runner: DayOptimiseRunner = .live()
    /// Called with what Undo needs after "Use This Order".
    let onApplied: (OptimiseUndo) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var run: OptimiseRun?
    @State private var showChanged = false

    private var zone: TimeZone { TripTree.zone(of: stop, in: lists) }

    /// The run is back and nothing is worth changing: the sheet only says so.
    private var isAlreadyQuickest: Bool {
        guard let run else { return false }
        return !DayOptimise.isWorthApplying(run.result)
    }

    var body: some View {
        NavigationStack {
            Group {
                if let run {
                    result(run)
                } else {
                    VStack(spacing: 12) {
                        ProgressView()
                        Text(OptimiseText.loading)
                            .appFont(size: 15)
                            .foregroundStyle(.secondary)
                            .accessibilityIdentifier("optimise-loading")
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            .background(Theme.current.canvas.ignoresSafeArea())
            .navigationTitle(OptimiseText.title)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                // Once the day is known to be in the quickest order, Done below is the one way out: Cancel would do the same.
                if !isAlreadyQuickest {
                    ToolbarItem(placement: .cancellationAction) {
                        BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("optimise-close")
                    }
                }
            }
        }
        // Closing the sheet cancels this task, which stops the fetching.
        .task {
            guard run == nil else { return }
            let found = await runner.run(plans: DayOptimiseEdits.plans(of: stop, on: day), zone: zone)
            if !Task.isCancelled { run = found }
        }
        .presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.medium, .large])
        .accessibilityIdentifier("optimise-sheet")
        .alert(OptimiseText.changedTitle, isPresented: $showChanged) {
            Button("OK") { dismiss() }.accessibilityIdentifier("optimise-changed")
        } message: {
            Text(OptimiseText.changedMessage)
        }
    }

    // MARK: Result

    @ViewBuilder
    private func result(_ run: OptimiseRun) -> some View {
        let worth = DayOptimise.isWorthApplying(run.result)
        VStack(spacing: 0) {
            if worth {
                Text(OptimiseText.saving(seconds: run.result.saved))
                    .appFont(size: 20, weight: .semibold)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true) // wraps at large text rather than truncating
                    .padding(.horizontal, 20)
                    .padding(.vertical, 12)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("optimise-saving")
            } else {
                Text(OptimiseText.already)
                    .appFont(size: 17, weight: .semibold)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 12)
                    .accessibilityIdentifier("optimise-already")
            }
            List {
                if worth { rows(run) }
                footnotes(run)
            }
            .styledList()
            .listStyle(.plain)
            buttons(worth: worth)
        }
    }

    @ViewBuilder
    private func rows(_ run: OptimiseRun) -> some View {
        let items = Dictionary(TripPlanEdits.plans(of: stop, on: day).map { ($0.id.uuidString.lowercased(), $0) },
                               uniquingKeysWith: { first, _ in first })
        let before = run.plans.map(\.id)
        let plans = Dictionary(run.plans.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        Section {
            ForEach(Array(run.result.order.enumerated()), id: \.element) { index, id in
                if let plan = plans[id], let item = items[id] {
                    row(plan: plan, item: item, number: number(at: index, in: run.result.order, plans: plans),
                        moved: DayOptimise.isMovable(plan) && before.indices.contains(index) && before[index] != id)
                }
            }
        } header: {
            Text(OptimiseText.newOrder).appFont(size: 13, weight: .semibold)
        }
    }

    /// 1-based among the waypoints; placeless and crossed-out plans have none.
    private func number(at index: Int, in order: [String], plans: [String: OptimisePlan]) -> Int? {
        guard let plan = plans[order[index]], DayOptimise.isWaypoint(plan) else { return nil }
        return order[...index].filter { id in plans[id].map(DayOptimise.isWaypoint) ?? false }.count
    }

    private func row(plan: OptimisePlan, item: ListItem, number: Int?, moved: Bool) -> some View {
        let time = TripText.planTime(start: item.startAt, end: item.endAt, durationMinutes: item.durationMinutes, zone: zone)
        let fixed = !DayOptimise.isMovable(plan)
        return HStack(spacing: 12) {
            Text(number.map(String.init) ?? "")
                .appFont(size: 15, weight: .semibold)
                .foregroundStyle(.secondary)
                .frame(minWidth: 22)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.name).appFont(size: 17).foregroundStyle(fixed ? .secondary : .primary)
                Text(time ?? OptimiseText.anyTime).appFont(size: 13).foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            if moved {
                Image(systemName: "arrow.up.arrow.down")
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true) // the row's label says "moved"
                    .accessibilityIdentifier("optimise-moved-\(plan.id)")
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(OptimiseText.rowLabel(number: number, name: item.name, time: time, moved: moved))
        .accessibilityIdentifier("optimise-row-\(plan.id)")
    }

    @ViewBuilder
    private func footnotes(_ run: OptimiseRun) -> some View {
        Group {
            Text(OptimiseText.rules).accessibilityIdentifier("optimise-rules")
            if run.allEstimated {
                Text(OptimiseText.allEstimates).accessibilityIdentifier("optimise-estimates")
            } else if run.usesEstimates {
                Text(OptimiseText.someEstimates).accessibilityIdentifier("optimise-estimates")
            }
        }
        .appFont(size: 13)
        .foregroundStyle(.secondary)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }

    @ViewBuilder
    private func buttons(worth: Bool) -> some View {
        let stack = typeSize.isAccessibilitySize
        let layout = stack ? AnyLayout(VStackLayout(spacing: 10)) : AnyLayout(HStackLayout(spacing: 12))
        layout {
            if worth {
                Button { apply() } label: { Text(OptimiseText.apply).frame(maxWidth: stack ? .infinity : nil) }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("optimise-apply")
                Button { dismiss() } label: { Text(OptimiseText.keep).frame(maxWidth: stack ? .infinity : nil) }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("optimise-cancel")
            } else {
                Button { dismiss() } label: { Text(OptimiseText.done).frame(maxWidth: stack ? .infinity : nil) }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("optimise-done")
            }
        }
        .controlSize(.large)
        .fixedSize(horizontal: false, vertical: true) // the labels wrap at large text rather than truncating
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
    }

    private func apply() {
        guard let run else { return }
        switch DayOptimiseEdits.apply(run, day: day, stop: stop, context: modelContext) {
        case .applied(let undo, _):
            onApplied(undo)
            dismiss()
        case .dayChanged:
            showChanged = true
        }
    }
}
