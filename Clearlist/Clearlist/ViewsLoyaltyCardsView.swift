//
//  ViewsLoyaltyCardsView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData
import Combine
import CoreImage

// MARK: - Loyalty Cards View

struct LoyaltyCardsView: View {

    @Environment(\.modelContext) private var modelContext
    @Query(sort: \LoyaltyCard.createdAt, order: .reverse) private var cards: [LoyaltyCard]

    @State private var showAddSheet = false
    @State private var selectedCard: LoyaltyCard?
    @State private var cardToDelete: LoyaltyCard?

    private let accentColor = AppTheme.brand

    var body: some View {
        Group {
            if cards.isEmpty {
                emptyState
            } else {
                cardsList
            }
        }
        .navigationTitle("Loyalty Cards")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            #if canImport(UIKit)
            ToolbarItem(placement: .topBarTrailing) {
                Button { showAddSheet = true } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add Card")
            }
            #else
            ToolbarItem(placement: .automatic) {
                Button { showAddSheet = true } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add Card")
            }
            #endif
        }
        .sheet(isPresented: $showAddSheet) {
            AddLoyaltyCardSheet()
        }
        .sheet(item: $selectedCard) { card in
            LoyaltyCardDetailView(card: card)
        }
        .confirmationDialog(
            "Delete \"\(cardToDelete.flatMap { ListViewSafety.isAvailable($0, in: modelContext) ? $0.cardName : nil } ?? "card")\"?",
            isPresented: Binding(
                get: { cardToDelete != nil },
                set: { if !$0 { cardToDelete = nil } }
            ),
            titleVisibility: .visible,
            presenting: cardToDelete
        ) { card in
            Button("Delete", role: .destructive) {
                // Sync may already have removed it while the dialog was up.
                if ListViewSafety.isAvailable(card, in: modelContext) { modelContext.delete(card) }
                cardToDelete = nil
            }
            Button("Cancel", role: .cancel) { cardToDelete = nil }
        } message: { _ in
            Text("The card number and points settings will be removed. This can't be undone.")
        }
    }

    // MARK: Cards List

    private var cardsList: some View {
        List {
            ForEach(cards) { card in
                Button { selectedCard = card } label: {
                    loyaltyCardRow(card)
                }
                .buttonStyle(.plain)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                    Button {
                        cardToDelete = card
                    } label: {
                        Label("Delete", systemImage: "trash")
                    }
                    .tint(.red)
                }
            }
        }
        .styledList()
        .listStyle(.plain)
    }

    private func loyaltyCardRow(_ card: LoyaltyCard) -> some View {
        HStack(spacing: 14) {
            Text(card.emoji)
                .font(.app(size: 32))
                .frame(width: 44, height: 44)
                .background(Color(hex: card.accentColorHex).opacity(0.15),
                            in: RoundedRectangle(cornerRadius: 10, style: .continuous))

            VStack(alignment: .leading, spacing: 3) {
                Text(card.cardName)
                    .font(.app(size: 16, weight: .semibold))
                Text(card.storeName)
                    .font(.app(size: 14))
                    .foregroundStyle(.secondary)
            }

            Spacer()

            if card.cardNumber != nil {
                Image(systemName: "barcode.viewfinder")
                    .foregroundStyle(.secondary)
            }

            Image(systemName: "chevron.right")
                .font(.app(size: 13, weight: .semibold))
                .foregroundStyle(.quaternary)
        }
        .padding(14)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 16) {
            Spacer()
            Image(systemName: "creditcard")
                .font(.app(size: 48))
                .foregroundStyle(accentColor.opacity(0.6))
            Text("No Loyalty Cards")
                .font(.app(size: 20, weight: .bold))
            Text("Add your loyalty cards to track\npoints earned from receipts.")
                .font(.app(size: 15))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button { showAddSheet = true } label: {
                Label("Add Card", systemImage: "plus")
                    .font(.app(size: 15, weight: .semibold))
                    .foregroundStyle(Theme.current.onAccentFill)
                    .padding(.horizontal, 24)
                    .padding(.vertical, 12)
                    .background(Theme.current.accentFill, in: Capsule())
            }
            .buttonStyle(.plain)
            Spacer()
            Spacer()
        }
    }
}

