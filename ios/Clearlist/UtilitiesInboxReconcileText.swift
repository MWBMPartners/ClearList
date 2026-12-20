//
//  UtilitiesInboxReconcileText.swift
//  Clearlist
//
//  What the Smart Inbox sheet says about the reconciling actions (S2-04): "Updated", "Cancelled" and "Refund"
//  rows with a short before and after, the question a cancellation or a refund always asks, and the notes about
//  what was kept. No views here, so it can be tested.
//

import Foundation

nonisolated extension InboxSheetModel {
    static func fieldLabel(_ field: String) -> String {
        switch field {
        case "title": return "Title"
        case "starts_at": return "Starts"
        case "ends_at": return "Ends"
        case "start_date": return "Start Day"
        case "end_date": return "End Day"
        case "place": return "Place"
        case "total_minor": return "Total"
        default: return "Detail"
        }
    }

    /// The same in the middle of a sentence.
    private static func fieldPhrase(_ field: String) -> String {
        switch field {
        case "title": return "title"
        case "starts_at": return "start time"
        case "ends_at": return "end time"
        case "start_date": return "start day"
        case "end_date": return "end day"
        case "place": return "place"
        default: return "details"
        }
    }

    private static func shown(_ field: String, _ value: String?) -> String {
        guard let value else { return "None" }
        if field == "starts_at" || field == "ends_at" { return String(value.prefix(16)).replacingOccurrences(of: "T", with: " ") }
        return value
    }

    private static func amount(minor: Int, currency: String) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = currency
        var scale = 1.0
        for _ in 0..<max(0, formatter.maximumFractionDigits) { scale *= 10 }
        return (Double(minor) / scale).formatted(.currency(code: currency))
    }

    /// The question a proposed cancellation or refund asks: never filed on its own, so the person always answers it.
    static func reconcileQuestion(of action: InboxActionRow) -> String? {
        switch action.kind {
        case "trip.cancel_plans":
            let count = action.payload["plans"]?.array?.count ?? 0
            return count == 1 ? "Mark this plan as cancelled?" : "Mark these plans as cancelled?"
        case "receipt.refund": return "Add this refund to your receipt?"
        default: return nil
        }
    }

    static func reconcileFields(_ action: InboxActionRow, names: [String: String]) -> [InboxField] {
        let payload = action.payload
        var out: [InboxField] = []
        func add(_ id: String, _ label: String, _ value: String) { out.append(InboxField(id: id, label: label, value: value, isEditable: false)) }
        func name(_ plan: InboxJSON, fallback: String? = nil) -> String {
            let id = plan["id"]?.string?.lowercased() ?? ""
            return names[id] ?? fallback ?? "A plan"
        }
        switch action.kind {
        case "trip.update_plans":
            for (index, plan) in (payload["plans"]?.array ?? []).enumerated() {
                add("plans.\(index)", "Updated", name(plan))
                for change in plan["changes"]?.array ?? [] {
                    guard let field = change["field"]?.string else { continue }
                    add("plans.\(index).\(field)", fieldLabel(field),
                        "\(shown(field, change["from"]?.string)) \u{2192} \(shown(field, change["to"]?.string))")
                }
            }
        case "trip.cancel_plans":
            for (index, plan) in (payload["plans"]?.array ?? []).enumerated() {
                add("plans.\(index)", "Cancelled", name(plan, fallback: plan["title"]?.string))
            }
            if let minor = payload["refund"]?["amount_minor"]?.int, let currency = payload["refund"]?["currency"]?.string {
                add("refund", "Refund", amount(minor: minor, currency: currency))
            }
        case "receipt.refund":
            guard let minor = payload["amount_minor"]?.int, let currency = payload["currency"]?.string else { break }
            add("refund", "Refund", amount(minor: minor, currency: currency))
            if let day = payload["refunded_on"]?.string { add("refunded_on", "Date", day) }
            if let change = payload["changes"]?.array?.first, let from = change["from"]?.int, let to = change["to"]?.int {
                add("total", "Total", "\(amount(minor: from, currency: currency)) \u{2192} \(amount(minor: to, currency: currency))")
            }
        default:
            break
        }
        return out
    }

    /// Plain notes about what an apply left alone: "Kept your edit to the title of Hotel Avenida."
    static func reconcileNotes(_ report: InboxReconcileReport?, names: [String: String]) -> [String] {
        guard let report else { return [] }
        var notes: [String] = []
        if let review = report.review { notes.append(review) }
        for (plan, fields) in report.kept.sorted(by: { $0.key < $1.key }) {
            let label = names[plan] ?? "a plan"
            if fields == ["cancelled"] { notes.append("You've ticked \(label) as done, so it wasn't marked as cancelled.") }
            else { notes.append("Kept your edit to the \(fields.map(fieldPhrase).joined(separator: " and ")) of \(label).") }
        }
        if report.total == "kept" { notes.append("Kept your edit to the receipt total.") }
        if !report.missing.isEmpty && report.review == nil {
            notes.append(report.missing.count == 1 ? "1 item isn't on this device any more, so it was skipped."
                                                   : "\(report.missing.count) items aren't on this device any more, so they were skipped.")
        }
        return notes
    }
}

extension InboxReconcileReports {
    /// The action went back to review because its records are gone: confirming again can't help, so only Dismiss shows.
    static func holdsForReview(_ action: InboxActionRow, defaults: UserDefaults = .standard) -> Bool {
        action.state == "proposed" && InboxReconcileReports(defaults: defaults, scope: action.accountScope).report(for: action.id)?.review != nil
    }
}
