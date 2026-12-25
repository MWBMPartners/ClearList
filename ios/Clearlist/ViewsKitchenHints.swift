//
//  ViewsKitchenHints.swift
//  Clearlist
//
//  The price estimate and "use up what you bought" on a recipe and a week's plan (ClearList V2 Phase 6). Both are hints:
//  they show nothing without something to show, and change nothing. Words are OWNER REVIEW.
//
//  Identifiers: `kitchen-estimate`, `kitchen-reuse-<name>`.
//

import SwiftUI

struct KitchenEstimateLine: View {
    let estimate: Kitchen.Estimate?

    var body: some View {
        if let estimate {
            PageNote("About \(MinorUnits.text(estimate.minor, code: estimate.currency)). \(estimate.priced) of \(estimate.of) ingredients have a "
                + "price on your receipts, one of each as last paid. Oldest price from \(Kitchen.age(estimate.oldestDays)).")
                .accessibilityIdentifier("kitchen-estimate")
        }
    }
}

struct KitchenReuseSection: View {
    let reuse: [Kitchen.Reuse]
    let open: (String) -> Void

    var body: some View {
        if !reuse.isEmpty {
            PageSection("Use up what you bought") {
                ForEach(reuse, id: \.id) { found in
                    Button { open(found.id) } label: {
                        PageRow(found.planned ? "\(found.name) · on this week's plan" : found.name, detail: found.text) { PageChevron() }
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("kitchen-reuse-\(found.name)")
                }
            }
        }
    }
}
