//
//  ViewsShareOutSheet.swift
//  Clearlist
//
//  Divides a list's open items between people in one go: pick who's helping,
//  how to divide (by aisle or evenly), check the preview, share out. Items
//  someone already has stay theirs unless the user says otherwise.
//

import SwiftUI
import SwiftData
import Combine

struct ShareOutSheet: View {
    let list: ClearList
    /// Everyone items can go to (see `ListAssignments.people`), the user first.
    let people: [AssignablePerson]
    /// Gives each item its person; the caller applies and syncs it.
    let onShareOut: ([UUID: AssignablePerson]) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var deselectedIDs: Set<String> = []
    @State private var strategy: ShareOutStrategy = .byCategory
    @State private var keepsClaims = true
    @State private var showAddPerson = false
    @State private var newPersonName = ""

    private var helpers: [AssignablePerson] { people.filter { !deselectedIDs.contains($0.id) } }
    private var openItems: [ListItem] { Self.openItems(of: list) }
    private var claimedItems: [ListItem] { openItems.filter { $0.assigneeKey != nil } }
    private var itemsToShare: [ListItem] { keepsClaims ? openItems.filter { $0.assigneeKey == nil } : openItems }

    /// What Share Out divides: each item still to get once, never a collected or
    /// crossed-out one (`ListItem.isOpen`).
    static func openItems(of list: ClearList) -> [ListItem] {
        ListViewSafety.uniqueByID(list.items).filter(\.isOpen)
    }

    private var plan: [UUID: AssignablePerson] {
        guard helpers.count >= 2 else { return [:] }
        return ListAssignments.shareOut(
            itemsToShare, among: helpers, keeping: keepsClaims ? claimedItems : [], strategy: strategy,
            aisleOrder: ShoppingItemOrdering.preferredOrder(storeLayout: list.storeLayout, learned: nil))
    }