// MARK: - Add Loyalty Card Sheet

private struct AddLoyaltyCardSheet: View {

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var cardName = ""
    @State private var storeName = ""
    @State private var cardNumber = ""
    @State private var emoji = "💳"
    @State private var accentHex = "#2DD4BF"
    @State private var pointsName = "Points"
    @State private var pointsPerPound = "1.0"
    @State private var pointValue = "1.0"
    @State private var barcodeFormat = "code128"
    @State private var selectedTemplate: LoyaltyCard.Template?

    private let accentColor = AppTheme.brand

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section("Choose a Template") {
                        ForEach(LoyaltyCard.ukTemplates, id: \.cardName) { template in
                            Button {
                                applyTemplate(template)
                            } label: {
                                HStack(spacing: 12) {
                                    Text(template.emoji)
                                        .font(.app(size: 24))
                                    Text(template.cardName)
                                        .font(.app(size: 15, weight: .medium))
                                        .foregroundStyle(Color.primary)
                                    Spacer()
                                    if selectedTemplate?.cardName == template.cardName {
                                        Image(systemName: "checkmark.circle.fill")
                                            .foregroundStyle(accentColor)
                                    }
                                }
                            }
                            .buttonStyle(.plain)
                        }
    
                        Button {
                            selectedTemplate = nil
                            cardName = ""
                            storeName = ""
                            emoji = "💳"
                            pointsName = "Points"
                            pointsPerPound = "1.0"
                            pointValue = "1.0"
                        } label: {
                            HStack(spacing: 12) {
                                Text("📋")
                                    .font(.app(size: 24))
                                Text("Custom")
                                    .font(.app(size: 15, weight: .medium))
                                    .foregroundStyle(Color.primary)
                                Spacer()
                                if selectedTemplate == nil && !cardName.isEmpty {
                                    Image(systemName: "checkmark.circle.fill")
                                        .foregroundStyle(accentColor)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                    }
    
                    Section("Card Details") {
                        TextField("Card Name", text: $cardName)
                        TextField("Store Name", text: $storeName)
                        TextField("Card Number (optional)", text: $cardNumber)
                            #if canImport(UIKit)
                            .keyboardType(.numberPad)
                            #endif
                    }
    
                    Section("Points System") {
                        TextField("Points Name", text: $pointsName)
                        HStack {
                            Text("Points per \(1.0.asCurrencyWhole)")
                                .foregroundStyle(.secondary)
                            Spacer()
                            TextField("1.0", text: $pointsPerPound)
                                #if canImport(UIKit)
                                .keyboardType(.decimalPad)
                                #endif
                                .multilineTextAlignment(.trailing)
                                .frame(width: 80)
                        }
                        HStack {
                            Text("Point value (\(PointValue.unit))")
                                .foregroundStyle(.secondary)
                            Spacer()
                            TextField("1.0", text: $pointValue)
                                #if canImport(UIKit)
                                .keyboardType(.decimalPad)
                                #endif
                                .multilineTextAlignment(.trailing)
                                .frame(width: 80)
                        }
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Add Loyalty Card")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            .keyboardDoneButton()
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { saveCard() }
                        .disabled(cardName.isEmpty || storeName.isEmpty)
                }
            }
        }
    }

    /// A typed rate in the user's decimal format; 1.0 when blank or invalid ("nan", "inf").
    static func rate(from text: String) -> Double {
        LoyaltyCard.sanitizedRate(CurrencyFormat.parseInput(text) ?? Double(text)) ?? 1.0
    }

    private func applyTemplate(_ template: LoyaltyCard.Template) {
        selectedTemplate = template
        cardName = template.cardName
        storeName = template.storeName
        emoji = template.emoji
        accentHex = template.accentColorHex
        pointsName = template.pointsName
        pointsPerPound = String(template.pointsPerPound)
        pointValue = String(template.pointValue)
        barcodeFormat = template.barcodeFormat ?? "code128"
    }

