//
//  ModelsLoyaltyCard.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import Foundation
import SwiftData

// MARK: - Loyalty Card

@Model
final class LoyaltyCard {
    var id: UUID = UUID()
    var cardName: String = ""
    var storeName: String = ""
    var cardNumber: String? = nil
    var cardBarcode: String? = nil
    var barcodeFormat: String? = nil
    var accentColorHex: String = "#007AFF"
    var emoji: String = "💳"
    var pointsName: String = "points"
    var pointsPerPound: Double = 0
    var pointValue: Double = 0
    var createdAt: Date = Date()

    init(
        cardName: String,
        storeName: String,
        cardNumber: String? = nil,
        cardBarcode: String? = nil,
        barcodeFormat: String? = nil,
        accentColorHex: String = "#2DD4BF",
        emoji: String = "💳",
        pointsName: String = "Points",
        pointsPerPound: Double = 1.0,
        pointValue: Double = 1.0,
        createdAt: Date = .now
    ) {
        self.id = UUID()
        self.cardName = cardName
        self.storeName = storeName
        self.cardNumber = cardNumber
        self.cardBarcode = cardBarcode
        self.barcodeFormat = barcodeFormat
        self.accentColorHex = accentColorHex
        self.emoji = emoji
        self.pointsName = pointsName
        self.pointsPerPound = pointsPerPound
        self.pointValue = pointValue
        self.createdAt = createdAt
    }
}

extension LoyaltyCard {
    /// Highest rate accepted for points per unit spent or a point's value in hundredths.
    static let maxRate = 10_000.0

    /// A rate typed by the user or synced from another device: finite, 0...maxRate, else nil.
    static func sanitizedRate(_ value: Double?) -> Double? {
        guard let value, value.isFinite, value >= 0, value <= maxRate else { return nil }
        return value
    }

    /// Estimated points earned for a given spend amount (0 for malformed figures, so
    /// totals built from it stay finite).
    func estimatedPoints(for amount: Double) -> Double {
        guard amount.isFinite, let rate = Self.sanitizedRate(pointsPerPound) else { return 0 }
        let points = amount * rate
        return points.isFinite ? points : 0
    }

    /// Monetary value of estimated points for a given spend amount, in whole currency units.
    func estimatedValue(for amount: Double) -> Double {
        guard let value = Self.sanitizedRate(pointValue) else { return 0 }
        return estimatedPoints(for: amount) * value / 100.0
    }
}

// MARK: - Loyalty Card Templates

extension LoyaltyCard {
    struct Template {
        let cardName: String
        let storeName: String
        let accentColorHex: String
        let emoji: String
        let pointsName: String
        let pointsPerPound: Double
        let pointValue: Double
        let barcodeFormat: String?
    }

    static let ukTemplates: [Template] = [
        Template(
            cardName: "Tesco Clubcard",
            storeName: "Tesco",
            accentColorHex: "#00539F",
            emoji: "🟦",
            pointsName: "Clubcard Points",
            pointsPerPound: 1.0,
            pointValue: 1.0,
            barcodeFormat: "ean13"
        ),
        Template(
            cardName: "Sainsbury's Nectar",
            storeName: "Sainsbury's",
            accentColorHex: "#6A0DAD",
            emoji: "🟣",
            pointsName: "Nectar Points",
            pointsPerPound: 1.0,
            pointValue: 0.5,
            barcodeFormat: "code128"
        ),
        Template(
            cardName: "Morrisons More",
            storeName: "Morrisons",
            accentColorHex: "#006B3F",
            emoji: "🟢",
            pointsName: "More Points",
            pointsPerPound: 5.0,
            pointValue: 1.0,
            barcodeFormat: "code128"
        ),
        Template(
            cardName: "Lidl Plus",
            storeName: "Lidl",
            accentColorHex: "#0050AA",
            emoji: "🔵",
            pointsName: "Lidl Plus Coupons",
            pointsPerPound: 0.0,
            pointValue: 0.0,
            barcodeFormat: "qr"
        ),
        Template(
            cardName: "Co-op Membership",
            storeName: "Co-op",
            accentColorHex: "#00B2A9",
            emoji: "🟡",
            pointsName: "Co-op Rewards",
            pointsPerPound: 2.0,
            pointValue: 1.0,
            barcodeFormat: "code128"
        ),
    ]
}
