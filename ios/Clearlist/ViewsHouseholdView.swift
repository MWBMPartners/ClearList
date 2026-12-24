//
//  ViewsHouseholdView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData

// MARK: - Household View

struct HouseholdView: View {

    @Environment(\.modelContext) private var modelContext
    @Query(sort: \HouseholdMember.createdAt) private var members: [HouseholdMember]

    @State private var showAddSheet = false
    /// Plain values, not the model: iCloud can delete the member on another
    /// device while the dialog is open, and a deleted model must not be read.
    @State private var memberToDelete: PendingMemberDeletion?

    var body: some View {
        Group {
            if members.isEmpty {
                emptyState
            } else {
                membersList
            }
        }
        .navigationTitle("Household")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            #if canImport(UIKit)
            ToolbarItem(placement: .topBarTrailing) {
                Button { showAddSheet = true } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add Member")
            }
            #else
            ToolbarItem(placement: .automatic) {
                Button { showAddSheet = true } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add Member")
            }
            #endif
        }
        .sheet(isPresented: $showAddSheet) {
            AddHouseholdMemberSheet()
        }
        .confirmationDialog(
            "Delete “\(memberToDelete?.name ?? "member")”?",
            isPresented: Binding(
                get: { memberToDelete != nil },
                set: { if !$0 { memberToDelete = nil } }
            ),
            titleVisibility: .visible,
            presenting: memberToDelete
        ) { pending in
            Button("Delete", role: .destructive) {
                PendingMemberDeletion.delete(pending, in: modelContext)
                memberToDelete = nil
            }
            Button("Cancel", role: .cancel) { memberToDelete = nil }
        } message: { _ in
            Text("They'll be removed from your household. This can't be undone.")
        }
        .task {
            try? HouseholdMember.ensureSingleCurrentUser(in: modelContext)
        }
    }

    // MARK: Members List

    private var membersList: some View {
        List {
            Group {
                // By persistent id: an iCloud merge can briefly hold two rows that
                // share a UUID, and duplicate ForEach ids are undefined in a List.
                ForEach(members, id: \.persistentModelID) { member in
                    HStack(spacing: 14) {
                        Text(member.emoji)
                            .font(.app(size: 32))
                            .frame(width: 44, height: 44)
                            .background(
                                Color(hex: member.colorHex).opacity(0.15),
                                in: Circle()
                            )
    
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 6) {
                                Text(member.name)
                                    .appFont(size: 16, weight: .semibold)
                                if member.isCurrentUser {
                                    Text("You")
                                        .appFont(size: 12, weight: .medium)
                                        .foregroundStyle(Theme.current.onAccentFill)
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 2)
                                        .background(Theme.current.accentFill, in: Capsule())
                                }
                            }
                            Text("Member since \(member.createdAt.formatted(date: .abbreviated, time: .omitted))")
                                .appFont(size: 13)
                                .foregroundStyle(.secondary)
                        }
    
                        Spacer()
    
                        Circle()
                            .fill(Color(hex: member.colorHex))
                            .frame(width: 14, height: 14)
                    }
                    .padding(.vertical, 4)
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        if !member.isCurrentUser {
                            Button {
                                memberToDelete = PendingMemberDeletion(id: member.id, name: member.name)
                            } label: {
                                Label("Delete", systemImage: "trash")
                            }
                            .tint(.red)
                        }
                    }
                }
            }
            .styledRow()
        }
        .styledList()
        .listStyle(.insetGrouped)
    }

    // MARK: Empty State

    private var emptyState: some View {
        ContentUnavailableView("No Household Members", systemImage: "person.3.fill",
                               description: Text("Track who does the shopping and compare spending per person."))
    }
}

// MARK: - Pending Deletion

/// What the delete dialog needs, captured when it opens.
struct PendingMemberDeletion: Equatable {
    let id: UUID
    let name: String

    /// Deletes whatever members still carry the id (none if iCloud already
    /// removed it); never the current user.
    @MainActor
    static func delete(_ pending: PendingMemberDeletion, in context: ModelContext) {
        let id = pending.id
        let matches = (try? context.fetch(FetchDescriptor<HouseholdMember>(
            predicate: #Predicate { $0.id == id }
        ))) ?? []
        for member in matches where !member.isCurrentUser && !member.isDeleted {
            context.delete(member)
        }
    }
}

// MARK: - Add Household Member Sheet

private struct AddHouseholdMemberSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Environment(\.self) private var environment

    @State private var name = ""
    @State private var emoji = "🧑"
    @State private var selectedColorHex = "#FF6B6B"

    private let emojiOptions = ["👨", "👩", "🧑", "👦", "👧", "🧓", "👴", "👵", "🧒"]

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section("Name") {
                        TextField("Member name", text: $name)
                    }
    
                    Section("Avatar") {
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 5), spacing: 12) {
                            ForEach(emojiOptions, id: \.self) { e in
                                Button {
                                    emoji = e
                                } label: {
                                    Text(e)
                                        .font(.app(size: 32))
                                        .frame(width: 48, height: 48)
                                        .background(
                                            emoji == e ? Color(hex: selectedColorHex).opacity(0.2) : Color.clear,
                                            in: Circle()
                                        )
                                        .overlay(
                                            Circle().stroke(
                                                emoji == e ? Color(hex: selectedColorHex) : Color.clear,
                                                lineWidth: 2
                                            )
                                        )
                                }
                                .buttonStyle(.plain)
                                .accessibilityAddTraits(emoji == e ? .isSelected : [])
                            }
                        }
                    }

                    Section("Colour") {
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 5), spacing: 12) {
                            ForEach(HouseholdMember.memberColors, id: \.hex) { item in
                                Button {
                                    selectedColorHex = item.hex
                                } label: {
                                    Circle()
                                        .fill(Color(hex: item.hex))
                                        .frame(width: 36, height: 36)
                                        .overlay(
                                            Circle().stroke(
                                                selectedColorHex == item.hex ? Color.primary.opacity(0.5) : Color.clear,
                                                lineWidth: 2.5
                                            )
                                        )
                                        .overlay {
                                            if selectedColorHex == item.hex {
                                                Image(systemName: "checkmark")
                                                    .font(.app(size: 14, weight: .bold))
                                                    .foregroundStyle(Color(hex: item.hex).textOnFill(in: environment))
                                            }
                                        }
                                        .frame(minWidth: 44, minHeight: 44)
                                        .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel(item.label)
                                .accessibilityAddTraits(selectedColorHex == item.hex ? .isSelected : [])
                                // The grid keeps its rows 36 pt tall; each tap target reaches 4 pt past its circle.
                                .padding(.vertical, -4)
                            }
                        }
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Add Member")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") { saveMember() }
                        .disabled(name.isEmpty)
                }
            }
        }
    }

    private func saveMember() {
        let member = HouseholdMember(
            name: name,
            emoji: emoji,
            colorHex: selectedColorHex,
            isCurrentUser: false
        )
        modelContext.insert(member)
        // A row's identity changes at its first save: left to the autosave, that rebuilds the row seconds later and closes a swipe on it.
        try? modelContext.save()
        dismiss()
    }
}

// MARK: - Preview

#Preview("Household") {
    NavigationStack {
        HouseholdView()
    }
    .modelContainer(.preview)
}
