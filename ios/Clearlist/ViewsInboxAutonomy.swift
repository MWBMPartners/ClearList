//
//  ViewsInboxAutonomy.swift
//  Clearlist
//
//  Settings ▸ Smart Inbox, with ClearList V2 on: how much ClearList does with each type of item (API_CONTRACT §15.5;
//  a level is a limit, not a switch) and forgetting what this device has learned about where things go. The levels
//  row shows only where the server answers it.
//
//  Identifiers: `inbox-levels-link`, `inbox-level-<type>`, `inbox-levels-note`, `inbox-forget-learned`.
//

import SwiftUI

struct InboxChoiceSettingsRows: View {
    var store: InboxStore = .shared

    @State private var levels: [InboxAutonomy] = []
    @State private var confirmForget = false
    @State private var forgotten = false

    var body: some View {
        Group {
            if !levels.isEmpty {
                NavigationLink {
                    Pushed { InboxLevelsView(store: store, levels: $levels) }
                } label: {
                    Label("How Much ClearList Does", systemImage: "slider.horizontal.3")
                }
                .accessibilityIdentifier("inbox-levels-link")
            }
            // OWNER REVIEW.
            Button { confirmForget = true } label: {
                Label(forgotten ? "Forgotten" : "Forget What You've Learned", systemImage: "arrow.counterclockwise")
            }
            .disabled(forgotten)
            .accessibilityIdentifier("inbox-forget-learned")
            .confirmationDialog("Forget What You've Learned?", isPresented: $confirmForget, titleVisibility: .visible) {
                Button("Forget", role: .destructive) {
                    store.forgetLearning()
                    forgotten = true
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("ClearList stops suggesting places from your earlier choices. They are kept only on this iPhone.")
            }
        }
        // Read only where choosing is possible: the server answers `destinations` on the inbox state.
        .task(id: store.canChoose) { levels = await store.levelRows() }
    }
}

private struct InboxLevelsView: View {
    let store: InboxStore
    @Binding var levels: [InboxAutonomy]
    @State private var message: String?

    var body: some View {
        List {
            Section {
                ForEach(levels) { row in
                    Picker(InboxDestinationText.typeLabel(row.type), selection: binding(row)) {
                        ForEach(choices(row), id: \.self) { Text(InboxDestinationText.levelLabel($0.isEmpty ? nil : $0, type: row.type)).tag($0) }
                    }
                    .accessibilityIdentifier("inbox-level-\(row.type)")
                }
            } footer: {
                Group {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(InboxDestinationText.levelsNote)
                        if let message { Text(message).foregroundStyle(Color.warningText) }
                    }
                    .accessibilityIdentifier("inbox-levels-note")
                }
                .sectionNote()
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle("How Much It Does")
        .inlineTitle()
    }

    /// "File by itself" only where the server says it can. Receipts and recipes do unless they are to ask.
    private func choices(_ row: InboxAutonomy) -> [String] {
        guard InboxSelfFiling.types.values.contains(row.type) else { return ["", "ask", "suggest"] + (row.canFile || row.level == "auto" ? ["auto"] : []) }
        return ["", "ask"] + (row.level.map { ["", "ask"].contains($0) ? [] : [$0] } ?? [])
    }

    private func binding(_ row: InboxAutonomy) -> Binding<String> {
        Binding(get: { levels.first { $0.type == row.type }?.level ?? "" }, set: { value in
            Task {
                do {
                    levels = try await store.api.setAutonomy(type: row.type, level: value.isEmpty ? nil : value)
                    message = nil
                } catch {
                    message = "ClearList couldn't save that. Check your connection and try again."
                }
            }
        })
    }
}
