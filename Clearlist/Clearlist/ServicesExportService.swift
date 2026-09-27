//
//  ServicesExportService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import Foundation
import SwiftData

// MARK: - Export Service

struct ExportService {

    // MARK: All Receipts CSV

    /// One row per receipt item. Receipt-level data is repeated per row.
    static func exportAllReceipts(
        from startDate: Date,
        to endDate: Date,
        loyaltyCards: [LoyaltyCard],
        householdMembers: [HouseholdMember],
        in context: ModelContext
    ) -> Data {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)

        var csv = "\u{FEFF}" // UTF-8 BOM for Excel
        csv += "Receipt Date,Store,Payment Method,Shopped By,Item Name,Category,Quantity,Unit Price,Total Price,Receipt Total,Loyalty Card,Estimated Points\n"

        for receipt in receipts {
            let date = csvDate(receipt.receiptDate)
            let store = csvEscape(receipt.storeName)
            let payment = csvEscape(receipt.paymentMethod ?? "")
            let member = memberName(for: receipt.householdMemberId, members: householdMembers)
            let loyaltyCard = cardName(for: receipt.loyaltyCardId, cards: loyaltyCards)
            let points = estimatedPoints(for: receipt, cards: loyaltyCards)

            for item in receipt.items {
                csv += "\(date),\(store),\(payment),\(csvEscape(member)),"
                csv += "\(csvEscape(item.name)),\(csvEscape(item.category.displayName)),"
                csv += "\(item.quantity),\(String(format: "%.2f", item.unitPrice)),"
                csv += "\(String(format: "%.2f", item.totalPrice)),"
                csv += "\(String(format: "%.2f", receipt.total)),"
                csv += "\(csvEscape(loyaltyCard)),\(String(format: "%.0f", points))\n"
            }
        }

        return csv.data(using: .utf8) ?? Data()
    }

    // MARK: Summary CSV

    /// One row per month: total spend, trip count, avg/trip, top store, top category.
    static func exportSummary(
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> Data {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)
        let calendar = Calendar.current

        var monthly: [Date: [Receipt]] = [:]
        for r in receipts {
            let month = calendar.dateInterval(of: .month, for: r.receiptDate)?.start ?? r.receiptDate
            monthly[month, default: []].append(r)
        }

        var csv = "\u{FEFF}"
        csv += "Month,Total Spend,Trip Count,Average Per Trip,Top Store,Top Category\n"

        for month in monthly.keys.sorted() {
            let group = monthly[month]!
            let total = group.map(\.total).moneySum
            let count = group.count
            let avg = count > 0 ? total / Double(count) : 0

            // Top store
            var storeMap: [String: Double] = [:]
            for r in group { storeMap[r.storeName, default: 0] += r.total }
            let topStore = storeMap.max(by: { $0.value < $1.value })?.key ?? ""

            // Top category
            var catMap: [AisleCategory: Double] = [:]
            for r in group {
                for item in r.items { catMap[item.category, default: 0] += item.totalPrice }
            }
            let topCat = catMap.max(by: { $0.value < $1.value })?.key.displayName ?? ""

            let monthStr = month.formatted(.dateTime.year().month())
            csv += "\(csvEscape(monthStr)),\(String(format: "%.2f", total)),\(count),"
            csv += "\(String(format: "%.2f", avg)),\(csvEscape(topStore)),\(csvEscape(topCat))\n"
        }

        return csv.data(using: .utf8) ?? Data()
    }

    // MARK: Item Prices CSV

    /// One row per item purchase across all receipts.
    static func exportItemPrices(
        from startDate: Date,
        to endDate: Date,
        in context: ModelContext
    ) -> Data {
        let receipts = fetchReceipts(from: startDate, to: endDate, in: context)

        var csv = "\u{FEFF}"
        csv += "Item Name,Date,Store,Unit Price,Quantity\n"

        for receipt in receipts {
            for item in receipt.items {
                csv += "\(csvEscape(item.name)),\(csvDate(receipt.receiptDate)),"
                csv += "\(csvEscape(receipt.storeName)),"
                csv += "\(String(format: "%.2f", item.unitPrice)),\(item.quantity)\n"
            }
        }

        return csv.data(using: .utf8) ?? Data()
    }

    // MARK: Single Receipt Text

    /// Clean plain-text summary of a single receipt for sharing.
    static func shareableText(for receipt: Receipt) -> String {
        var lines: [String] = []
        lines.append("\(receipt.storeEmoji) \(receipt.storeName) — \(receipt.receiptDate.formatted(date: .abbreviated, time: .omitted))")
        lines.append("\(receipt.itemCount) items — \(receipt.formattedTotal)")
        lines.append("")

        for item in receipt.items.sorted(by: { $0.name < $1.name }) {
            let qty = item.quantity > 1 ? " x\(item.quantity)" : ""
            lines.append("\(item.emoji) \(item.name)\(qty) — \(item.formattedPrice)")
        }

        return lines.joined(separator: "\n")
    }

    // MARK: - Helpers

    /// Receipts on the calendar days `startDay` through `endDay` inclusive, whatever
    /// time of day the date pickers hold.
    private static func fetchReceipts(from startDay: Date, to endDay: Date, in context: ModelContext) -> [Receipt] {
        let range = dayRange(from: startDay, to: endDay)
        let start = range.start, end = range.end
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> { $0.receiptDate >= start && $0.receiptDate < end },
            sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
        )
        return (try? context.fetch(descriptor)) ?? []
    }

    /// Half-open range from the start of `startDay` to the start of the day after `endDay`.
    static func dayRange(from startDay: Date, to endDay: Date, calendar: Calendar = .current) -> (start: Date, end: Date) {
        let start = calendar.startOfDay(for: startDay)
        let lastDay = calendar.startOfDay(for: endDay)
        return (start, calendar.date(byAdding: .day, value: 1, to: lastDay) ?? lastDay)
    }

    static func csvEscape(_ field: String) -> String {
        if field.contains(where: { $0 == "," || $0 == "\"" || $0 == "\n" || $0 == "\r" || $0 == "\r\n" }) {
            return "\"\(field.replacingOccurrences(of: "\"", with: "\"\""))\""
        }
        return field
    }

    /// Receipt date as `yyyy-MM-dd` on the user's calendar day (receipts are stored at local midnight).
    static func csvDate(_ date: Date) -> String {
        csvDateFormatter.string(from: date)
    }

    private static let csvDateFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = .autoupdatingCurrent
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter
    }()

    private static func memberName(for id: UUID?, members: [HouseholdMember]) -> String {
        guard let id else { return "" }
        return members.first(where: { $0.id == id })?.name ?? ""
    }

    private static func cardName(for id: UUID?, cards: [LoyaltyCard]) -> String {
        guard let id else { return "" }
        return cards.first(where: { $0.id == id })?.cardName ?? ""
    }

    private static func estimatedPoints(for receipt: Receipt, cards: [LoyaltyCard]) -> Double {
        guard let cardId = receipt.loyaltyCardId,
              let card = cards.first(where: { $0.id == cardId }) else { return 0 }
        return card.estimatedPoints(for: receipt.total)
    }
}
