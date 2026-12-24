//
//  ViewsListTidy.swift
//  Clearlist
//
//  Lists' filter row, "Not Used Lately" and the folder suggestion (docs/groups/DESIGN.md D49; the rules are `ListTidy`).
//
//  Identifiers: `list-filter-<filter>`, `lists-quiet`, `folder-suggestion`, `folder-suggestion-accept`,
//  `folder-suggestion-dismiss`, `folder-undo`. Words are OWNER REVIEW.
//

import SwiftData
import SwiftUI

/// The lists on Lists, as the rules see them and as the page shows them.
struct TidiedLists {
    let entries: [ListTidy.Entry]
    let filters: [ListFilter]
    let filter: ListFilter
    let pinned: [ClearList]
    let regular: [ClearList]
    let quiet: [ClearList]

    @MainActor
    init(pinned: [ClearList], regular: [ClearList], chosen: ListFilter, showsProjects: Bool, opens: [String: [Date]],
         all: [ClearList], now: Date = .now) {
        let lists = pinned + regular
        let entries = lists.map { ListTidy.Entry($0, showsProjects: showsProjects) }
        filters = ListTidy.filters(entries)
        let filter = filters.contains(chosen) ? chosen : .all
        let quiet = Set(ListTidy.quiet(lists, now: now, lastUsed: { max($0.updatedAt, opens[$0.id.uuidString.lowercased()]?.last ?? .distantPast) },
                                       stays: { Self.stays($0, among: all, now: now) }).map(\.id))
        let shown = Set(zip(lists, entries).filter { $1.matches(filter) }.map(\.0.id))
        self.pinned = pinned.filter { shown.contains($0.id) }
        self.regular = regular.filter { shown.contains($0.id) && !quiet.contains($0.id) }
        self.quiet = regular.filter { shown.contains($0.id) && quiet.contains($0.id) }
        self.entries = entries
        self.filter = filter
    }

    /// Kept in sight however old: pinned, permanent, or with a day still to come.
    private static func stays(_ list: ClearList, among all: [ClearList], now: Date) -> Bool {
        let today = Calendar.current.startOfDay(for: now)
        func isToCome(_ date: Date?) -> Bool { date.map { $0 >= today } ?? false }
        return list.isPinned || list.isPermanent || list.isRecurring
            || isToCome(list.eventDate) || isToCome(list.eventEndDate) || isToCome(list.reminderDate)
            || list.isTripNode && TripTree.tripDays(rootID: list.id, in: all).last.map { $0 >= TripTime.days(start: now, end: now, zone: .current)[0] } ?? false
            || list.items.contains { !$0.isChecked && isToCome($0.dueDate) }
    }
}

extension ListTidy.Entry {
    @MainActor
    init(_ list: ClearList, showsProjects: Bool) {
        let kind: ListFilter = if list.isTripNode { .trip } else if list.isProject && showsProjects { .project } else {
            switch list.listType {
            case .grocery: .grocery
            case .todo: .todo
            case .packing: .packing
            case .gift: .gift
            case .general: .other
            }
        }
        self.init(id: list.id.uuidString.lowercased(), name: list.name, kind: kind,
                  isShared: list.isSharedRemotely || list.cloudShareRecordName != nil, isPinned: list.isPinned)
    }
}

// MARK: - Filter row

struct ListFilterRow: View {
    let filters: [ListFilter]
    let selected: ListFilter
    let onSelect: (ListFilter) -> Void

    var body: some View {
        let theme = Theme.current
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(filters) { filter in
                    let isSelected = filter == selected
                    Button { onSelect(filter) } label: {
                        Text(filter.title)
                            .appFont(size: 14, weight: isSelected ? .semibold : .medium)
                            .foregroundStyle(isSelected ? theme.onAccentFill : theme.text)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 7)
                            .background(isSelected ? theme.accentFill : theme.style == .native || theme.style == .soft ? theme.surface : theme.field,
                                        in: Capsule())
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                    .accessibilityIdentifier("list-filter-\(filter.rawValue)")
                }
            }
            .padding(.horizontal, HomeView.cardInset(theme))
        }
        .scrollsInsideSafeArea()
    }
}

// MARK: - Not Used Lately

struct QuietListsButton: View {
    let count: Int
    @Binding var isOpen: Bool

