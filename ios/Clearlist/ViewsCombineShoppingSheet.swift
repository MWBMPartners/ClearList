//
//  ViewsCombineShoppingSheet.swift
//  Clearlist
//
//  Sheet that lets users pick multiple grocery lists to combine
//  into a single shopping session.
//

import SwiftUI
import SwiftData
import Combine

struct CombineShoppingSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @Query(
        filter: #Predicate<ClearList> { $0.isArchived == false && $0.parentListID == nil && $0.isTemplate == false },
        sort: \ClearList.updatedAt, order: .reverse
    ) private var allLists: [ClearList]

    @State private var selectedIDs: Set<UUID>

    let primaryList: ClearList
    let onStartSolo: () -> Void
    let onStartCombined: (CombinedShoppingSession) -> Void

    init(
        primaryList: ClearList,
        onStartSolo: @escaping () -> Void,
        onStartCombined: @escaping (CombinedShoppingSession) -> Void
    ) {
        self.primaryList = primaryList
        self.onStartSolo = onStartSolo
        self.onStartCombined = onStartCombined
        _selectedIDs = State(initialValue: [primaryList.id])
    }

    /// Other grocery/shopping lists with unchecked items.
    private var combinableLists: [ClearList] { Self.combinable(allLists, primary: primaryList) }

    /// The lists among `lists` that could be shopped with `primary`: visible to this account, not `primary`, editable,
    /// grocery, with something to get. With none, Start Shopping skips this sheet (F3 §2).
    static func combinable(_ lists: [ClearList], primary: ClearList) -> [ClearList] {
        lists.filter { list in
            list.isVisibleToCurrentAccount &&
            list.id != primary.id &&
            !list.isSharedViewer &&
            list.listType == .grocery &&
            list.items.contains(where: \.isOpen)
        }
    }

    /// Whether any list could be shopped with `primary` (the sheet's own lists: not archived, not a stop, not a template).
    static func hasCombinable(with primary: ClearList, in context: ModelContext) -> Bool {
        let lists = (try? context.fetch(FetchDescriptor<ClearList>(
            predicate: #Predicate { $0.isArchived == false && $0.parentListID == nil && $0.isTemplate == false }
        ))) ?? []
        return !combinable(lists, primary: primary).isEmpty
    }

    private var selectedLists: [ClearList] {
        // Keep the current list first so its name, emoji and colour stay primary.
        ([primaryList] + combinableLists).filter {
            ListViewSafety.isAvailable($0, in: modelContext) && selectedIDs.contains($0.id)
                && !$0.isSharedViewer && $0.isVisibleToCurrentAccount
        }
    }

    private var totalUnchecked: Int {
        ItemPlaces.combined(selectedLists.flatMap { $0.items.filter(\.isOpen) }).left
    }

    var body: some View {
        Group {
            // iCloud or a sharer can delete the list while this sheet is open.
            if ListViewSafety.isAvailable(primaryList, in: modelContext) {
                sheetContent
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(primaryList, in: modelContext) { dismiss() }
        }
    }

    private var sheetContent: some View {
        NavigationStack {
            List {
                Group {
                    // Primary list (always selected)
                    Section {
                        listRow(primaryList, locked: true)
                    } header: {
                        Text("Current List")
                    }
    
                    // Other lists
                    if !combinableLists.isEmpty {
                        Section {
                            ForEach(combinableLists) { list in
                                listRow(list, locked: false)
                            }
                        } header: {
                            Text("Combine With")
                        } footer: {
                            Text("Items with the same name will be merged and quantities added together.")
                        }
                    }
    
                    // Preview (the items to get show once, on Start Combined)
                    if selectedLists.count > 1 {
                        Section("Summary") {
                            HStack {
                                Text("Lists")
                                    .foregroundStyle(.secondary)
                                Spacer()
                                Text("\(selectedLists.count)")
                                    .fontWeight(.semibold)
                            }
                        }
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Start Shopping")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: 10) {
                    Divider()

                    if selectedLists.count > 1 {
                        Button {
                            let session = CombinedShoppingSession(lists: selectedLists)
                            dismiss()
                            onStartCombined(session)
                        } label: {
                            Text("Start Combined (^[\(totalUnchecked) item](inflect: true))")
                                .accentButton(color: AppTheme.brand)
                        }
                        .disabled(totalUnchecked == 0)
                    }

                    Button {
                        guard !primaryList.isSharedViewer else { return }
                        dismiss()
                        onStartSolo()
                    } label: {
                        if selectedLists.count > 1 {
                            Text("Just \(primaryList.name)")
                                .appFont(size: 15, weight: .medium)
                                .foregroundStyle(.secondary)
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .contentShape(Rectangle())
                        } else {
                            Text("Start Shopping (^[\(primaryList.uncheckedCount) item](inflect: true))")
                                .accentButton(color: AppTheme.brand)
                        }
                    }
                    .disabled(primaryList.isSharedViewer || primaryList.uncheckedCount == 0)
                    .accessibilityIdentifier("start-shopping-solo")
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .background(Theme.current.canvas)
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func listRow(_ list: ClearList, locked: Bool) -> some View {
        Button {
            guard !locked else { return }
            if selectedIDs.contains(list.id) {
                _ = selectedIDs.remove(list.id)
            } else {
                selectedIDs.insert(list.id)
            }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: ListIcon.symbol(for: list.emoji, type: list.listType))
                    .font(.app(size: 18, weight: .semibold))
                    .foregroundStyle(Theme.current.listBaseColor(list.accentColorHex))
                    .frame(width: 36, height: 36)
                    .background(Theme.current.listColors(list.accentColorHex).wash,
                                in: RoundedRectangle(cornerRadius: 10, style: .continuous))

                VStack(alignment: .leading, spacing: 2) {
                    Text(list.name)
                        .appFont(size: 15, weight: .semibold)
                        .foregroundStyle(.primary)
                    Text("^[\(list.uncheckedCount) item](inflect: true)")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Image(systemName: selectedIDs.contains(list.id) ? "checkmark.circle.fill" : "circle")
                    .appFont(size: 22)
                    .foregroundStyle(
                        selectedIDs.contains(list.id)
                            ? Theme.current.listBaseColor(list.accentColorHex)
                            : Theme.current.textSecondary
                    )
            }
            .padding(.vertical, 4)
        }
        .buttonStyle(.plain)
        .accessibilityValue(selectedIDs.contains(list.id) ? "Selected" : "Not selected")
        // The list you're in is always part of the shop. Its tap does nothing, but it isn't "dimmed": that
        // reads as a fault.
        .accessibilityHint(locked ? "Always included" : "")
        .accessibilityAddTraits(locked ? .isSelected : [])
    }
}
