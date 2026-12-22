//
//  ViewsKitchenHints.swift
//  Clearlist
//
//  The price estimate and "use up what you bought" rows on a recipe and a week's plan (ClearList V2 Phase 6). Both are
//  hints: they show nothing without something to show, and change nothing. Words are OWNER REVIEW.
//
//  Identifiers: `kitchen-estimate`, `kitchen-reuse-<name>`.
//

import SwiftUI

struct KitchenEstimateSection: View {
    let estimate: Kitchen.Estimate?

    var body: some View {
        let theme = Theme.current
        if let estimate {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text("About \(MinorUnits.text(estimate.minor, code: estimate.currency))")
                        .appFont(size: 17, weight: .semibold).foregroundStyle(theme.text)
                    Text(detail(estimate)).appFont(size: 13).foregroundStyle(theme.textSecondary)
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("kitchen-estimate")
            } header: {
                StyleSectionTitle(title: "Estimated cost")
            }
            .styledRow()
        }
    }

    private func detail(_ estimate: Kitchen.Estimate) -> String {
        "\(estimate.priced) of \(estimate.of) ingredients have a price on your receipts, one of each as last paid. "
            + "Oldest price from \(Kitchen.age(estimate.oldestDays))."
    }
}

struct KitchenReuseSection: View {
    let reuse: [Kitchen.Reuse]
    let open: (String) -> Void

    var body: some View {
        let theme = Theme.current
        if !reuse.isEmpty {
            Section {
                ForEach(reuse, id: \.id) { found in
                    Button { open(found.id) } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(found.planned ? "\(found.name) · on this week's plan" : found.name)
                                .appFont(size: 16).foregroundStyle(theme.text)
                            Text(found.text).appFont(size: 12).foregroundStyle(theme.textSecondary)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("kitchen-reuse-\(found.name)")
                }
            } header: {
                StyleSectionTitle(title: "Use up what you bought")
            }
            .styledRow()
        }
    }
}
