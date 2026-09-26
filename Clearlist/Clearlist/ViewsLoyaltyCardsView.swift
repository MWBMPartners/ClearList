//
//  ViewsLoyaltyCardsView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData

// MARK: - Loyalty Cards View

struct LoyaltyCardsView: View {

    @Environment(\.modelContext) private var modelContext
    @Query(sort: \LoyaltyCard.createdAt, order: .reverse) private var cards: [LoyaltyCard]

    @State private var showAddSheet = false
    @State private var selectedCard: LoyaltyCard?
    @State private var cardToDelete: LoyaltyCard?

    private let accentColor = Color(hex: "#2DD4BF")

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
            "Delete \"\(cardToDelete?.cardName ?? "card")\"?",
            isPresented: Binding(
                get: { cardToDelete != nil },
                set: { if !$0 { cardToDelete = nil } }
            ),
            titleVisibility: .visible,
            presenting: cardToDelete
        ) { card in
            Button("Delete", role: .destructive) {
                modelContext.delete(card)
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
        .listStyle(.plain)
    }

    private func loyaltyCardRow(_ card: LoyaltyCard) -> some View {
        HStack(spacing: 14) {
            Text(card.emoji)
                .font(.system(size: 32))
                .frame(width: 44, height: 44)
                .background(Color(hex: card.accentColorHex).opacity(0.15),
                            in: RoundedRectangle(cornerRadius: 10, style: .continuous))

            VStack(alignment: .leading, spacing: 3) {
                Text(card.cardName)
                    .font(.system(size: 16, weight: .semibold))
                Text(card.storeName)
                    .font(.system(size: 14))
                    .foregroundStyle(.secondary)
            }

            Spacer()

            if card.cardNumber != nil {
                Image(systemName: "barcode.viewfinder")
                    .foregroundStyle(.secondary)
            }

            Image(systemName: "chevron.right")
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(.quaternary)
        }
        .padding(14)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 16) {
            Spacer()
            Image(systemName: "creditcard")
                .font(.system(size: 48))
                .foregroundStyle(accentColor.opacity(0.6))
            Text("No Loyalty Cards")
                .font(.system(size: 20, weight: .bold))
            Text("Add your loyalty cards to track\npoints earned from receipts.")
                .font(.system(size: 15))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button { showAddSheet = true } label: {
                Label("Add Card", systemImage: "plus")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 24)
                    .padding(.vertical, 12)
                    .background(accentColor, in: Capsule())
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

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        NavigationStack {
            Form {
                Section("Choose a Template") {
                    ForEach(LoyaltyCard.ukTemplates, id: \.cardName) { template in
                        Button {
                            applyTemplate(template)
                        } label: {
                            HStack(spacing: 12) {
                                Text(template.emoji)
                                    .font(.system(size: 24))
                                Text(template.cardName)
                                    .font(.system(size: 15, weight: .medium))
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
                                .font(.system(size: 24))
                            Text("Custom")
                                .font(.system(size: 15, weight: .medium))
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
                        Text("Points per £1")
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
                        Text("Point value (pence)")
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
            pointsPerPound: Double(pointsPerPound) ?? 1.0,
            pointValue: Double(pointValue) ?? 1.0
        )
        modelContext.insert(card)
        dismiss()
    }
}

// MARK: - Loyalty Card Detail View

private struct LoyaltyCardDetailView: View {

    let card: LoyaltyCard
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Spacer()

                // Card visual
                VStack(spacing: 16) {
                    Text(card.emoji)
                        .font(.system(size: 64))

                    Text(card.cardName)
                        .font(.system(size: 24, weight: .bold))
                        .foregroundStyle(.white)

                    Text(card.storeName)
                        .font(.system(size: 16))
                        .foregroundStyle(.white.opacity(0.8))

                    if let number = card.cardNumber {
                        // Barcode area
                        VStack(spacing: 8) {
                            #if canImport(UIKit)
                            if let barcodeImage = generateBarcode(from: number, format: card.barcodeFormat) {
                                Image(uiImage: barcodeImage)
                                    .interpolation(.none)
                                    .resizable()
                                    .scaledToFit()
                                    .frame(height: 80)
                                    .padding(.horizontal, 20)
                            }
                            #endif

                            Text(number)
                                .font(.system(size: 18, weight: .medium, design: .monospaced))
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
                        .font(.system(size: 15, weight: .semibold))
                    HStack(spacing: 20) {
                        VStack {
                            Text("\(String(format: "%.1f", card.pointsPerPound))")
                                .font(.system(size: 20, weight: .bold))
                            Text("per £1 spent")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        }
                        VStack {
                            Text("\(String(format: "%.1f", card.pointValue))p")
                                .font(.system(size: 20, weight: .bold))
                            Text("per point")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity)
                .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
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
        }
    }

    #if canImport(UIKit)
    private func generateBarcode(from string: String, format: String?) -> UIImage? {
        let filterName: String
        switch format?.lowercased() {
        case "qr":     filterName = "CIQRCodeGenerator"
        case "ean13":  filterName = "CIEAN13BarcodeGenerator"
        default:       filterName = "CICode128BarcodeGenerator"
        }

        guard let filter = CIFilter(name: filterName) else { return nil }
        filter.setValue(string.data(using: .ascii), forKey: "inputMessage")

        guard let output = filter.outputImage else { return nil }
        let transform = CGAffineTransform(scaleX: 4, y: 4)
        let scaled = output.transformed(by: transform)
        let context = CIContext()
        guard let cgImage = context.createCGImage(scaled, from: scaled.extent) else { return nil }
        return UIImage(cgImage: cgImage)
    }
    #endif
}

// MARK: - Preview

#Preview("Loyalty Cards") {
    NavigationStack {
        LoyaltyCardsView()
    }
    .modelContainer(.preview)
}
