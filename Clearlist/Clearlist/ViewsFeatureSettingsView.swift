//
//  ViewsFeatureSettingsView.swift
//  Clearlist
//
//  Lets users toggle feature groups on/off to reduce the app's footprint.
//  Shows usage stats and estimated memory savings.
//

import SwiftUI
import Combine

// MARK: - Feature Settings View

struct FeatureSettingsView: View {

    @ObservedObject private var featureManager = FeatureManager.shared
    private let engagementTracker = EngagementTracker.shared

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        List {
            summarySection
            featuresList
            engagementSection
            resetSection
        }
        .navigationTitle("Feature Manager")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }

    // MARK: - Summary

    private var summarySection: some View {
        Section {
            VStack(spacing: 12) {
                HStack {
                    Image(systemName: "gauge.with.dots.needle.33percent")
                        .font(.title2)
                        .foregroundStyle(accentColor)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(featureManager.activeFeatureCount) of \(FeatureGroup.allCases.count) features active")
                            .font(.system(size: 15, weight: .semibold))
                        if featureManager.estimatedMemorySavingsMB > 0 {
                            Text("~\(Int(featureManager.estimatedMemorySavingsMB)) MB memory saved from disabled features")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                }

                Text("Disable features you don't use to reduce memory usage and simplify the app. Core list functionality is always available.")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            }
            .padding(.vertical, 4)
        }
    }

    // MARK: - Features List

    private var featuresList: some View {
        Section("Features") {
            ForEach(FeatureGroup.allCases) { feature in
                featureRow(feature)
            }
        }
    }

    private func featureRow(_ feature: FeatureGroup) -> some View {
        Toggle(isOn: Binding(
            get: { featureManager.isEnabled(feature) },
            set: { _ in featureManager.toggle(feature) }
        )) {
            HStack(spacing: 12) {
                Image(systemName: feature.icon)
                    .font(.system(size: 16))
                    .foregroundStyle(featureManager.isEnabled(feature) ? accentColor : .secondary)
                    .frame(width: 24)

                VStack(alignment: .leading, spacing: 2) {
                    Text(feature.displayName)
                        .font(.system(size: 15, weight: .medium))
                    Text(feature.description)
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)

                    let usage = featureManager.usageCount(feature)
                    if usage > 0 {
                        Text("Used \(usage) time\(usage == 1 ? "" : "s")")
                            .font(.system(size: 10))
                            .foregroundStyle(.tertiary)
                    } else if featureManager.isEnabled(feature) {
                        Text("Never used — consider disabling")
                            .font(.system(size: 10))
                            .foregroundStyle(.orange)
                    }
                }
            }
        }
        .tint(accentColor)
    }

    // MARK: - Engagement Scores

    private var engagementSection: some View {
        Section {
            DisclosureGroup {
                ForEach(EngageableFeature.allCases, id: \.rawValue) { feature in
                    let stats = engagementTracker.stats(for: feature)
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(feature.displayName)
                                .font(.system(size: 13, weight: .medium))
                            Text("\(stats.interactions) used, \(stats.dismissals) dismissed")
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        prominenceBadge(for: engagementTracker.prominence(for: feature))
                    }
                }
            } label: {
                Label("Suggestion Prominence", systemImage: "slider.horizontal.3")
            }
        } header: {
            Text("Adaptive Behaviour")
        } footer: {
            Text("Suggestions and notifications automatically reduce in prominence when you dismiss them. Interact with a suggestion to boost it back.")
        }
    }

    private func prominenceBadge(for level: ProminenceLevel) -> some View {
        let (text, color): (String, Color) = {
            switch level {
            case .full:       return ("Full", .green)
            case .reduced:    return ("Reduced", .orange)
            case .minimal:    return ("Minimal", .red)
            case .suppressed: return ("Hidden", .secondary)
            }
        }()

        return Text(text)
            .font(.system(size: 10, weight: .semibold))
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(color.opacity(0.15), in: Capsule())
            .foregroundStyle(color)
    }

    // MARK: - Reset

    private var resetSection: some View {
        Section {
            Button("Reset All Engagement Scores") {
                engagementTracker.resetAll()
            }
            .foregroundStyle(.red)
        } footer: {
            Text("Restores all suggestions and notifications to full prominence.")
        }
    }
}