    var body: some View {
        Group {
            // iCloud or a collaborator can delete the list while this sheet is open.
            if ListViewSafety.isAvailable(list, in: modelContext) {
                content
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(list, in: modelContext) { dismiss() }
        }
    }

    private var content: some View {
        let plan = plan
        return NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    peopleSection
                    if helpers.count >= 2 {
                        strategySection
                        if !claimedItems.isEmpty { keepClaimsToggle }
                        previewSection(plan)
                    }
                }
                .padding(20)
            }
            .background(Theme.current.canvas)
            .navigationTitle("Share Out")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
            }
            .safeAreaInset(edge: .bottom) {
                Button {
                    guard ListViewSafety.isAvailable(list, in: modelContext), !list.isSharedViewer else { dismiss(); return }
                    onShareOut(plan)
                    dismiss()
                } label: {
                    Label {
                        plan.isEmpty ? Text("Share Out") : Text("Share Out ^[\(plan.count) Item](inflect: true)")
                    } icon: {
                        Image(systemName: "person.2.fill")
                    }
                    .accentButton(color: AppTheme.brand)
                }
                .buttonStyle(.plain)
                .disabled(plan.isEmpty)
                .padding(.horizontal, 20)
                .padding(.bottom, 8)
            }
            .alert("Add Someone", isPresented: $showAddPerson) {
                TextField("Name", text: $newPersonName)
                Button("Add") {
                    _ = ListAssignments.addPerson(named: newPersonName, to: people, in: modelContext)
                    newPersonName = ""
                }
                Button("Cancel", role: .cancel) { newPersonName = "" }
            } message: {
                Text("For someone without ClearList, like a child. Everyone on the list sees the name.")
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }

    // MARK: People

    private var peopleSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Who's helping?")
                .appFont(size: 17, weight: .semibold)
                .accessibilityAddTraits(.isHeader)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: 12)], spacing: 12) {
                ForEach(people) { person in
                    personCard(person)
                }
                Button { showAddPerson = true } label: {
                    VStack(spacing: 6) {
                        Image(systemName: "person.badge.plus")
                            .font(.app(size: 22))
                            .frame(width: 40, height: 40)
                        Text("Add Someone")
                            .appFont(size: 13, weight: .medium)
                    }
                    .foregroundStyle(AppTheme.brand)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 12)
                    .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                }
                .buttonStyle(.plain)
            }
            if helpers.count < 2 {
                Text("Choose at least two people.")
                    .font(.app(.caption))
                    .foregroundStyle(Color.warningText)
            }
        }
    }

    private func personCard(_ person: AssignablePerson) -> some View {
        let isSelected = !deselectedIDs.contains(person.id)
        let color = Color(hex: person.colorHex)
        return Button {
            if isSelected { deselectedIDs.insert(person.id) } else { deselectedIDs.remove(person.id) }
        } label: {
            VStack(spacing: 6) {
                PersonAvatar(person: person, size: 40)
                Text(person.displayName)
                    .appFont(size: 13, weight: .medium)
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .background(isSelected ? color.opacity(0.12) : Theme.current.surface,
                        in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(isSelected ? color : Color.systemGray4, lineWidth: isSelected ? 2 : 1)
            )
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    // MARK: How

    private var strategySection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("How?")
                .appFont(size: 17, weight: .semibold)
                .accessibilityAddTraits(.isHeader)
            Picker("How", selection: $strategy) {
                ForEach(ShareOutStrategy.allCases) { option in
                    Text(option.displayName(for: list.listType)).tag(option)
                }
            }
            .pickerStyle(.segmented)
            Text(strategy.description(for: list.listType))
                .font(.app(.caption))
                .foregroundStyle(.secondary)
        }
    }

    private var keepClaimsToggle: some View {
        Toggle(isOn: $keepsClaims) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Keep what people already have")
                    .appFont(size: 15, weight: .medium)
                Text(claimedItems.count == 1 ? "1 item is already someone's" : "\(claimedItems.count) items are already someone's")
                    .font(.app(.caption))
                    .foregroundStyle(.secondary)
            }
        }
        .tint(AppTheme.brand)
        .padding(14)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    // MARK: Preview

    private func previewSection(_ plan: [UUID: AssignablePerson]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Preview")
                .appFont(size: 17, weight: .semibold)
                .accessibilityAddTraits(.isHeader)
            if plan.isEmpty {
                Text("Nothing left to share out: every open item is already someone's.")
                    .font(.app(.subheadline))
                    .foregroundStyle(.secondary)
            }
            ForEach(helpers) { person in
                let items = itemsToShare.filter { plan[$0.id]?.id == person.id }
                let kept = keepsClaims ? claimedItems.filter { $0.assigneeKey == person.id }.count : 0
                HStack(spacing: 10) {
                    PersonAvatar(person: person, size: 30)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(person.displayName)
                            .appFont(size: 15, weight: .medium)
                        if !items.isEmpty {
                            Text(items.prefix(8).map(\.emoji).joined(separator: " "))
                                .appFont(size: 13)
                                .lineLimit(1)
                        }
                    }
                    Spacer()
                    (kept > 0 ? Text("^[\(items.count) new item](inflect: true), \(kept) kept") : Text("^[\(items.count) item](inflect: true)"))
                        .appFont(size: 13, weight: .medium)
                        .foregroundStyle(.secondary)
                }
                .padding(12)
                .background(Color(hex: person.colorHex).opacity(0.08),
                            in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }
        }
    }
}

// MARK: - Person Avatar

/// A person's initial on their colour; the user gets a person glyph.
struct PersonAvatar: View {
    let person: AssignablePerson
    var size: CGFloat = 28

    var body: some View {
        ZStack {
            Circle().fill(Color(hex: person.colorHex))
            if person.isMe {
                Image(systemName: "person.fill")
                    .font(.app(size: size * 0.48, weight: .semibold))
            } else {
                Text(person.initial)
                    .font(.app(size: size * 0.46, weight: .bold, design: .rounded))
            }
        }
        .foregroundStyle(.white)
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

#Preview("Share Out") {
    ShareOutSheet(
        list: ClearList(name: "Party", emoji: "🎉", listType: .grocery, accentColorHex: "#FF2D55"),
        people: [
            AssignablePerson(name: "You", userID: nil, colorHex: "#5856D6", isMe: true),
            AssignablePerson(name: "Sam", userID: nil, colorHex: "#FF6B6B", isMe: false),
        ],
        onShareOut: { _ in }
    )
    .modelContainer(.preview)
}
