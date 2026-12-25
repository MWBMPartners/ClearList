//
//  ReceiptSearchTests.swift
//  ClearlistTests
//
//  Receipts found by what they say: the shared cases (ReceiptSearchVectors.json, which Android runs too).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@Suite struct ReceiptSearchTests {
    static let vectors: [String: Any] = {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("ReceiptSearchVectors.json")
        return (try? JSONSerialization.jsonObject(with: Data(contentsOf: url))) as? [String: Any] ?? [:]
    }()

    static let records: [ReceiptSearch.Record] = (vectors["receipts"] as? [[String: Any]] ?? []).map { receipt in
        func text(_ key: String) -> String { receipt[key] as? String ?? "" }
        return ReceiptSearch.Record(id: text("id"), store: text("store"), address: receipt["address"] as? String, payment: receipt["payment"] as? String,
                                    notes: receipt["notes"] as? String, day: text("day"), total: receipt["total"] as? Double ?? 0,
                                    lines: (receipt["lines"] as? [[Any]] ?? []).map {
                                        .init(name: $0[0] as? String ?? "", quantity: $0[1] as? Int ?? 1, total: ($0[2] as? NSNumber)?.doubleValue ?? 0)
                                    })
    }

    @Test func everySharedCase() throws {
        let today = try #require(ReceiptSearch.Day(iso: Self.vectors["today"] as? String ?? ""))
        let cases = try #require(Self.vectors["cases"] as? [[String: Any]])
        #expect(cases.count > 80 && Self.records.count == 6)
        for one in cases {
            let typed = one["text"] as? String ?? ""
            let question = ReceiptSearch.read(typed, today: today, firstWeekday: Self.vectors["firstWeekday"] as? Int ?? 2)
            let answer = question.flatMap { ReceiptSearch.answer($0, from: Self.records.reversed()) }
            #expect(Self.shown(answer) == Self.wanted(one["answer"] as? [String: Any]), "\(typed)")
            #expect((answer == nil ? nil : question?.span?.words) == one["span"] as? String, "\(typed): the days")
        }
    }

    @Test func thePageSearchLooksAtEverythingOnAReceipt() throws {
        for one in try #require(Self.vectors["search"] as? [[String: Any]]) {
            let typed = one["typed"] as? String ?? ""
            #expect(Self.records.filter { ReceiptSearch.matches(typed, text: ReceiptSearch.text(of: $0)) }.map(\.id) == one["found"] as? [String], "\(typed)")
        }
    }

    private static func money(_ value: Any?) -> String { String(format: "%.2f", (value as? NSNumber)?.doubleValue ?? .nan) }

    private static func listed(_ lines: [ReceiptSearch.Line]) -> [String] { lines.map { "\($0.name) \($0.quantity) \(money($0.total))" } }
    private static func listed(_ lines: Any?) -> [String] { (lines as? [[Any]] ?? []).map { "\($0[0]) \($0[1]) \(money($0[2]))" } }

    private static func shown(_ answer: ReceiptSearch.Answer?) -> String {
        switch answer {
        case nil: "-"
        case .page: "page"
        case .found(let ids): "found \(ids)"
        case .nothing(let known): "nothing \(known)"
        case .spent(let total, let ids, let items): "spent \(money(total)) \(ids) \(listed(items))"
        case .bought(let lines, let ids): "bought \(listed(lines)) \(ids)"
        case .line(let line, let id): "line \(line.name) \(id)"
        }
    }

    private static func wanted(_ answer: [String: Any]?) -> String {
        guard let answer else { return "-" }
        let ids = answer["from"] as? [String] ?? []
        if answer["page"] != nil { return "page" }
        if let ids = answer["found"] as? [String] { return "found \(ids)" }
        if let known = answer["nothing"] as? Bool { return "nothing \(known)" }
        if let total = answer["spent"] { return "spent \(money(total)) \(ids) \(listed(answer["items"]))" }
        if answer["bought"] != nil { return "bought \(listed(answer["bought"])) \(ids)" }
        return "line \(answer["line"] ?? "") \(answer["on"] ?? "")"
    }
}