    var body: some View {
        let theme = Theme.current
        Button { withAnimation(.easeInOut(duration: 0.2)) { isOpen.toggle() } } label: {
            HStack(spacing: 10) {
                Image(systemName: "clock.arrow.circlepath").accessibilityHidden(true)
                Text("Not Used Lately (\(count))")
                Spacer(minLength: 8)
                Image(systemName: "chevron.down")
                    .appFont(size: 12, weight: .semibold)
                    .rotationEffect(.degrees(isOpen ? 180 : 0))
                    .accessibilityHidden(true)
            }
            .appFont(size: 15, weight: .medium)
            .foregroundStyle(theme.textSecondary)
            .padding(.horizontal, theme.style == .ledger || theme.style == .native ? 0 : 12)
            .frame(minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityValue(isOpen ? "Expanded" : "Collapsed")
        .accessibilityHint("Lists you haven't opened or changed for 30 days")
        .accessibilityIdentifier("lists-quiet")
    }
}

// MARK: - Suggested folder

/// The one folder worth suggesting now, if there is one. Worked out again only when the lists or folders change.
struct FolderSuggestionCard: View, Equatable {
    let entries: [ListTidy.Entry]
    let folders: [ListTidy.Folder]
    let dismissed: Set<String>
    let onAccept: (ListTidy.Suggestion) -> Void
    let onDismiss: (ListTidy.Suggestion) -> Void

    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.entries == other.entries && one.folders == other.folders && one.dismissed == other.dismissed
    }

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if let suggestion = ListTidy.suggestion(entries, folders: folders, dismissed: dismissed) { card(suggestion) }
    }

    static func title(_ suggestion: ListTidy.Suggestion, names: [String]) -> String {
        let what = names.count == 1 ? "\u{201C}\(names[0])\u{201D}" : "\(names.count) lists"
        return suggestion.folder == nil ? "Put \(what) in a \u{201C}\(suggestion.name)\u{201D} folder?" : "Move \(what) to \(suggestion.name)?"
    }

    private func card(_ suggestion: ListTidy.Suggestion) -> some View {
        let theme = Theme.current
        let names = entries.filter { suggestion.lists.contains($0.id) }.map(\.name)
        let large = typeSize.isAccessibilitySize
        let buttons = large ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 12))
        return VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: "folder.badge.plus").appFont(size: 20).foregroundStyle(theme.accent).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(Self.title(suggestion, names: names)).appFont(size: 15, weight: .semibold).foregroundStyle(theme.text)
                    if names.count > 1 {
                        Text(names.joined(separator: ", ")).appFont(size: 13).foregroundStyle(theme.textSecondary).lineLimit(large ? nil : 2)
                    }
                }
                Spacer(minLength: 0)
            }
            .accessibilityElement(children: .combine)
            buttons {
                Button { onAccept(suggestion) } label: {
                    Text(suggestion.folder == nil ? "Make Folder" : "Move")
                        .appFont(size: 14, weight: .semibold)
                        .foregroundStyle(theme.onCTA)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 7)
                        .background(theme.cta, in: Capsule())
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("folder-suggestion-accept")
                Button { onDismiss(suggestion) } label: {
                    Text("Not Now")
                        .appFont(size: 14, weight: .medium)
                        .foregroundStyle(theme.accent)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("folder-suggestion-dismiss")
            }
            .buttonStyle(.plain)
            .padding(.leading, large ? 0 : 32)
        }
        .padding(.horizontal, 12)
        .padding(.top, 12)
        .padding(.bottom, 2)
        .cardStyle()
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("folder-suggestion")
    }
}

/// Lists just put in a folder from the suggestion, until the toast goes.
struct FiledLists {
    let folder: ClearList
    let isNew: Bool
    let lists: [ClearList]
    let message: String

    /// Nil when the folder or every list has gone since.
    @MainActor
    init?(_ suggestion: ListTidy.Suggestion, from all: [ClearList], in context: ModelContext) {
        func named(_ id: String) -> ClearList? { all.first { $0.id.uuidString.lowercased() == id } }
        lists = suggestion.lists.compactMap(named)
        isNew = suggestion.folder == nil
        guard !lists.isEmpty,
              let folder = isNew ? GroupEdits.create(name: suggestion.name, accentHex: "#007AFF", in: context) : suggestion.folder.flatMap(named)
        else { return nil }
        self.folder = folder
        message = lists.count == 1 ? "Moved to \(folder.name)" : "\(lists.count) lists are now in \(folder.name)"
        GroupEdits.addPersonal(lists, to: folder)
        try? context.save()
        AccessibilityNotification.Announcement("\(message). Undo available.").post()
    }

    @MainActor
    func undo(in context: ModelContext) {
        for list in lists where ListViewSafety.isAvailable(list, in: context) && list.folderIDs.contains(folder.id) { list.leaveFolder() }
        if isNew, ListViewSafety.isAvailable(folder, in: context) { context.delete(folder) }
        try? context.save()
    }
}

extension View {
    func filedListsToast(_ filed: Binding<FiledLists?>) -> some View { modifier(FiledListsToast(filed: filed)) }
}

private struct FiledListsToast: ViewModifier {
    @Binding var filed: FiledLists?
    @Environment(\.modelContext) private var modelContext

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if let filed {
                    ToastBar(message: filed.message, systemImage: "folder", actionIdentifier: "folder-undo") {
                        withAnimation {
                            filed.undo(in: modelContext)
                            self.filed = nil
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 12)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .animation(.spring(response: 0.35, dampingFraction: 0.85), value: filed?.message)
            .task(id: filed?.message) {
                guard filed != nil else { return }
                try? await Task.sleep(for: ListDeleter.undoWindow)
                if !Task.isCancelled { filed = nil }
            }
    }
}
