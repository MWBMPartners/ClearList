//
//  ViewsStoreRouteSheet.swift
//  Clearlist
//
//  Shows the optimal shopping route through the store, ordered by the
//  user's learned aisle sequence (or default category order if not yet learned).
//  Items can be checked off directly from this view.
//

import SwiftUI
import SwiftData

struct StoreRouteSheet: View {
    let list: ClearList
    let learnedLayout: LearnedStoreLayout?

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss

    private var accentColor: Color { Color(hex: list.accentColorHex) }

    // MARK: - Route computation

    private var routeSteps: [(aisle: AisleCategory, items: [ListItem])] {
        let unchecked = list.items.filter { !$0.isChecked }
        let grouped = Dictionary(grouping: unchecked) { $0.category }

        let baseOrder: [AisleCategory]
        if let layout = list.storeLayout, !layout.aisleOrder.isEmpty {
            baseOrder = layout.aisleOrder
        } else if let learned = learnedLayout,
                  learned.confidence >= AisleMemoryService.confidenceThreshold,
                  !learned.aisleOrder.isEmpty {
            baseOrder = learned.aisleOrder
        } else {
            baseOrder = AisleCategory.defaultOrder
        }

        let ordered = baseOrder.filter { grouped[$0] != nil }
        let extra   = grouped.keys
            .filter { !baseOrder.contains($0) }
            .sorted { $0.rawValue < $1.rawValue }

        return (ordered + extra).compactMap { cat in
            guard let items = grouped[cat] else { return nil }
            return (cat, items.sorted { $0.sortOrder < $1.sortOrder })
        }
    }

    private var hasLearnedRoute: Bool {
        guard let learned = learnedLayout else { return false }
        return learned.confidence >= AisleMemoryService.confidenceThreshold
    }

    private var tripCount: Int { learnedLayout?.tripCount ?? 0 }

    // MARK: - Body

    var body: some View {
        NavigationStack {
            Group {
                if routeSteps.isEmpty {
                    allDoneView
                } else {
                    routeContent
                }
            }
            .navigationTitle("Store Route")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .fontWeight(.semibold)
                        .foregroundStyle(accentColor)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: - Route Content

    private var routeContent: some View {
        ScrollView {
            VStack(spacing: 0) {
                routeHeaderBanner
                    .padding(.horizontal, 16)
                    .padding(.top, 14)
                    .padding(.bottom, 12)

                ForEach(Array(routeSteps.enumerated()), id: \.offset) { index, step in
                    routeStepRow(step: step, stepNumber: index + 1)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 14)
                }
            }
        }
    }

    // MARK: - Aisle Step Row

    private func routeStepRow(
        step: (aisle: AisleCategory, items: [ListItem]),
        stepNumber: Int
    ) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            // Aisle header
            HStack(spacing: 10) {
                ZStack {
                    Circle()
                        .fill(accentColor)
                        .frame(width: 28, height: 28)
                    Text("\(stepNumber)")
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(.white)
                }
                Text("\(step.aisle.emoji)  \(step.aisle.displayName)")
                    .font(.system(size: 15, weight: .semibold))
                Spacer()
                Text("\(step.items.count) item\(step.items.count == 1 ? "" : "s")")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            }
            .padding(.vertical, 11)
            .padding(.horizontal, 14)
            .background(accentColor.opacity(0.09), in: RoundedRectangle(cornerRadius: 12, style: .continuous))

            // Items with connecting track
            if !step.items.isEmpty {
                VStack(spacing: 0) {
                    ForEach(step.items) { item in
                        itemRow(item: item)
                    }
                }
                .padding(.leading, 14)
                .overlay(alignment: .topLeading) {
                    // Vertical connector line
                    Rectangle()
                        .fill(accentColor.opacity(0.25))
                        .frame(width: 2)
                        .padding(.leading, 13)
                }
            }
        }
    }

    // MARK: - Item Row

    private func itemRow(item: ListItem) -> some View {
        Button {
            withAnimation(.spring(response: 0.35, dampingFraction: 0.7)) {
                item.isChecked = true
                item.checkedAt = .now
                list.markAsUpdated()
                if list.listType == .grocery {
                    PurchaseHistoryService.record(item, listName: list.name, in: modelContext)
                }
            }
        } label: {
            HStack(spacing: 10) {
                // Connector dot
                Circle()
                    .fill(accentColor.opacity(0.35))
                    .frame(width: 8, height: 8)
                    .padding(.leading, 9)

                Text(item.emoji)
                    .font(.system(size: 16))

                VStack(alignment: .leading, spacing: 1) {
                    Text(item.name)
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.primary)
                    if !item.quantityText.isEmpty {
                        Text(item.quantityText)
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer()

                Image(systemName: "circle")
                    .font(.system(size: 19))
                    .foregroundStyle(accentColor.opacity(0.35))
            }
            .padding(.vertical, 10)
            .padding(.trailing, 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    // MARK: - Header Banner

    private var routeHeaderBanner: some View {
        HStack(spacing: 12) {
            Image(systemName: hasLearnedRoute ? "map.fill" : "map")
                .font(.system(size: 16))
                .foregroundStyle(hasLearnedRoute ? accentColor : .secondary)

            VStack(alignment: .leading, spacing: 2) {
                Text(hasLearnedRoute ? "Personalised route" : "Default aisle order")
                    .font(.system(size: 13, weight: .semibold))
                Text(
                    hasLearnedRoute
                        ? "Based on \(tripCount) shopping trip\(tripCount == 1 ? "" : "s") at \(list.name)"
                        : "Shop a few more times to personalise your route"
                )
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
            }

            Spacer()
        }
        .padding(12)
        .background(
            hasLearnedRoute ? accentColor.opacity(0.08) : Color.secondarySystemBackground,
            in: RoundedRectangle(cornerRadius: 10, style: .continuous)
        )
    }

    // MARK: - All Done

    private var allDoneView: some View {
        VStack(spacing: 16) {
            Text("🎉")
                .font(.system(size: 52))
            Text("All collected!")
                .font(.title3).fontWeight(.bold)
            Text("Nothing left on \(list.name)")
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
