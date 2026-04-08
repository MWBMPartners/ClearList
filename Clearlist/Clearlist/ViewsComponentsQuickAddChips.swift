//
//  ViewsComponentsQuickAddChips.swift
//  Clearlist
//
//  Quick Add chip strip + "More" browsing sheet.
//  Extracted from ListDetailView and enhanced to support all list types.
//

import SwiftUI
import Combine
import SwiftData

// MARK: - Quick Add Chips Row

struct QuickAddChipsRow: View {

    let chips: [QuickAddChip]
    let tappedChips: Set<String>
    let accentColor: Color
    let onTap: (QuickAddChip) -> Void
    let onMoreTap: () -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(chips) { chip in
                    chipButton(chip)
                        .transition(.asymmetric(
                            insertion: .move(edge: .trailing).combined(with: .opacity),
                            removal:   .move(edge: .leading).combined(with: .opacity)
                        ))
                }
                moreChip
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .animation(.spring(response: 0.35, dampingFraction: 0.75), value: chips.map(\.id))
        }
    }

    @ViewBuilder
    private func chipButton(_ chip: QuickAddChip) -> some View {
        let checked = tappedChips.contains(chip.id)
        Button { onTap(chip) } label: {
            HStack(spacing: 5) {
                Group {
                    if checked {
                        Image(systemName: "checkmark")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundStyle(accentColor)
                            .transition(.scale.combined(with: .opacity))
                    } else {
                        ZStack(alignment: .topTrailing) {
                            Text(chip.emoji)
                                .font(.system(size: 15))
                                .transition(.scale.combined(with: .opacity))

                            if chip.isSeasonal {
                                Circle()
                                    .fill(Color.orange)
                                    .frame(width: 6, height: 6)
                                    .offset(x: 3, y: -2)
                            }
                        }
                    }
                }
                .frame(width: 18)

                Text(chip.name)
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(checked ? accentColor : .primary)
            }
            .chipStyle(color: accentColor, isSelected: checked)
            .scaleEffect(checked ? 1.06 : 1.0)
        }
        .buttonStyle(.plain)
        .animation(.spring(response: 0.3, dampingFraction: 0.55), value: checked)
    }

    private var moreChip: some View {
        Button(action: onMoreTap) {
            HStack(spacing: 5) {
                Image(systemName: "ellipsis")
                    .font(.system(size: 12, weight: .semibold))
                Text("More")
                    .font(.system(size: 13, weight: .medium))
            }
            .foregroundStyle(.secondary)
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(Color.secondarySystemBackground, in: Capsule())
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Quick Add More Sheet

struct QuickAddMoreSheet: View {
    let listType: ListType
    let accentColor: Color
    let onAdd: (SuggestionBankItem) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var searchText = ""
    @State private var addedNames: Set<String> = []

    var body: some View {
        NavigationStack {
            List {
                ForEach(filteredSections, id: \.subcategory) { section in
                    Text(section.subcategory)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    ForEach(section.items, id: \.name) { item in
                        itemRow(item)
                    }
                }
            }
            #if canImport(UIKit)
            .listStyle(.insetGrouped)
            #endif
            .searchable(text: $searchText, prompt: "Search items…")
            .navigationTitle("All \(listType.displayName) Items")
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
    }

    // MARK: - Item Row

    @ViewBuilder
    private func itemRow(_ item: SuggestionBankItem) -> some View {
        let isAdded = addedNames.contains(item.name.lowercased())

        Button {
            guard !isAdded else { return }
            onAdd(item)
            withAnimation(.spring(response: 0.3, dampingFraction: 0.6)) {
                _ = addedNames.insert(item.name.lowercased())
            }
            #if canImport(UIKit)
            HapticFeedback.notification(.success)
            #endif
        } label: {
            HStack(spacing: 12) {
                Text(item.emoji)
                    .font(.system(size: 24))
                    .frame(width: 32)

                VStack(alignment: .leading, spacing: 2) {
                    Text(item.name)
                        .font(.system(size: 16, weight: .medium))
                        .foregroundStyle(isAdded ? .secondary : .primary)

                    if item.isSeasonal {
                        HStack(spacing: 3) {
                            Image(systemName: "leaf.fill")
                                .font(.system(size: 9))
                            Text("Seasonal")
                                .font(.system(size: 11))
                        }
                        .foregroundStyle(.orange)
                    }
                }

                Spacer()

                if isAdded {
                    Image(systemName: "checkmark.circle.fill")
                        .font(.system(size: 20))
                        .foregroundStyle(accentColor)
                        .transition(.scale.combined(with: .opacity))
                } else {
                    Image(systemName: "plus.circle")
                        .font(.system(size: 20))
                        .foregroundStyle(accentColor)
                }
            }
        }
        .buttonStyle(.plain)
    }

    // MARK: - Data

    private var allSections: [(subcategory: String, items: [SuggestionBankItem])] {
        let customItems = fetchCustomItems()
        return SuggestionBankService.allItems(for: listType, customItems: customItems)
    }

    private var filteredSections: [(subcategory: String, items: [SuggestionBankItem])] {
        let query = searchText.lowercased().trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return allSections }

        return allSections.compactMap { section in
            let filtered = section.items.filter { $0.name.lowercased().contains(query) }
            guard !filtered.isEmpty else { return nil }
            return (section.subcategory, filtered)
        }
    }

    private func fetchCustomItems() -> [UserCustomItem] {
        let raw = listType.rawValue
        let descriptor = FetchDescriptor<UserCustomItem>(
            predicate: #Predicate { $0.listTypeRaw == raw },
            sortBy: [SortDescriptor(\UserCustomItem.useCount, order: .reverse)]
        )
        return (try? modelContext.fetch(descriptor)) ?? []
    }
}
