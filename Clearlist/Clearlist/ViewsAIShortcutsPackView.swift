//
//  ViewsAIShortcutsPackView.swift
//  Clearlist
//
//  Shows pre-built AI Shortcut concepts with setup instructions.
//  Accessible from Settings → AI & Automation → AI Shortcuts Pack.
//

import SwiftUI

struct AIShortcutsPackView: View {
    private let shortcuts = ShortcutConcept.all

    var body: some View {
        List(shortcuts) { shortcut in
            ShortcutConceptCard(concept: shortcut)
        }
        .listStyle(.plain)
        .navigationTitle("AI Shortcuts Pack")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }
}

// MARK: - Shortcut Concept Card

private struct ShortcutConceptCard: View {
    let concept: ShortcutConcept

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text(concept.emoji)
                    .font(.title2)
                Text(concept.name)
                    .font(.system(size: 17, weight: .semibold))
            }

            Text(concept.description)
                .font(.subheadline)
                .foregroundStyle(.secondary)

            // Intent tags
            FlowLayout(spacing: 6) {
                ForEach(concept.intentNames, id: \.self) { name in
                    Text(name)
                        .font(.system(size: 11, weight: .medium))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(Color.secondarySystemBackground, in: Capsule())
                }
            }

            // Setup steps
            DisclosureGroup("How to set up") {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(Array(concept.setupSteps.enumerated()), id: \.offset) { i, step in
                        HStack(alignment: .top, spacing: 8) {
                            Text("\(i + 1).")
                                .font(.system(size: 13, weight: .semibold, design: .rounded))
                                .foregroundStyle(.secondary)
                            Text(step)
                                .font(.system(size: 13))
                        }
                    }
                }
                .padding(.top, 4)
            }
            .font(.system(size: 14, weight: .medium))
            .tint(Color(hex: "#2DD4BF"))

            // Open Shortcuts button
            #if canImport(UIKit) && !os(watchOS)
            Button {
                if let url = URL(string: "shortcuts://") {
                    UIApplication.shared.open(url)
                }
            } label: {
                Label("Open Shortcuts App", systemImage: "arrow.up.right.square")
                    .font(.system(size: 14, weight: .medium))
            }
            .buttonStyle(.borderless)
            #endif
        }
        .padding(.vertical, 6)
    }
}

// MARK: - Flow Layout (horizontal wrap)

private struct FlowLayout: Layout {
    var spacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let result = layout(in: proposal.width ?? 0, subviews: subviews)
        return result.size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let result = layout(in: bounds.width, subviews: subviews)
        for (index, position) in result.positions.enumerated() {
            subviews[index].place(at: CGPoint(x: bounds.minX + position.x, y: bounds.minY + position.y),
                                  proposal: ProposedViewSize(subviews[index].sizeThatFits(.unspecified)))
        }
    }

    private func layout(in maxWidth: CGFloat, subviews: Subviews) -> (size: CGSize, positions: [CGPoint]) {
        var positions: [CGPoint] = []
        var x: CGFloat = 0
        var y: CGFloat = 0
        var rowHeight: CGFloat = 0
        var maxX: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if x + size.width > maxWidth && x > 0 {
                x = 0
                y += rowHeight + spacing
                rowHeight = 0
            }
            positions.append(CGPoint(x: x, y: y))
            rowHeight = max(rowHeight, size.height)
            x += size.width + spacing
            maxX = max(maxX, x)
        }

        return (CGSize(width: maxX, height: y + rowHeight), positions)
    }
}

// MARK: - Shortcut Concept Model

struct ShortcutConcept: Identifiable {
    let id = UUID()
    let emoji: String
    let name: String
    let description: String
    let intentNames: [String]
    let setupSteps: [String]

    /// Every step names a real Clearlist action (by its Shortcuts title) or Siri phrase.
    /// Only "Export Analytics Data" returns a value another action can use; the other
    /// actions answer with a spoken/shown reply.
    static let all: [ShortcutConcept] = [
        ShortcutConcept(
            emoji: "🍽️",
            name: "AI Meal Planner",
            description: "Ask ChatGPT or Claude to plan your weekly meals, then add the ingredients straight to your Clearlist grocery list.",
            intentNames: ["Add to Grocery List"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add 'Ask ChatGPT' (or your preferred AI) action",
                "Prompt: 'Plan 7 dinners for the week. Reply with only the ingredients, as one comma-separated list'",
                "Add Clearlist's 'Add to Grocery List' action",
                "Set its Items to the AI's response"
            ]
        ),
        ShortcutConcept(
            emoji: "📊",
            name: "AI Spending Analyst",
            description: "Send your spending data to an AI for personalised budget advice and spending pattern analysis.",
            intentNames: ["Export Analytics Data"],
            setupSteps: [
                "In Clearlist Settings, turn on 'Read Lists' and 'Read Spending & Analytics'",
                "Open the Shortcuts app and create a new shortcut",
                "Add Clearlist's 'Export Analytics Data' action",
                "Add 'Ask ChatGPT' (or your preferred AI) action",
                "Prompt: 'Analyse my grocery spending and suggest ways to save'",
                "Include the 'Export Analytics Data' result in the prompt"
            ]
        ),
        ShortcutConcept(
            emoji: "🥗",
            name: "AI Nutrition Review",
            description: "Get AI nutrition advice based on your actual purchases and their Nutri-Scores.",
            intentNames: ["Export Analytics Data"],
            setupSteps: [
                "In Clearlist Settings, turn on 'Read Lists' and 'Read Spending & Analytics'",
                "Open the Shortcuts app and create a new shortcut",
                "Add Clearlist's 'Export Analytics Data' action",
                "Add 'Ask ChatGPT' (or your preferred AI) action",
                "Prompt: 'Using the nutrition section of this data, suggest healthier swaps'",
                "Include the 'Export Analytics Data' result in the prompt"
            ]
        ),
        ShortcutConcept(
            emoji: "🧳",
            name: "AI Trip Packer",
            description: "Tell Clearlist where you're going and for how long, and it builds a packing list for the trip.",
            intentNames: ["Generate Packing List"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add 'Ask for Input' for the destination, and another for the number of days",
                "Add Clearlist's 'Generate Packing List' action",
                "Set Destination and Days from your input; optionally set Trip Type and Weather",
                "Or just say 'Pack for a trip in Clearlist' to Siri"
            ]
        ),
        ShortcutConcept(
            emoji: "🛒",
            name: "Quick Weekly Shop",
            description: "One shortcut that reads out what's left on your grocery list, then opens Clearlist ready to shop.",
            intentNames: ["Read Grocery List", "Start Shopping"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add Clearlist's 'Read Grocery List' action — it reads out your unchecked items",
                "Add Clearlist's 'Start Shopping' action",
                "Name the shortcut (e.g. 'Weekly shop') and run it by saying that name to Siri"
            ]
        ),
        ShortcutConcept(
            emoji: "💰",
            name: "Budget Check",
            description: "A quick voice check of this month's grocery spending, with last month and top categories for context.",
            intentNames: ["Grocery Spending", "Get Spending Data"],
            setupSteps: [
                "No setup needed: say 'My grocery spending in Clearlist' to Siri for this month's total",
                "For more detail, open the Shortcuts app and create a new shortcut",
                "Add Clearlist's 'Get Spending Data' action — it adds last month and your top categories",
                "Name the shortcut 'Budget check' and run it by saying that name to Siri"
            ]
        )
    ]
}
