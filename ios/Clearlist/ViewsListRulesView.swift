//
//  ViewsListRulesView.swift
//  Clearlist
//
//  List Rules (docs/groups/DESIGN.md §5.3 7; scope 18-23): Everyday and Chores presets, a Custom state when the five
//  switches match neither, and the switches. Only the owner changes them; everyone else reads them with "Set by {owner}".
//  In a folder the owner sets the rules once and every list follows ("Following folder rules"); a single list can be
//  customised and later reset ("Reset to Folder"). Every word is OWNER REVIEW; none promises an outcome.
//
//  `ListRulesForm` is the pure view (the gallery draws it from values); `ListRulesView` binds it to a list.
//  Identifiers: `list-rules-form`, `list-rules-preset-<everyday|chores|custom>`, `list-rules-toggle-<name>`,
//  `list-rules-follow`, `list-rules-customise`, `list-rules-reset`, `list-rules-owner-note`.
//

import SwiftUI
import SwiftData

/// What a grouped list's rules header says.
enum RulesGroupState: Equatable {
    case notInGroup
    case following(groupName: String)
    case customised(groupName: String)
}

struct ListRulesForm: View {
    @Binding var rules: ListRules
    var canEdit: Bool
    var ownerName: String?
    var groupState: RulesGroupState = .notInGroup
    var isWorking = false
    var errorText: String?
    var onChange: (ListRules) -> Void = { _ in }
    var onCustomise: () -> Void = {}
    var onReset: () -> Void = {}

    var body: some View {
        let theme = Theme.current
        List {
            if let header = headerText {
                Section {
                    Text(header)
                        .appFont(size: 14, weight: .medium)
                        .accessibilityIdentifier("list-rules-follow")
                    switch groupState {
                    case .following where canEdit:
                        Button("Customise for this list", action: onCustomise)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("list-rules-customise")
                    case .customised where canEdit:
                        Button("Reset to Folder", action: onReset)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("list-rules-reset")
                    default: EmptyView()
                    }
                }
                .styledRow()
            }

            Section {
                HStack(spacing: 8) {
                    ForEach(ListRules.Preset.choices + (rules.preset == .custom ? [.custom] : []), id: \.self) { preset in
                        presetChip(preset, theme: theme)
                    }
                }
                .listRowInsets(EdgeInsets(top: 10, leading: 16, bottom: 10, trailing: 16))
                Text(rules.preset.summary)
                    .appFont(size: 13)
                    .foregroundStyle(theme.textSecondary)
            } header: {
                StyleSectionTitle(title: "Preset")
            }
            .styledRow()

            Section {
                toggle("Members can add items", "add", \.membersAdd)
                toggle("Members can tick items off", "tick", \.membersTick)
                toggle("Ticks need an admin's approval", "approval", \.tickApproval)
                toggle("Members can clear ticked items", "clear", \.membersClear)
                toggle("Members can delete items they added", "delete", \.membersDeleteOwn)
            } header: {
                StyleSectionTitle(title: "Rules")
            } footer: {
                VStack(alignment: .leading, spacing: 4) {
                    if let errorText { Text(errorText).foregroundStyle(Color.warningText) }
                    // OWNER REVIEW
                    Text("These apply to members who can edit. Viewers can only look, and admins can always do everything. Removed items go to Done and removed.")
                    if !canEdit, let ownerName, !ownerName.isEmpty {
                        Text("Set by \(ownerName)").accessibilityIdentifier("list-rules-owner-note")
                    }
                }
            }
            .styledRow()
            .disabled(!canEdit || isWorking)
        }
        .styledList()
        .accessibilityIdentifier("list-rules-form")
    }

    private var headerText: String? {
        switch groupState {
        case .notInGroup: return nil
        case .following(let name): return "Following folder rules (\(name))"   // OWNER REVIEW
        case .customised(let name): return "Customised for this list. \(name) has its own rules."   // OWNER REVIEW
        }
    }

    private func presetChip(_ preset: ListRules.Preset, theme: Theme) -> some View {
        let selected = rules.preset == preset
        return Button {
            guard let next = preset.rules, next != rules else { return }
            rules = next
            onChange(next)
        } label: {
            Text(preset.title)
                .appFont(size: 14, weight: .semibold)
                .frame(maxWidth: .infinity, minHeight: 36)
                .foregroundStyle(selected ? theme.onSelection : theme.text)
                .background(selected ? theme.selection : theme.field, in: Capsule())
        }
        .buttonStyle(.plain)
        .disabled(preset == .custom)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("list-rules-preset-\(preset.rawValue)")
    }

    private func toggle(_ title: String, _ key: String, _ path: WritableKeyPath<ListRules, Bool>) -> some View {
        Toggle(isOn: Binding(get: { rules[keyPath: path] }, set: { value in
            var next = rules
            next[keyPath: path] = value
            rules = next
            onChange(next)
        })) {
            Text(LocalizedStringKey(title)).appFont(size: 16)
        }
        .frame(minHeight: 44)
        .accessibilityIdentifier("list-rules-toggle-\(key)")
    }
}

/// The screen for one list or group: loads nothing, writes through the engine (`setRules`).
struct ListRulesView: View {
    let list: ClearList
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Environment(\.modelContext) private var modelContext
    @Query private var allLists: [ClearList]
    @State private var rules = ListRules()
    @State private var working = false
    @State private var errorText: String?

    private var canEdit: Bool { !list.isSharedRemotely || list.shareRole == "owner" }
    private var group: ClearList? { list.groupID.flatMap { id in allLists.first { $0.id == id && $0.isGroup } } }

    private var groupState: RulesGroupState {
        guard list.isGrouped, let group else { return .notInGroup }
        return list.followsGroupRules ? .following(groupName: group.name) : .customised(groupName: group.name)
    }

    var body: some View {
        ListRulesForm(rules: $rules, canEdit: canEdit, ownerName: ownerName, groupState: groupState, isWorking: working,
                      errorText: errorText,
                      onChange: { save($0) },
                      onCustomise: { save(list.rules) },
                      onReset: { reset() })
            .navigationTitle("List Rules")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .onAppear { rules = list.rules }
            .onChange(of: list.rulesRev) { rules = list.rules }
    }

    private var ownerName: String? {
        engine.members(of: list.id).first { $0.userId.lowercased() == list.shareOwnerId?.lowercased() }?.displayName
    }

    private func save(_ next: ListRules) {
        guard canEdit else { return }
        working = true
        errorText = nil
        Task {
            do { try await engine.setRules(next, for: list) } catch {
                errorText = error.localizedDescription
                rules = list.rules
            }
            rules = list.rules
            working = false
        }
    }

    private func reset() {
        guard canEdit, let group else { return }
        working = true
        errorText = nil
        Task {
            do { try await engine.resetRulesToGroup(list, groupRules: group.rules) } catch { errorText = error.localizedDescription }
            rules = list.rules
            working = false
        }
    }
}
