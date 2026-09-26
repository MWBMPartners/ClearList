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
    @State private var memberToDelete: HouseholdMember?

    private let accentColor = Color(hex: "#2DD4BF")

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
            "Delete \"\(memberToDelete?.name ?? "member")\"?",
            isPresented: Binding(
                get: { memberToDelete != nil },
                set: { if !$0 { memberToDelete = nil } }
            ),
            titleVisibility: .visible,
            presenting: memberToDelete
        ) { member in
            Button("Delete", role: .destructive) {
                modelContext.delete(member)
                memberToDelete = nil
            }
            Button("Cancel", role: .cancel) { memberToDelete = nil }
        } message: { _ in
            Text("They'll be removed from your household. This can't be undone.")
        }
        .task {
            ensureCurrentUserExists()
        }
    }

    // MARK: Members List

    private var membersList: some View {
        List {
            ForEach(members) { member in
                HStack(spacing: 14) {
                    Text(member.emoji)
                        .font(.system(size: 32))
                        .frame(width: 44, height: 44)
                        .background(
                            Color(hex: member.colorHex).opacity(0.15),
                            in: Circle()
                        )

                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text(member.name)
                                .font(.system(size: 16, weight: .semibold))
                            if member.isCurrentUser {
                                Text("You")
                                    .font(.system(size: 12, weight: .medium))
                                    .foregroundStyle(.white)
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 2)
                                    .background(accentColor, in: Capsule())
                            }
                        }
                        Text("Member since \(member.createdAt.formatted(date: .abbreviated, time: .omitted))")
                            .font(.system(size: 13))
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
                            memberToDelete = member
                        } label: {
                            Label("Delete", systemImage: "trash")
                        }
                        .tint(.red)
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 16) {
            Spacer()
            Image(systemName: "person.3.fill")
                .font(.system(size: 48))
                .foregroundStyle(accentColor.opacity(0.6))
            Text("Household Members")
                .font(.system(size: 20, weight: .bold))
            Text("Track who does the shopping\nand compare spending per person.")
                .font(.system(size: 15))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Spacer()
            Spacer()
        }
    }

    // MARK: Auto-Create Current User

    private func ensureCurrentUserExists() {
        guard !members.contains(where: { $0.isCurrentUser }) else { return }
        let me = HouseholdMember(
            name: "You",
            emoji: "🧑",
            colorHex: "#2DD4BF",
            isCurrentUser: true
        )
        modelContext.insert(me)
    }
}

// MARK: - Add Household Member Sheet

private struct AddHouseholdMemberSheet: View {

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var name = ""
    @State private var emoji = "🧑"
    @State private var selectedColorHex = "#FF6B6B"

    private let emojiOptions = ["👨", "👩", "🧑", "👦", "👧", "🧓", "👴", "👵", "🧒"]

    var body: some View {
        NavigationStack {
            Form {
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
                                    .font(.system(size: 32))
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
                        }
                    }
                }

                Section("Color") {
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
                                                .font(.system(size: 14, weight: .bold))
                                                .foregroundStyle(.white)
                                        }
                                    }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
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