    private func saveCard() {
        let card = LoyaltyCard(
            cardName: cardName,
            storeName: storeName,
            cardNumber: cardNumber.isEmpty ? nil : cardNumber,
            barcodeFormat: barcodeFormat,
            accentColorHex: accentHex,
            emoji: emoji,
            pointsName: pointsName,
            pointsPerPound: Self.rate(from: pointsPerPound),
            pointValue: Self.rate(from: pointValue)
        )
        modelContext.insert(card)
        dismiss()
    }
}

// MARK: - Loyalty Card Detail View

private struct LoyaltyCardDetailView: View {

    let card: LoyaltyCard
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @State private var barcode: LoyaltyBarcode?

    var body: some View {
        Group {
            // iCloud sync can delete the card while its sheet is open.
            if ListViewSafety.isAvailable(card, in: modelContext) {
                cardContent
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(card, in: modelContext) { dismiss() }
        }
    }

    private var cardContent: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Spacer()

                // Card visual
                VStack(spacing: 16) {
                    Text(card.emoji)
                        .font(.app(size: 64))

                    Text(card.cardName)
                        .font(.app(size: 24, weight: .bold))
                        .foregroundStyle(.white)

                    Text(card.storeName)
                        .font(.app(size: 16))
                        .foregroundStyle(.white.opacity(0.8))

                    if let number = card.cardNumber {
                        // Barcode area
                        VStack(spacing: 8) {
                            if let barcode {
                                Group {
                                    switch barcode {
                                    case .ean13(let modules):
                                        EAN13BarcodeView(modules: modules)
                                    case .image(let image):
                                        Image(decorative: image, scale: 1)
                                            .interpolation(.none)
                                            .resizable()
                                            .scaledToFit()
                                    }
                                }
                                .frame(height: 80)
                                .padding(.horizontal, 20)
                            }

                            Text(number)
                                .font(.app(size: 18, weight: .medium, design: .monospaced))
                                .foregroundStyle(.white)
                        }
                        .padding(.top, 8)
                    }
                }
                .padding(.vertical, 32)
                .padding(.horizontal, 24)
                .frame(maxWidth: .infinity)
                .background(
                    Color(hex: card.accentColorHex),
                    in: RoundedRectangle(cornerRadius: 20, style: .continuous)
                )
                .padding(.horizontal, 24)

                // Points info
                VStack(spacing: 8) {
                    Text(card.pointsName)
                        .font(.app(size: 15, weight: .semibold))
                    HStack(spacing: 20) {
                        VStack {
                            Text("\(String(format: "%.1f", card.pointsPerPound))")
                                .font(.app(size: 20, weight: .bold))
                            Text("per \(1.0.asCurrencyWhole) spent")
                                .font(.app(size: 12))
                                .foregroundStyle(.secondary)
                        }
                        VStack {
                            Text(PointValue.text(card.pointValue))
                                .font(.app(size: 20, weight: .bold))
                            Text("per point")
                                .font(.app(size: 12))
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity)
                .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .padding(.horizontal, 24)

                Spacer()
                Spacer()
            }
            .navigationTitle("")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .task(id: card.cardNumber) {
                barcode = card.cardNumber.flatMap { LoyaltyBarcode.make(for: $0, format: card.barcodeFormat) }
            }
        }
    }
}

// MARK: - Point Value

/// A point's value is stored in hundredths of the currency: pence for GBP, cents otherwise.
private enum PointValue {
    private static var isPence: Bool { CurrencyFormat.currencyCode == "GBP" }

    static var unit: String { isPence ? "pence" : "cents" }

    /// "0.5p" for GBP, "0.5 cents" otherwise.
    static func text(_ value: Double) -> String {
        let number = String(format: "%.1f", value)
        return isPence ? "\(number)p" : "\(number) cents"
    }
}

// MARK: - Barcode Rendering

/// A card's barcode, generated once per card number rather than on every render.
private enum LoyaltyBarcode {
    case ean13([Bool])
    case image(CGImage)

    private static let ciContext = CIContext()

