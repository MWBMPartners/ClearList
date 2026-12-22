//
//  ViewsTripCopySheet.swift
//  Clearlist
//
//  Copying a finished trip (ClearList V2 P7-4, API_CONTRACT §18.5): a new first day and the parts to take, a preview of
//  what the copy holds and what stays behind, then Copy. One token per sheet, so Copy tapped twice makes one trip. The
//  copy is always the person's own. Only V2 screens open it. Words are OWNER REVIEW.
//
//  Identifiers: `trip-copy`, `trip-copy-start`, `trip-copy-part-<part>`, `trip-copy-preview`, `trip-copy-left-out`,
//  `trip-copy-references`, `trip-copy-go`, `trip-copy-open`, `trip-copy-close`.
//

import SwiftData
import SwiftUI

struct TripCopySheet: View {
    let rootID: UUID

    var body: some View {
        TripTreeReader(rootID: rootID) { lists in
            TripCopyContent(rootID: rootID, lists: lists)
        }
    }
}

private struct TripCopyContent: View {
    let rootID: UUID
    let lists: [ClearList]

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @AppStorage("clearlist.openListID") private var openListID = ""
    @State private var start = Calendar.current.date(byAdding: .day, value: 7, to: Date()) ?? Date()
    @State private var parts: Set<String> = Set(Self.allParts.map(\.0))
    /// Made once while the sheet is open: the copy's ids come from it.
    @State private var token = UUID()
    @State private var copied: ClearList?
    @State private var errorText: String?

    private static let allParts = [("plans", "Plans"), ("places", "Ideas"), ("lists", "Packing and other lists"),
                                   ("notes", "Notes on plans"), ("budget", "Budget")]

    private var root: ClearList? { lists.first { $0.id == rootID } }

    private func preview(_ root: ClearList) -> TripCopyPreview {
        let bills = TripBills.scope(of: root, in: lists)
            .reduce(0) { $0 + BillStores.store(for: $1, context: modelContext).bills(listID: $1.id).count }
        // An item's votes, for the count of what stays behind.
        var votes: [UUID: Int] = [:]
        for list in TripTree.tree(rootID: root.id, in: lists) {
            for item in TripPlanEdits.plans(of: list) {
                votes[item.id] = SharedVotes.shared.tally(itemID: item.id, listID: list.id).count
            }
        }
        return TripCopyWriter.preview(
            root, in: lists, newStartDay: TripTime.localDate(start, zone: .autoupdatingCurrent),
            parts: Self.allParts.map(\.0).filter(parts.contains), token: token,
            members: root.isSharedRemotely ? SharedListSyncEngine.shared.members(of: root.id).count : 0, bills: bills,
            votes: { votes[$0] ?? 0 })
    }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    if let copied {
                        doneSection(copied)
                    } else if let root {
                        content(root)
                    }
                    if let errorText {
                        Section { Text(errorText).foregroundStyle(Color.warningText) }
                    }
                }
                .styledRow()
            }
            .styledList()
            .accessibilityIdentifier("trip-copy")
            .navigationTitle("Copy Trip")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton(copied == nil ? "Cancel" : "Done", systemImage: copied == nil ? "xmark" : "checkmark") { dismiss() }.accessibilityIdentifier("trip-copy-close")
                }
            }
        }
        .appStyled()
    }

    private func doneSection(_ copy: ClearList) -> some View {
        Section {
            Label("Copied. “\(copy.name)” is on your Lists, just for you.", systemImage: "checkmark.circle.fill")
            Button {
                openListID = copy.id.uuidString.lowercased()
                dismiss()
            } label: {
                Text("Open the Copy").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            }
            .accessibilityIdentifier("trip-copy-open")
        }
    }

    @ViewBuilder
    private func content(_ root: ClearList) -> some View {
        let shown = preview(root)
        let result = shown.result
        Section {
            DatePicker("New first day", selection: $start, displayedComponents: .date)
                .accessibilityIdentifier("trip-copy-start")
        }
        Section {
            ForEach(Self.allParts, id: \.0) { part, title in
                Toggle(title, isOn: Binding(get: { parts.contains(part) },
                                            set: { if $0 { parts.insert(part) } else { parts.remove(part) } }))
                    .accessibilityIdentifier("trip-copy-part-\(part)")
            }
        } header: {
            StyleSectionTitle(title: "What to copy")
        }
        if result.status != "ok" {
            Section { Text("This trip can't be copied from that day.").foregroundStyle(Color.warningText) }
        } else {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    if let first = result.firstDay { Text(TripText.dayRange(first: first, last: result.lastDay)) }
                    let counts = TripCopyText.counts(result.counts)
                    Text(counts.isEmpty ? "The trip and its stops only." : counts.joined(separator: ", "))
                    Text("It's yours alone, even if this trip is shared.").appFont(size: 13).foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("trip-copy-preview")
            } header: {
                StyleSectionTitle(title: "The copy")
            }
            if !shown.namesWithReferences.isEmpty {
                Section {
                    ForEach(shown.namesWithReferences, id: \.id) { name in
                        Label(name.name, systemImage: "exclamationmark.triangle")
                    }
                } header: {
                    StyleSectionTitle(title: "Booking references in names")
                } footer: {
                    Text("These names still hold a booking reference. Rename them in the copy.").sectionNote()
                }
                .accessibilityIdentifier("trip-copy-references")
            }
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(result.leftOut.compactMap(TripCopyText.leftOut), id: \.self) { Text($0).appFont(size: 13) }
                    Text("Travellers, cancel-by dates and where-to-stay choices aren't copied.").appFont(size: 13)
                    if TripTree.tree(rootID: root.id, in: lists).contains(where: { ($0.budget ?? 0) > 0 }) {
                        Text("The older budget figure on this trip isn't copied.").appFont(size: 13)
                    }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("trip-copy-left-out")
            } header: {
                StyleSectionTitle(title: "Left behind")
            }
            Section {
                Button { copy(shown) } label: {
                    Text("Copy").appFont(size: 17, weight: .semibold).frame(maxWidth: .infinity, minHeight: 44)
                }
                .accessibilityIdentifier("trip-copy-go")
            }
        }
    }

    private func copy(_ preview: TripCopyPreview) {
        errorText = nil
        do {
            guard let made = try TripCopyWriter.write(preview.result, source: lists, context: modelContext) else {
                errorText = "This trip can't be copied."
                return
            }
            copied = made
            AccessibilityNotification.Announcement("Trip copied").post()
        } catch {
            errorText = "Couldn't save the copy."
        }
    }
}
