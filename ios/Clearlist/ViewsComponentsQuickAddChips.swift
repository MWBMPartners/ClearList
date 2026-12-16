//
//  ViewsComponentsQuickAddChips.swift
//  Clearlist
//
//  Quick Add chip strip + "More" browsing sheet.
//  Extracted from ListDetailView and enhanced to support all list types.
//

import SwiftUI
import SwiftData

// MARK: - Quick Add Chips Row

struct QuickAddChipsRow: View {

    let chips: [QuickAddChip]
    let tappedChips: Set<String>
    let accentColor: Color
    /// The list's colour as text (`ListColors.ink`), for a tapped chip's name.
    let ink: Color
    let onTap: (QuickAddChip) -> Void
    let onMoreTap: () -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            if Theme.current.style == .ledger {
                ledgerLinks
            } else {
                HStack(spacing: Theme.current.style == .compact ? 6 : 8) {
                    ForEach(chips) { chip in
                        chipButton(chip)
                            .transition(.asymmetric(
                                insertion: .move(edge: .trailing).combined(with: .opacity),
                                removal:   .move(edge: .leading).combined(with: .opacity)
                            ))
                    }
                    moreChip
                }
                .padding(.horizontal, Theme.current.style == .soft ? 20 : 16)
                .padding(.vertical, 8)
                .animation(.spring(response: 0.35, dampingFraction: 0.75), value: chips.map(\.id))
            }
        }
        .scrollsInsideSafeArea()
    }

    /// Ledger's "Suggested: Vacuum, Mop floors, More" in plain, underlined words.
    private var ledgerLinks: some View {
        let theme = Theme.current
        return HStack(spacing: 0) {
            Text("Suggested: ")
                .foregroundStyle(theme.textSecondary)
            ForEach(Array(chips.enumerated()), id: \.element.id) { index, chip in
                Button { onTap(chip) } label: {
                    Text(chip.name)
                        .underline(!tappedChips.contains(chip.id), color: theme.textTertiary)
                        .strikethrough(tappedChips.contains(chip.id))
                        .foregroundStyle(theme.text)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(tappedChips.contains(chip.id) ? .isSelected : [])
                // A 44 pt tap target that reaches into the strip's padding, inside the scroll view that takes the taps.
                .padding(.vertical, -2)
                Text(", ").foregroundStyle(theme.textSecondary)
            }
            Button(action: onMoreTap) {
                Text("More…")
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .foregroundStyle(theme.textSecondary)
            .buttonStyle(.plain)
            .padding(.vertical, -2)
        }
        .appFont(size: 13)
        .padding(.horizontal, 24)
        .padding(.vertical, 2)
    }

    @ViewBuilder
    private func chipButton(_ chip: QuickAddChip) -> some View {
        let checked = tappedChips.contains(chip.id)
        let theme = Theme.current
        Button { onTap(chip) } label: {
            HStack(spacing: 5) {
                Group {
                    if checked {
                        Image(systemName: "checkmark")
                            .appFont(size: 11, weight: .bold)
                            .foregroundStyle(accentColor)
                            .transition(.scale.combined(with: .opacity))
                    } else {
                        ZStack(alignment: .topTrailing) {
                            Image(systemName: "plus")
                                .font(.app(size: 11, weight: .bold))
                                .foregroundStyle(theme.textSecondary)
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
                .frame(width: 12)

                Text(chip.name)
                    .font(.app(size: theme.style == .compact ? 13 : 14,
                               weight: theme.style == .compact ? .semibold : .medium))
                    .foregroundStyle(checked ? ink : theme.text.opacity(0.85))
            }
            .padding(.horizontal, theme.style == .compact ? 10 : 12)
            .frame(height: theme.style == .compact ? 30 : 34)
            .background {
                let shape = RoundedRectangle(cornerRadius: theme.style == .compact ? 8 : 17, style: .continuous)
                switch theme.style {
                case .tint: shape.fill(accentColor.opacity(checked ? 0.22 : 0.12))
                case .soft: shape.fill(checked ? accentColor.opacity(0.18) : theme.surface)
                default: shape.fill(checked ? accentColor.opacity(0.18) : theme.field)
                }
            }
            .scaleEffect(checked ? 1.06 : 1.0)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        // The orange dot in words, and the tick as VoiceOver's "Selected".
        .accessibilityLabel(chip.isSeasonal ? Text("\(chip.name), Seasonal") : Text(chip.name))
        .accessibilityAddTraits(checked ? .isSelected : [])
        // A 44 pt tap target that reaches into the strip's padding, so the strip stays its height.
        .padding(.vertical, theme.style == .compact ? -7 : -5)
        .animation(.spring(response: 0.3, dampingFraction: 0.55), value: checked)
    }

    private var moreChip: some View {
        let theme = Theme.current
        return Button(action: onMoreTap) {
            HStack(spacing: 5) {
                Image(systemName: "ellipsis")
                    .font(.app(size: 12, weight: .semibold))
                Text("More")
                    .font(.app(size: 13, weight: .medium))
            }
            .foregroundStyle(theme.textSecondary)
            .padding(.horizontal, 12)
            .frame(height: theme.style == .compact ? 30 : 34)
            .background(theme.style == .soft ? theme.surface : theme.field,
                        in: RoundedRectangle(cornerRadius: theme.style == .compact ? 8 : 17, style: .continuous))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .padding(.vertical, theme.style == .compact ? -7 : -5)
    }
}

// MARK: - Quick Add More Sheet

struct QuickAddMoreSheet: View {
    let listType: ListType
    let accentColor: Color
    /// A packing list's forecast items, in place of the month's seasonal group (`PackingWeather`).
    let seasonalOverride: [SuggestionBankItem]?
    let onAdd: (SuggestionBankItem) -> Void

    @Environment(\.dismiss) private var dismiss
    @Query private var customItems: [UserCustomItem]

    @State private var searchText = ""
    @State private var addedNames: Set<String> = []

    init(listType: ListType, accentColor: Color, seasonalOverride: [SuggestionBankItem]? = nil,
         onAdd: @escaping (SuggestionBankItem) -> Void) {
        self.listType = listType
        self.accentColor = accentColor
        self.seasonalOverride = seasonalOverride
        self.onAdd = onAdd
        _customItems = Query(UserCustomItem.descriptor(for: listType))
    }

    var body: some View {
        NavigationStack {
            List {
                Group {
                    ForEach(filteredSections, id: \.subcategory) { section in
                        Section {
                            ForEach(section.items) { item in
                                itemRow(item)
                            }
                        } header: {
                            Text(section.subcategory)
                        }
                    }
                }
                .styledRow()
            }
            .styledList()
            #if canImport(UIKit)
            .listStyle(.insetGrouped)
            #endif
            .searchable(text: $searchText, prompt: "Search items")
            .navigationTitle("All \(listType.displayName) Items")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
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
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.name)
                        .appFont(size: 16, weight: .medium)
                        .foregroundStyle(isAdded ? .secondary : .primary)

                    if item.isSeasonal {
                        HStack(spacing: 3) {
                            Image(systemName: "leaf.fill")
                                .appFont(size: 9)
                            Text("Seasonal")
                                .appFont(size: 11)
                        }
                        .foregroundStyle(Color.warningText)
                    }
                }

                Spacer()

                if isAdded {
                    Image(systemName: "checkmark.circle.fill")
                        .appFont(size: 20)
                        .foregroundStyle(accentColor)
                        .transition(.scale.combined(with: .opacity))
                } else {
                    Image(systemName: "plus.circle")
                        .appFont(size: 20)
                        .foregroundStyle(accentColor)
                }
            }
        }
        .buttonStyle(.plain)
    }

    // MARK: - Data

    private var filteredSections: [SuggestionBankService.Section] {
        let sections = SuggestionBankService.allItems(for: listType, customItems: customItems, seasonalOverride: seasonalOverride)
        let query = searchText.lowercased().trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return sections }

        return sections.compactMap { section in
            let filtered = section.items.filter { $0.name.lowercased().contains(query) }
            guard !filtered.isEmpty else { return nil }
            return (section.subcategory, filtered)
        }
    }
}