/// The bar on Home, over receipts on the device.
@MainActor
@Suite struct AskReceiptsTests {
    private let list = ClearList(name: "Groceries", listType: .grocery)
    private let container: ModelContainer
    private let actions: AskActions
    private let shop: Receipt

    init() throws {
        container = try inMemory(ClearList.self, Receipt.self, Recipe.self)
        let context = ModelContext(container)
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        func receipt(_ store: String, daysAgo: Int, _ lines: [(String, AisleCategory, Int, Double)]) -> Receipt {
            let receipt = Receipt(storeName: store, receiptDate: Date(timeIntervalSinceNow: -Double(daysAgo) * 86_400),
                                  total: lines.reduce(0) { $0 + Double($1.2) * $1.3 }, storeAddress: "1 Test Street", paymentMethod: "Visa")
            context.insert(receipt)
            for (name, shelf, quantity, price) in lines {
                let item = ReceiptItem(name: name, category: shelf, quantity: quantity, unitPrice: price)
                context.insert(item)
                item.receipt = receipt
            }
            return receipt
        }
        shop = receipt("Corner Shop", daysAgo: 2, [("Oat Milk", .dairy, 2, 1.5), ("AA Batteries", .household, 1, 6)])
        _ = receipt("Garden Centre", daysAgo: 400, [("Terracotta Pot", .other, 1, 4)])
        try context.save()
        actions = AskActions(context: context)
    }

    private func money(_ amount: Double) -> String { amount.asCurrency }

    private func home(typing text: String) -> AskHome {
        let home = AskHome()
        #expect(home.submit(text, to: list, actions: actions))
        return home
    }

    @Test func oneReceiptShowsEverythingItSays() throws {
        let card = try #require(home(typing: "corner shop receipt").card)
        #expect(card.title.hasPrefix("Corner Shop, "))
        #expect(card.rows.map(\.text) == ["2 \u{00D7} Oat Milk", "AA Batteries", "Total", "Paid with: Visa", "Address: 1 Test Street"])
        #expect(card.rows.map(\.amount) == [money(3.0), money(6.0), money(9.0), nil, nil])
        #expect(card.buttons.map(\.title) == ["Open Receipt", "Add as Item"])
        guard case .receipts(let opening) = card.buttons[0].press else { Issue.record("It opens the receipt"); return }
        #expect(opening.receipt == shop.id && list.items.isEmpty)
    }

    @Test func questionsAreAnsweredFromTheReceipts() throws {
        #expect(home(typing: "how much did I spend at the garden centre").card?.title == "\(money(4.0)) spent at \u{201C}garden centre\u{201D}")
        let milk = try #require(home(typing: "how much did I spend on milk").card)
        #expect(milk.title == "\(money(3.0)) spent on \u{201C}milk\u{201D}")
        #expect(milk.rows.contains { $0.text == "2 \u{00D7} Oat Milk" } && milk.rows.contains { $0.receiptID == shop.id })
        #expect(try #require(home(typing: "when did I last buy batteries").card).title.hasPrefix("AA Batteries, last bought on "))
        #expect(home(typing: "how much was the terracotta pot").card?.title == "Terracotta Pot: \(money(4.0))")
        #expect(try #require(home(typing: "find my Aldi receipt").card).title == "No receipts for \u{201C}aldi\u{201D}")
        #expect(list.items.isEmpty, "Nothing was added")
    }

    @Test func theWordAloneOpensTheSection() {
        let opened = home(typing: "receipts")
        #expect(opened.receipts != nil && opened.receipts?.receipt == nil && opened.card?.title == "Opened Receipts")
        #expect(list.items.isEmpty)
    }

    /// Quick add works as it always did, and Ask keeps what the receipts can't answer.
    @Test func otherWordsAreStillItems() {
        for text in ["oats", "receipt book", "how much is a new boiler"] { _ = home(typing: text) }
        #expect(list.items.count == 3)
        #expect(AskReceipts(actions: actions).result(for: "how much did I spend at Aldi", askAvailable: true) == nil)
        #expect(AskReceipts(actions: actions).result(for: "how much did I spend at Aldi", askAvailable: false) != nil)
        #expect(AskReceipts(actions: actions).result(for: "how much is a new boiler", askAvailable: false) == nil)
    }
}
