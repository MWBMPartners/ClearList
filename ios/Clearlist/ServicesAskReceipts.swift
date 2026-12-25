//
//  ServicesAskReceipts.swift
//  Clearlist
//
//  What Home shows for words about receipts (the owner, 25 December 2026): `ReceiptSearch` reads them on this device and
//  the answer is the receipts' own information, never a photo (none is kept). Nothing is sent and no AI is used.
//  Words are OWNER REVIEW. Android: `AskReceipts.kt`.
//

import Foundation
import SwiftData

/// Receipts opened from somewhere else: searched for some words, or at one receipt.
struct ReceiptsOpening: Identifiable {
    let id = UUID()
    var search = ""
    var receipt: UUID?
}

extension Receipt {
    /// What it says, for `ReceiptSearch`.
    var record: ReceiptSearch.Record {
        ReceiptSearch.Record(id: id.uuidString.lowercased(), store: storeName, address: storeAddress, payment: paymentMethod, notes: notes,
                             day: TripTime.localDate(receiptDate, zone: .current), total: ReceiptAmount.sanitized(total) ?? 0,
                             lines: orderedItems.map { .init(name: $0.name, quantity: $0.safeQuantity, total: ReceiptAmount.sanitized($0.totalPrice) ?? 0) })
    }
}

@MainActor
struct AskReceipts {
    let actions: AskActions

    struct Found {
        var card: AskCommandCard
        /// The Receipts page itself is what was asked for.
        var opens = false
    }

    /// nil when it isn't about receipts, or Ask ClearList may know better.
    func result(for text: String, askAvailable: Bool) -> Found? {
        guard let today = ReceiptSearch.Day(iso: TripTime.localDate(actions.now(), zone: .current)),
              let question = ReceiptSearch.read(text, today: today, firstWeekday: Calendar.current.firstWeekday) else { return nil }
        let stored = ((try? actions.context.fetch(FetchDescriptor<Receipt>(sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]))) ?? [])
            .filter { ListViewSafety.isAvailable($0, in: actions.context) }
        let receipts = Dictionary(stored.map { (AskActions.id($0.id), $0) }, uniquingKeysWith: { first, _ in first })
        guard let answer = ReceiptSearch.answer(question, from: stored.map(\.record)) else { return nil }
        let about = Self.about(question, answer)
        let all = AskCommandCard.Button(title: "Open Receipts", press: .receipts(ReceiptsOpening(search: question.words.joined(separator: " "))))

        switch answer {
        case .page:
            return Found(card: AskCommandCard(title: "Opened Receipts"), opens: true)
        case .nothing(let known):
            if !known, askAvailable, !question.saysReceipt { return nil }
            return Found(card: AskCommandCard(title: "No receipts\(about)", buttons: [all]))
        case .found(let ids):
            let found = ids.compactMap { receipts[$0] }
            guard let first = found.first else { return nil }
            if found.count == 1 { return Found(card: Self.card(first)) }
            return Found(card: AskCommandCard(title: "\(found.count) receipts\(about)", rows: Self.rows(found), buttons: [all]))
        case .spent(let total, let ids, let items):
            let found = ids.compactMap { receipts[$0] }
            let counted = found.count == 1 ? "On 1 receipt" : "Added up from \(found.count) receipts"
            // What was counted, when it was only some lines: "milk" is also in "Milk Chocolate".
            let rows = items.isEmpty ? Self.rows(found) : Self.rows(items) + Self.rows(found)
            return Found(card: AskCommandCard(title: "\(total.asCurrency) spent\(about)", rows: [.init(text: counted)] + rows, buttons: [all]))
        case .bought(let lines, let ids):
            return Found(card: AskCommandCard(title: "Bought\(about)", rows: [.init(text: "From \(ids.count) receipts")] + Self.rows(lines), buttons: [all]))
        case .line(let line, let id):
            guard let receipt = receipts[id] else { return nil }
            let day = Self.day(receipt)
            let title = question.kind == .price ? "\(line.name): \(line.each.asCurrency)" : "\(line.name), last bought on \(day)"
            var rows: [AskCommandCard.Row] = []
            if line.quantity > 1 { rows.append(.init(text: "\(line.quantity) × \(line.each.asCurrency)", amount: line.total.asCurrency)) }
            else if question.kind != .price { rows.append(.init(text: "It cost", amount: line.total.asCurrency)) }
            rows.append(.init(text: "\(receipt.storeName), \(day)", receiptID: receipt.id))
            return Found(card: AskCommandCard(title: title, rows: rows, buttons: [
                .init(title: "Open Receipt", press: .receipts(ReceiptsOpening(receipt: receipt.id)), prominent: true),
            ]))
        }
    }

    /// " at “tesco” in November 2026".
    private static func about(_ question: ReceiptSearch.Question, _ answer: ReceiptSearch.Answer) -> String {
        func quoted(_ words: [String]) -> String { "\u{201C}\(words.joined(separator: " "))\u{201D}" }
        var text = ""
        if !question.any.isEmpty {
            // Where the words didn't say which, what was found does: a shop's receipts, or some lines of them.
            let word = switch answer {
            case .spent(_, _, let items): items.isEmpty ? "at" : "on"
            case .bought: "at"
            default: "for"
            }
            text += " \(word) \(quoted(question.any))"
        }
        if !question.item.isEmpty { text += " \(question.kind == .spent ? "on" : "for") \(quoted(question.item))" }
        if !question.store.isEmpty { text += " at \(quoted(question.store))" }
        return text + (question.span.map { " \($0.words)" } ?? "")
    }

    private static func day(_ receipt: Receipt) -> String { receipt.receiptDate.formatted(.dateTime.day().month(.wide).year()) }

    private static func rows(_ receipts: [Receipt]) -> [AskCommandCard.Row] {
        limited(receipts.map { .init(text: "\($0.storeName), \(day($0))", amount: $0.total.asCurrency, receiptID: $0.id) })
    }

    private static func rows(_ lines: [ReceiptSearch.Line]) -> [AskCommandCard.Row] {
        limited(lines.map { .init(text: $0.quantity > 1 ? "\($0.quantity) × \($0.name)" : $0.name, amount: $0.total.asCurrency) })
    }

    private static func limited(_ rows: [AskCommandCard.Row]) -> [AskCommandCard.Row] {
        rows.count <= AskCommands.rowLimit ? rows
            : Array(rows.prefix(AskCommands.rowLimit)) + [.init(text: "and \(rows.count - AskCommands.rowLimit) more")]
    }

    /// Everything one receipt says.
    private static func card(_ receipt: Receipt) -> AskCommandCard {
        let record = receipt.record
        var rows = Self.rows(record.lines)
        if let subtotal = ReceiptAmount.sanitized(receipt.subtotal) { rows.append(.init(text: "Subtotal", amount: subtotal.asCurrency)) }
        if let tax = ReceiptAmount.sanitized(receipt.tax) { rows.append(.init(text: "Tax/VAT", amount: tax.asCurrency)) }
        rows.append(.init(text: "Total", amount: record.total.asCurrency))
        for (label, text) in [("Paid with", receipt.paymentMethod), ("Address", receipt.storeAddress), ("Notes", receipt.notes)] {
            if let text, !text.isEmpty { rows.append(.init(text: "\(label): \(text)")) }
        }
        return AskCommandCard(title: "\(receipt.storeName), \(day(receipt))", rows: rows, buttons: [
            .init(title: "Open Receipt", press: .receipts(ReceiptsOpening(receipt: receipt.id)), prominent: true),
        ])
    }
}
