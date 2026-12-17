//
//  ViewsInboxReconcile.swift
//  Clearlist
//
//  The body of a reconciling action's card in the Smart Inbox sheet (S2-04): "Updated", "Cancelled" or "Refund"
//  rows with a short before and after, the question a cancellation or refund always asks, and the notes about
//  what was kept. The words are in `UtilitiesInboxReconcileText.swift`.
//
//  Identifiers (`<id>` is the lower-case action id): `inbox-question-<id>`, `inbox-reconcile-note-<id>-<n>`.
//

import SwiftData
import SwiftUI

struct InboxReconcileDetail: View {
    let action: InboxActionRow
    let id: String

    @Environment(\.modelContext) private var modelContext

    /// The plans' names as they are on this device, by id.
    private var names: [String: String] {
        let ids = (action.payload["plans"]?.array ?? []).compactMap { $0["id"]?.string.flatMap { UUID(uuidString: $0) } }
        guard !ids.isEmpty else { return [:] }
        let items = (try? modelContext.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { ids.contains($0.id) }))) ?? []
        return Dictionary(items.map { ($0.id.uuidString.lowercased(), $0.name) }, uniquingKeysWith: { first, _ in first })
    }

    var body: some View {
        let names = names
        let report = InboxReconcileReports(defaults: .standard, scope: action.accountScope).report(for: action.id)
        VStack(alignment: .leading, spacing: 8) {
            ForEach(InboxSheetModel.fields(action, names: names)) { field in
                HStack(alignment: .firstTextBaseline) {
                    Text(field.label).appFont(size: 13).foregroundStyle(.secondary)
                    Spacer(minLength: 8)
                    Text(field.value).appFont(size: 15).multilineTextAlignment(.trailing).fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityElement(children: .combine)
            }
            if action.state == "proposed", let question = InboxSheetModel.reconcileQuestion(of: action) {
                Text(question)
                    .appFont(size: 15, weight: .semibold)
                    .accessibilityIdentifier("inbox-question-\(id)")
            }
            ForEach(Array(InboxSheetModel.reconcileNotes(report, names: names).enumerated()), id: \.offset) { index, note in
                Text(note)
                    .appFont(size: 13)
                    .foregroundStyle(Color.warningText)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("inbox-reconcile-note-\(id)-\(index)")
            }
        }
    }
}
