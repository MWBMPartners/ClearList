//
//  ViewsInboxHeadsUp.swift
//  Clearlist
//
//  The "Heads Up" group of the Smart Inbox sheet (S2-05): the proactive checks of `UtilitiesInboxChecks.swift` run on
//  this device's own trips, receipts, recipes and shopping lists. A heads-up is a suggestion with a link to the thing
//  it is about; it never books, pays, messages or invites, and a person can dismiss one (kept on this device by the
//  finding's id). It doesn't count toward the toolbar badge.
//
//  Identifiers: `inbox-headsup-<finding id>` (row), `inbox-headsup-open-<finding id>` and
//  `inbox-headsup-dismiss-<finding id>`.
//

import Foundation
import SwiftData
import SwiftUI

/// The findings a person has dismissed, by id, on this device.
nonisolated enum InboxHeadsUpDismissals {
    static let key = "inbox.headsUp.dismissed"
    /// Older ids drop off, so the list can't grow without end.
    static let limit = 200

    static func all(defaults: UserDefaults = .standard) -> Set<String> { Set(defaults.stringArray(forKey: key) ?? []) }

    static func dismiss(_ id: String, defaults: UserDefaults = .standard) {
        var ids = (defaults.stringArray(forKey: key) ?? []).filter { $0 != id }
        ids.append(id)
        defaults.set(Array(ids.suffix(limit)), forKey: key)
    }

    static func visible(_ findings: [InboxFinding], defaults: UserDefaults = .standard) -> [InboxFinding] {
        let hidden = all(defaults: defaults)
        return findings.filter { !hidden.contains($0.id) }
    }
}

/// Runs the checks on what this device holds. Cheap: a few fetches and pure rules.
@MainActor
enum InboxHeadsUp {
    static func findings(in context: ModelContext, now: Date = Date()) -> [InboxFinding] {
        let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        let receipts = (try? context.fetch(FetchDescriptor<Receipt>())) ?? []
        let recipes = (try? context.fetch(FetchDescriptor<Recipe>())) ?? []
        let input = InboxCheckInputBuilder.input(lists: lists, receipts: receipts, recipes: recipes, now: now)
        return InboxHeadsUpDismissals.visible(InboxChecks.run(input))
    }

    static func symbol(_ finding: InboxFinding) -> String {
        switch finding.check {
        case "overlap": return "calendar.badge.exclamationmark"
        case "arrival_gap": return "moon.stars"
        case "missing_segment": return "arrow.triangle.swap"
        case "duplicate_receipt", "receipt_total": return "receipt"
        default: return "fork.knife"
        }
    }

    static func openTitle(_ finding: InboxFinding) -> String {
        switch finding.link.kind {
        case "receipt": return "Open Receipt"
        case "recipe": return "Open Recipe"
        default: return "Open Trip"
        }
    }
}

struct InboxHeadsUpRow: View {
    let finding: InboxFinding
    /// False when there is nowhere to go (a recipe that isn't in a list).
    var canOpen = true
    let open: () -> Void
    let dismiss: () -> Void

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: InboxHeadsUp.symbol(finding))
                .appFont(size: 16)
                .foregroundStyle(finding.isUrgent ? Color.warningText : Color.secondary)
                .frame(width: 24)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 6) {
                Text(finding.message)
                    .appFont(size: 15)
                    .fixedSize(horizontal: false, vertical: true)
                if canOpen {
                    Button(InboxHeadsUp.openTitle(finding), action: open)
                        .appFont(size: 14, weight: .medium)
                        .buttonStyle(.borderless)
                        .frame(minHeight: 44, alignment: .leading)
                        .accessibilityIdentifier("inbox-headsup-open-\(finding.id)")
                }
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button("Dismiss", role: .destructive, action: dismiss)
                .accessibilityIdentifier("inbox-headsup-dismiss-\(finding.id)")
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("inbox-headsup-\(finding.id)")
    }
}
