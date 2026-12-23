//
//  ViewsRunningLowHints.swift
//  Clearlist
//
//  V2: "Milk may be running low" on a grocery list's own screen (BRIEF §2.3). Home's estimate and Home's dismissals
//  (`HomeFactsCollector.runningLow`), two at most. A suggestion: nothing is added until the person taps Add.
//
//  Identifiers: `running-low-<name>`, `running-low-add-<name>`, `running-low-dismiss-<name>`. Words are OWNER REVIEW.
//

import Combine
import SwiftData
import SwiftUI

struct RunningLowHints: View {
    let list: ClearList
    let smartSuggestions: Bool

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var cards: [HomeCard] = []

    var body: some View {
        let theme = Theme.current
        VStack(spacing: 6) {
            ForEach(cards) { card in
                // At the largest sizes the words have the width to themselves, with the buttons below.
                let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
                    : AnyLayout(HStackLayout(spacing: 10))
                layout {
                    HStack(spacing: 10) {
                        Image(systemName: card.kind.symbol)
                            .appFont(size: 15)
                            .foregroundStyle(theme.textSecondary)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(HomeCardText.title(card)).appFont(size: 14, weight: .medium).foregroundStyle(theme.text)
                            Text(HomeCardText.detail(card, now: .now)).appFont(size: 12).foregroundStyle(theme.textSecondary)
                        }
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("running-low-\(card.name)")
                    }
                    HStack(spacing: 10) {
                        Button("Add") { add(card) }
                            .appFont(size: 15, weight: .semibold)
                            .foregroundStyle(theme.accent)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                            .buttonStyle(.plain)
                            .accessibilityLabel("Add \(card.name) to \(list.name)")
                            .accessibilityIdentifier("running-low-add-\(card.name)")
                        Button { dismiss(card) } label: {
                            Image(systemName: "xmark")
                                .appFont(size: 13, weight: .semibold)
                                .foregroundStyle(theme.textTertiary)
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Dismiss \(card.name) suggestion")
                        .accessibilityIdentifier("running-low-dismiss-\(card.name)")
                    }
                }
                .padding(.leading, 14)
                .padding(.vertical, 4)
                .styledCard()
                .padding(.horizontal, 16)
            }
        }
        .padding(.vertical, cards.isEmpty ? 0 : 4)
        .onAppear(perform: refresh)
        .onChange(of: smartSuggestions) { refresh() }
        .onChange(of: HomeFeedStore.shared.prefs) { refresh() }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave)
            .debounce(for: .milliseconds(600), scheduler: DispatchQueue.main)) { _ in refresh() }
    }

    private func refresh() {
        cards = HomeFactsCollector.runningLow(on: list, in: modelContext, accountScope: SupabaseManager.shared.accountLease.scope,
                                              smartSuggestions: smartSuggestions, prefs: HomeFeedStore.shared.prefs)
    }

    private func add(_ card: HomeCard) {
        guard let item = ListDetailView.addItem(named: HomeCardText.capitalised(card.name), to: list,
                                                smartSuggestions: smartSuggestions, in: modelContext) else { return }
        AccessibilityNotification.Announcement("Added \(item.name) to \(list.name)").post()
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        refresh()
    }

    private func dismiss(_ card: HomeCard) {
        HomeFeedStore.shared.change { $0.dismiss(card, now: .now) }
    }
}
