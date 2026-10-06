//
//  ViewsExportSheet.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData

// MARK: - Export Sheet

struct ExportSheet: View {

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @Query private var loyaltyCards: [LoyaltyCard]
    @Query private var householdMembers: [HouseholdMember]

    @State private var startDate: Date = Calendar.current.date(byAdding: .year, value: -1, to: .now) ?? .now
    @State private var endDate: Date = .now
    @State private var isExporting = false
    @State private var exportedURL: URL?
    @State private var showShareSheet = false
    @State private var exportError: String?

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    dateRangeSection
                    exportOptionCard(
                        title: "All Receipts",
                        description: "Every item from every receipt with full details — dates, stores, prices, categories, loyalty points.",
                        icon: "doc.text.fill",
                        action: exportAllReceipts
                    )
                    exportOptionCard(
                        title: "Monthly Summary",
                        description: "One row per month with total spend, trip count, average per trip, top store and category.",
                        icon: "chart.bar.fill",
                        action: exportSummary
                    )
                    exportOptionCard(
                        title: "Item Prices",
                        description: "Price history for every item across all receipts. Track price changes in a spreadsheet.",
                        icon: "tablecells.fill",
                        action: exportItemPrices
                    )
                    Color.clear.frame(height: 20)
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
            }
            .background(Color.systemGroupedBackground)
            .navigationTitle("Export Data")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
            .overlay {
                if isExporting {
                    ZStack {
                        Color.black.opacity(0.3).ignoresSafeArea()
                        VStack(spacing: 12) {
                            ProgressView()
                                .scaleEffect(1.2)
                            Text("Preparing export...")
                                .font(.system(size: 15))
                                .foregroundStyle(.white)
                        }
                        .padding(24)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
                    }
                }
            }
            .alert("Export Failed", isPresented: Binding(
                get: { exportError != nil },
                set: { if !$0 { exportError = nil } }
            )) {
                Button("OK", role: .cancel) { exportError = nil }
            } message: {
                Text(exportError ?? "")
            }
            #if canImport(UIKit)
            .sheet(isPresented: $showShareSheet) {
                if let url = exportedURL {
                    ShareSheetView(items: [url])
                }
            }
            #endif
        }
    }

    // MARK: Date Range

    private var dateRangeSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Date Range")
                .font(.system(size: 15, weight: .semibold))

            HStack {
                DatePicker("From", selection: $startDate, displayedComponents: .date)
                    .labelsHidden()
                Text("to")
                    .foregroundStyle(.secondary)
                DatePicker("To", selection: $endDate, displayedComponents: .date)
                    .labelsHidden()
            }
        }
        .padding(16)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: Export Option Card

    private func exportOptionCard(
        title: String,
        description: String,
        icon: String,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(systemName: icon)
                    .font(.system(size: 24))
                    .foregroundStyle(accentColor)
                    .frame(width: 40)

                VStack(alignment: .leading, spacing: 4) {
                    Text(title)
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(Color.primary)
                    Text(description)
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                Spacer(minLength: 0)

                Image(systemName: "square.and.arrow.up")
                    .foregroundStyle(.secondary)
            }
            .padding(16)
            .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    // MARK: Export Actions

    private func exportAllReceipts() {
        performExport(filename: "clearlist_receipts.csv") {
            ExportService.exportAllReceipts(
                from: startDate, to: endDate,
                loyaltyCards: loyaltyCards,
                householdMembers: householdMembers,
                in: modelContext
            )
        }
    }

    private func exportSummary() {
        performExport(filename: "clearlist_summary.csv") {
            ExportService.exportSummary(from: startDate, to: endDate, in: modelContext)
        }
    }

    private func exportItemPrices() {
        performExport(filename: "clearlist_prices.csv") {
            ExportService.exportItemPrices(from: startDate, to: endDate, in: modelContext)
        }
    }

    private func performExport(filename: String, generator: @escaping () -> Data) {
        guard !isExporting else { return }
        isExporting = true
        Task {
            let data = generator()
            let tempURL = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
            isExporting = false
            do {
                try data.write(to: tempURL, options: .atomic)
                exportedURL = tempURL
                showShareSheet = true
            } catch {
                exportError = "The export file couldn't be written. \(error.localizedDescription)"
            }
        }
    }
}

// MARK: - Share Sheet (UIKit wrapper)

#if canImport(UIKit)
import UIKit

/// Presents the system share sheet for already-prepared items.
struct ShareSheetView: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
#endif

// MARK: - Preview

#Preview("Export Sheet") {
    ExportSheet()
        .modelContainer(.preview)
}
