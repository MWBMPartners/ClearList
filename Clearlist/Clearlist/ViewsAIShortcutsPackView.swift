//
//  ViewsAIShortcutsPackView.swift
//  Clearlist
//
//  Shows pre-built AI Shortcut concepts with setup instructions.
//  Accessible from Settings → AI & Automation → AI Shortcuts Pack.
//

import SwiftUI
import Combine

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

    static let all: [ShortcutConcept] = [
        ShortcutConcept(
            emoji: "🍽️",
            name: "AI Meal Planner",
            description: "Ask ChatGPT or Claude to plan your weekly meals, then automatically add them to Clearlist with ingredients on your grocery list.",
            intentNames: ["Create Meal Plan", "Add to Grocery List"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add 'Ask ChatGPT' (or your preferred AI) action",
                "Prompt: 'Plan 7 dinners for the week with ingredients'",
                "Add Clearlist's 'Plan Meal' action for each day",
                "Add 'Add to Grocery List' to add all ingredients"
            ]
        ),
        ShortcutConcept(
            emoji: "📊",
            name: "AI Spending Analyst",
            description: "Export your spending data to an AI for personalised budget advice and spending pattern analysis.",
            intentNames: ["Export Analytics", "Get Spending Data"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add Clearlist's 'Export Analytics Data' action",
                "Add 'Ask ChatGPT' action",
                "Prompt: 'Analyse my grocery spending and suggest ways to save'",
                "Pass the export data as context"
            ]
        ),
        ShortcutConcept(
            emoji: "🥗",
            name: "AI Nutrition Review",
            description: "Get AI-powered nutrition advice based on your actual purchase history and NutriScore data.",
            intentNames: ["Nutrition Profile", "Export Analytics"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add Clearlist's 'Get Nutrition Profile' action",
                "Add 'Ask ChatGPT' action",
                "Prompt: 'Review my nutrition profile and suggest healthier swaps'",
                "Pass the nutrition data as context"
            ]
        ),
        ShortcutConcept(
            emoji: "🧳",
            name: "AI Trip Packer",
            description: "Tell an AI where you're going and have it generate a smart packing list tailored to your destination.",
            intentNames: ["Generate Packing List"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add 'Ask for Input' — destination and dates",
                "Add Clearlist's 'Generate Packing List' action",
                "Set destination, trip type, days, and weather from your input"
            ]
        ),
        ShortcutConcept(
            emoji: "🛒",
            name: "Quick Weekly Shop",
            description: "One-tap shortcut that reads your grocery list aloud, starts shopping mode, and can text the list to a partner.",
            intentNames: ["Read Grocery List", "Start Shopping"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add Clearlist's 'Read Grocery List' action",
                "Add 'Speak Text' action with the result",
                "Add Clearlist's 'Start Shopping' action",
                "Optionally add 'Send Message' to share the list"
            ]
        ),
        ShortcutConcept(
            emoji: "💰",
            name: "Budget Check",
            description: "Quick voice command to check your spending and get a budget alert if you're over target.",
            intentNames: ["Grocery Spending", "Get Spending Data"],
            setupSteps: [
                "Open the Shortcuts app",
                "Create a new shortcut",
                "Add Clearlist's 'Grocery Spending' action",
                "Add an 'If' action to check against your budget",
                "Add 'Show Notification' if over budget",
                "Assign to a Siri phrase like 'Budget check'"
            ]
        )
    ]
}
