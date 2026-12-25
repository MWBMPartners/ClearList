//
//  ViewsInboxLearned.swift
//  Clearlist
//
//  What ClearList has learned on this device (ClearList V2 G8): on V1's Learned Rules screen, one switch for what learned
//  rules file by themselves (for all filing by itself, where the server can't stop just those) and the places usually
//  chosen, each with its reason and Forget; in the inbox, a weekly "What I learned" card, and the offer to file things by
//  itself once the person's own filing has shown where they go.
//  Worked out here, with no request. Words are OWNER REVIEW.
//
//  Identifiers: `inbox-learned-auto`, `inbox-learned-auto-note`, `inbox-learned-place-<key>`,
//  `inbox-learned-forget-<key>`, `inbox-learned-card`, `inbox-learned-card-open`, `inbox-learned-card-dismiss`,
//  `filing-offer`, `filing-offer-yes`, `filing-offer-no`.
//

import SwiftUI

/// The places usually chosen, with the names they go by now; a rule whose place is gone says so.
@MainActor
private func placeName(_ rule: DestinationRule, _ containers: [DestinationContainer]) -> String {
    InboxDestinationText.title(rule.choice, name: containers.first { $0.id == rule.choice.id }?.name)
}

/// Sections at the top of the Learned Rules list.
struct InboxLearnedSections: View {
    var store: InboxStore = .shared
    /// The switch moved: the rules below say something else about themselves now.
    var changed: () -> Void = {}

    @State private var settings = InboxSettingsModel()
    @State private var rules: [DestinationRule] = []
    @State private var containers: [DestinationContainer] = []

    var body: some View {
        Section {
            Toggle(settings.learnedFiling == nil ? "Let ClearList File by Itself" : "Let Learned Rules File by Themselves", isOn: Binding(
                get: { settings.settings.autoFile && settings.learnedFiling != false },
                set: { on in
                    Task {
                        if settings.learnedFiling == nil { await settings.setAutoFile(on) } else { await settings.setLearnedFiling(on) }
                        changed()
                    }
                }))
                // Learned rules file nothing while filing by itself is off, so there is nothing to switch.
                .disabled(!settings.isLoaded || settings.isSaving || !settings.settings.autoFileAvailable
                    || (settings.learnedFiling != nil && !settings.settings.autoFile))
                .accessibilityIdentifier("inbox-learned-auto")
        } footer: {
            Group {
                VStack(alignment: .leading, spacing: 6) {
                    if settings.isLoaded { Text(InboxLearnedText.approvalNote(filesByItself: settings.settings.autoFile,
                                                                             learned: settings.learnedFiling ?? true)) }
                    if let message = settings.message { Text(message).foregroundStyle(Color.warningText) }
                }
                .accessibilityIdentifier("inbox-learned-auto-note")
            }
            .sectionNote()
        }
        .styledRow()
        .task {
            reload()
            await settings.loadWithLearned()
        }
        if !rules.isEmpty {
            Section {
                ForEach(rules, id: \.key) { rule in
                    VStack(alignment: .leading, spacing: 4) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(InboxLearnedText.scope(rule.key)).appFont(size: 17, weight: .semibold)
                            Text(placeName(rule, containers)).appFont(size: 15)
                            Text(InboxLearnedText.reason(rule)).appFont(size: 13).foregroundStyle(.secondary)
                        }
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("inbox-learned-place-\(rule.key)")
                        Button("Forget", role: .destructive) { forget(rule) }
                            .buttonStyle(.bordered)
                            .frame(minHeight: 44)
                            .accessibilityLabel("Forget \(InboxLearnedText.scope(rule.key))")
                            .accessibilityIdentifier("inbox-learned-forget-\(rule.key)")
                    }
                    .padding(.vertical, 4)
                }
            } header: {
                StyleSectionTitle(title: "Places You Usually Choose")
            } footer: {
                Text("Kept only on this iPhone. They are suggested, never filed without you.").sectionNote()
            }
            .styledRow()
        }
    }

    private func reload() {
        rules = DestinationLearning.rules(store.learning.state, today: InboxLearningStore.today())
        containers = store.places().containers
    }

    private func forget(_ rule: DestinationRule) {
        store.resetLearned(rule.key)
        reload()
        AccessibilityNotification.Announcement("Forgotten").post()
    }
}

/// "T-Shirt from Abercrombie & Fitch: the last 5 went to Summer": one offer at a time, and nothing changes without a yes.
struct FilingOfferSection: View {
    let store: InboxStore
    @State private var working = false

    var body: some View {
        if let offer = store.offer {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(verbatim: offer.about).appFont(size: 17, weight: .semibold)
                        Text("The last \(offer.found.run) went to \(offer.list). ClearList can put the next ones there without asking.").appFont(size: 15)
                        if offer.shared { Text("Other people see this list.").sectionNote() }
                    }
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("filing-offer")
                    AdaptiveButtons {
                        Button("Yes, File Them") { answer(offer, yes: true) }
                            .prominentButton()
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("filing-offer-yes")
                        Button("Not Now") { answer(offer, yes: false) }
                            .buttonStyle(.bordered)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("filing-offer-no")
                    }
                }
                .padding(.vertical, 4)
            } header: {
                StyleSectionTitle(title: "File These by Itself?")
            }
            .disabled(working)
            .styledRow()
        }
    }

    private func answer(_ offer: FilingOffer, yes: Bool) {
        guard !working else { return }
        working = true
        Task {
            defer { working = false }
            await store.answer(offer, yes: yes)
            AccessibilityNotification.Announcement(yes ? "ClearList files these by itself now" : "ClearList keeps asking").post()
        }
    }
}

/// "What I learned", in the inbox: only when there is something new, and at most weekly.
struct InboxLearnedCardSection: View {
    let news: [DestinationRule]
    let store: InboxStore
    let dismiss: () -> Void

    var body: some View {
        if !news.isEmpty {
            let containers = store.places().containers
            Section {
                ForEach(news.prefix(3), id: \.key) { rule in
                    Text("\(InboxLearnedText.scope(rule.key)): \(placeName(rule, containers))")
                        .appFont(size: 15)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if news.count > 3 { Text("And \(news.count - 3) more").appFont(size: 13).foregroundStyle(.secondary) }
                NavigationLink {
                    Pushed { InboxRulesView() }
                } label: {
                    Label("See What I've Learned", systemImage: "wand.and.stars")
                }
                .accessibilityIdentifier("inbox-learned-card-open")
                Button("Dismiss", action: dismiss)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("inbox-learned-card-dismiss")
            } header: {
                // Named here: on the section it would take the place of each row's own identifier.
                StyleSectionTitle(title: "What I Learned")
                    .accessibilityIdentifier("inbox-learned-card")
            }
            .styledRow()
        }
    }
}
