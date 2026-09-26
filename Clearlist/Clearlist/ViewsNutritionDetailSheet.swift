//
//  ViewsNutritionDetailSheet.swift
//  Clearlist
//
//  Detailed nutrition breakdown sheet for a cached item.
//

import SwiftUI

struct NutritionDetailSheet: View {
    let cache: NutritionCache

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    productHeader
                    nutriScoreSection
                    novaSection
                    nutrientTable
                    disclaimerCard
                }
                .padding()
            }
            .background(Color.secondarySystemBackground)
            .navigationTitle("Nutrition Info")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                #if canImport(UIKit)
                ToolbarItem(placement: .topBarTrailing) {
                    dismissButton
                }
                #else
                ToolbarItem(placement: .automatic) {
                    dismissButton
                }
                #endif
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    @Environment(\.dismiss) private var dismiss

    private var dismissButton: some View {
        Button("Done") { dismiss() }
            .fontWeight(.semibold)
    }

    // MARK: - Product Header

    private var productHeader: some View {
        VStack(spacing: 4) {
            if let name = cache.productName {
                Text(name)
                    .font(.headline)
                    .multilineTextAlignment(.center)
            }
            if let brand = cache.brandName {
                Text(brand)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
        }
    }

    // MARK: - Nutri-Score

    private var nutriScoreSection: some View {
        VStack(spacing: 8) {
            Text("Nutri-Score")
                .font(.caption)
                .foregroundStyle(.secondary)
                .textCase(.uppercase)

            HStack(spacing: 6) {
                ForEach([NutriScore.a, .b, .c, .d, .e], id: \.self) { grade in
                    nutriScoreChip(grade, isActive: cache.nutriScore == grade)
                }
            }
        }
        .padding()
        .frame(maxWidth: .infinity)
        .background(Color.systemBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    private func nutriScoreChip(_ grade: NutriScore, isActive: Bool) -> some View {
        Text(grade.displayName)
            .font(isActive ? .title2 : .callout)
            .fontWeight(.bold)
            .foregroundStyle(.white)
            .frame(width: isActive ? 44 : 32, height: isActive ? 44 : 32)
            .background(Color(hex: grade.colorHex).opacity(isActive ? 1 : 0.3))
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .scaleEffect(isActive ? 1.15 : 1.0)
    }

    // MARK: - NOVA Group

    @ViewBuilder
    private var novaSection: some View {
        if let nova = cache.nova {
            HStack(spacing: 12) {
                Text(nova.emoji)
                    .font(.largeTitle)
                VStack(alignment: .leading, spacing: 2) {
                    Text(nova.displayName)
                        .font(.headline)
                        .foregroundStyle(Color(hex: nova.colorHex))
                    Text(nova.description)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
            }
            .padding()
            .frame(maxWidth: .infinity)
            .background(Color.systemBackground)
            .clipShape(RoundedRectangle(cornerRadius: 12))
        }
    }

    // MARK: - Nutrient Table

    private var nutrientTable: some View {
        VStack(spacing: 0) {
            Text("Per 100g")
                .font(.caption)
                .foregroundStyle(.secondary)
                .textCase(.uppercase)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal)
                .padding(.top, 12)
                .padding(.bottom, 8)

            Divider()

            nutrientRow("Energy", value: cache.caloriesPer100g, unit: "kcal")
            nutrientRow("Protein", value: cache.proteinPer100g, unit: "g")
            nutrientRow("Fat", value: cache.fatPer100g, unit: "g")
            nutrientRow("  of which saturated", value: cache.saturatedFatPer100g, unit: "g", isIndented: true)
            nutrientRow("Carbohydrates", value: cache.carbsPer100g, unit: "g")
            nutrientRow("  of which sugars", value: cache.sugarsPer100g, unit: "g", isIndented: true)
            nutrientRow("Fibre", value: cache.fiberPer100g, unit: "g")
            nutrientRow("Salt", value: cache.saltPer100g, unit: "g")
        }
        .background(Color.systemBackground)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    private func nutrientRow(_ label: String, value: Double?, unit: String, isIndented: Bool = false) -> some View {
        VStack(spacing: 0) {
            HStack {
                Text(label)
                    .font(isIndented ? .caption : .subheadline)
                    .foregroundStyle(isIndented ? .secondary : .primary)
                Spacer()
                if let v = value {
                    Text("\(v, specifier: "%.1f") \(unit)")
                        .font(.subheadline)
                        .monospacedDigit()
                } else {
                    Text("—")
                        .font(.subheadline)
                        .foregroundStyle(.tertiary)
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 8)

            Divider().padding(.leading)
        }
    }

    // MARK: - Disclaimer

    private var disclaimerCard: some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: "info.circle")
                .foregroundStyle(.secondary)
                .font(.subheadline)
            Text("Nutritional data is sourced from Open Food Facts and is estimated. Values may vary by brand and serving size. This is not a substitute for professional dietary advice.")
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .padding()
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.systemFill.opacity(0.5))
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }
}