    /// CoreImage has no EAN-13 generator, so EAN-13 is encoded here and drawn as bars.
    /// A number that isn't a valid EAN-13 (e.g. a longer member number) falls back to Code 128.
    static func make(for number: String, format: String?) -> LoyaltyBarcode? {
        switch format?.lowercased() {
        case "qr":
            return generated("CIQRCodeGenerator", message: number)
        case "ean13":
            if let modules = EAN13.modules(for: number.filter { !$0.isWhitespace }) {
                return .ean13(modules)
            }
            return generated("CICode128BarcodeGenerator", message: number)
        default:
            return generated("CICode128BarcodeGenerator", message: number)
        }
    }

    private static func generated(_ filterName: String, message: String) -> LoyaltyBarcode? {
        guard let filter = CIFilter(name: filterName),
              let data = message.data(using: .ascii) else { return nil }
        filter.setValue(data, forKey: "inputMessage")
        guard let output = filter.outputImage,
              let image = ciContext.createCGImage(output, from: output.extent) else { return nil }
        return .image(image)
    }
}

/// EAN-13 bar pattern: 95 modules (start guard, 6 left digits, centre guard, 6 right digits, end guard).
enum EAN13 {
    /// Left-hand odd-parity ("L") patterns for digits 0–9. "R" is the complement, "G" is "R" reversed.
    private static let lPatterns: [[Bool]] = [
        "0001101", "0011001", "0010011", "0111101", "0100011",
        "0110001", "0101111", "0111011", "0110111", "0001011",
    ].map { $0.map { $0 == "1" } }

    /// L/G parity of the six left digits, selected by the first (implicit) digit.
    private static let leftParity: [String] = [
        "LLLLLL", "LLGLGG", "LLGGLG", "LLGGGL", "LGLLGG",
        "LGGLLG", "LGGGLL", "LGLGLG", "LGLGGL", "LGGLGL",
    ]

    /// Modules (`true` = bar) for a 13-digit code, or nil if it isn't 13 ASCII digits
    /// with a valid check digit.
    static func modules(for code: String) -> [Bool]? {
        guard code.count == 13, code.allSatisfy({ $0.isASCII && $0.isNumber }) else { return nil }
        let digits = code.compactMap(\.wholeNumberValue)
        guard checkDigit(for: Array(digits.prefix(12))) == digits[12] else { return nil }

        let parity = Array(leftParity[digits[0]])
        var modules: [Bool] = [true, false, true]
        for (index, digit) in digits[1...6].enumerated() {
            let l = lPatterns[digit]
            modules += parity[index] == "L" ? l : l.reversed().map { !$0 }
        }
        modules += [false, true, false, true, false]
        for digit in digits[7...12] {
            modules += lPatterns[digit].map { !$0 }
        }
        modules += [true, false, true]
        return modules
    }

    /// Check digit for the first 12 digits (weights 1, 3, 1, 3, …).
    static func checkDigit(for digits: [Int]) -> Int {
        let sum = digits.enumerated().reduce(0) { $0 + $1.element * ($1.offset.isMultiple(of: 2) ? 1 : 3) }
        return (10 - sum % 10) % 10
    }
}

/// Draws EAN-13 modules as black bars on a white quiet zone, snapped to whole-point widths.
private struct EAN13BarcodeView: View {
    let modules: [Bool]

    var body: some View {
        Canvas { context, size in
            let quietZone = 9
            let moduleWidth = max(1, (size.width / CGFloat(modules.count + quietZone * 2)).rounded(.down))
            let originX = ((size.width - moduleWidth * CGFloat(modules.count)) / 2).rounded(.down)
            for (index, isBar) in modules.enumerated() where isBar {
                let rect = CGRect(x: originX + CGFloat(index) * moduleWidth, y: 0, width: moduleWidth, height: size.height)
                context.fill(Path(rect), with: .color(.black))
            }
        }
        .background(Color.white)
    }
}

// MARK: - Preview

#Preview("Loyalty Cards") {
    NavigationStack {
        LoyaltyCardsView()
    }
    .modelContainer(.preview)
}
