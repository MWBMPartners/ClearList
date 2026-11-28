//
//  ViewsBillShareAmongSheet.swift
//  Clearlist
//
//  Share Among (holiday plan M7, docs/plans/designs/M7-bills.md §5.5): a manager picks the people a line is
//  split between, evenly. The claiming-for person starts chosen; Share needs at least one.
//

import SwiftUI

struct BillShareAmongSheet: View {
    let lineName: String
    /// Everyone on the bill, with their names.
    let people: [(id: UUID, name: String, isGuest: Bool)]
    /// People who said they had none of this line (M9.10): a caption; choosing them is allowed.
    var hadNone: Set<UUID> = []
    let preselected: UUID?
    /// Where a refusal that arrives while the sheet is up is explained.
    var refusals: (listID: UUID?, billID: UUID?) = (nil, nil)
    let onShare: ([UUID]) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var chosen: Set<UUID> = []

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(people, id: \.id) { person in
                        Button {
                            if chosen.contains(person.id) { chosen.remove(person.id) } else { chosen.insert(person.id) }
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(person.name)
                                        .font(.app(.body))
                                        .foregroundStyle(Theme.current.text)
                                    if hadNone.contains(person.id) {
                                        Text("Didn't have any")
                                            .font(.app(.caption))
                                            .foregroundStyle(Theme.current.textSecondary)
                                    }
                                }
                                if person.isGuest { GuestBadge() }
                                Spacer()
                                if chosen.contains(person.id) {
                                    Image(systemName: "checkmark").foregroundStyle(Theme.current.accent)
                                }
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .combine)
                        .accessibilityAddTraits(chosen.contains(person.id) ? [.isButton, .isSelected] : .isButton)
                        .accessibilityIdentifier("bill-share-among-\(person.name)")
                    }
                } header: {
                    Text(lineName)
                } footer: {
                    Text("Split evenly between the people you choose.")
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Share Among")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Share") {
                        onShare(people.map(\.id).filter(chosen.contains))
                        dismiss()
                    }
                    .fontWeight(.semibold)
                    .disabled(chosen.isEmpty)
                    .accessibilityIdentifier("bill-share-confirm")
                }
            }
            .onAppear { if chosen.isEmpty, let preselected { chosen = [preselected] } }
        }
        .presentationDetents([.medium, .large])
        .billRefusalAlert(listID: refusals.listID, billID: refusals.billID)
    }
}

/// The small "Guest" mark beside a guest's name.
struct GuestBadge: View {
    var body: some View {
        Text("Guest")
            .font(.app(.caption))
            .foregroundStyle(Theme.current.textSecondary)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(Theme.current.field, in: Capsule())
    }
}
