//
//  ViewsInboxItemPlaces.swift
//  Clearlist
//
//  Where a thing of any kind can be saved (ClearList V2 A12, UNI-03): the places that fit, best first, each with why,
//  from `DestinationSuggest`; every other place; and "Keep for Later". One tap saves. Only what the rules would
//  preselect is marked as suggested; otherwise the person is asked. Where none of the lists fits, a new one is suggested
//  by name (`InboxChooserView`'s card), and one can always be made. Words are OWNER REVIEW. Android: `InboxItemViews.kt`.
//
//  Identifiers (`<id>` is the lower-case action id): `inbox-suggestion-<id>` (the preselected place's mark),
//  `inbox-save-to-<id>` (the first place), `inbox-place-<id>-<list id>` (the rest), `inbox-change-<id>` (Show all),
//  `inbox-new-list-<id>`, `inbox-keep-<id>`, `inbox-asked-again-<id>`.
//

import SwiftUI

struct InboxItemPlacesView: View {
    let action: InboxActionRow
    let store: InboxStore
    let title: String
    @Binding var working: Bool
    let correction: () throws -> InboxJSON?
    let keep: () -> Void
    let finished: (InboxStore.ChoiceOutcome) -> Void

    @State private var model: InboxChoiceModel?
    @State private var showsAll = false
    /// A list to make is suggested, or a place was picked: that card stands alone, the other places behind "Change…".
    @State private var isCard = false
    @State private var picked: Destination?
    @State private var namesList = false

    /// Places offered before "Show all" when nothing is suggested.
    private static let shown = 6

    private var id: String { action.id.uuidString.lowercased() }
    private var unnamed: Bool { title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            if let model {
                if !isCard, let again = action.handedBack {
                    Text(InboxDestinationText.askedAgain(again.reason))
                        .appFont(size: 13)
                        .foregroundStyle(Color.warningText)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("inbox-asked-again-\(id)")
                }
                rows(model)
            }
        }
        .disabled(working)
        .task(id: "\(action.version) \(store.levels.count) \(store.learningRevision)") {
            let made = InboxChoiceModel.make(action: action, store: store, details: nil)
            model = made
            // It stays once shown: the list, once made, is no longer a new one.
            if made.newListName != nil { isCard = true }
        }
        .sheet(isPresented: $namesList) {
            if let model {
                InboxDestinationPicker(model: model, start: InboxChoiceModel.newList) { destination, name in
                    let place = name.map { Destination(calendar: false, kind: "list", id: store.makeList(named: $0, isGrocery: false).uuidString.lowercased()) }
                        ?? destination
                    (picked, isCard) = (place, true)
                    save(place)
                }
            }
        }
    }

    @ViewBuilder
    private func rows(_ model: InboxChoiceModel) -> some View {
        Text("Save to")
            .appFont(size: 15, weight: .semibold)
            .accessibilityAddTraits(.isHeader)
        if unnamed { note("Give it a name first.") }
        if isCard {
            InboxChooserView(action: action, store: store, details: nil, ruleNote: nil, start: picked, working: $working,
                             correction: correction, finished: finished) { EmptyView() }
                .disabled(unnamed)
        } else {
            places(model)
        }
        Button(action: keep) {
            row(symbol: "tray.and.arrow.down", name: String(localized: "Keep for Later"),
                why: String(localized: "A private list for things with no other home"), marked: false)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("inbox-keep-\(id)")
    }

    @ViewBuilder
    private func places(_ model: InboxChoiceModel) -> some View {
        let places = DestinationSuggest.eligible(model.containers)
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        let suggested = model.suggestions.filter { suggestion in places.contains { $0.id == suggestion.id } }
        let others = places.filter { place in !suggested.contains { $0.id == place.id } }
        let visible = showsAll ? others : suggested.isEmpty ? Array(others.prefix(Self.shown)) : []

        if model.check?.match == "close" { note("Both of these fit. Which one?") }
        ForEach(Array(suggested.enumerated()), id: \.element.id) { index, suggestion in
            place(name: model.title(suggestion.destination), why: why(suggestion, model),
                  marked: index == 0 && model.preselect, destination: suggestion.destination,
                  identifier: index == 0 ? "inbox-save-to-\(id)" : "inbox-place-\(id)-\(suggestion.id ?? "")")
        }
        ForEach(visible, id: \.id) { container in
            place(name: model.name(container.id) ?? container.name, why: nil, marked: false,
                  destination: Destination(calendar: false, kind: container.kind, id: container.id),
                  identifier: "inbox-place-\(id)-\(container.id)")
        }
        if !showsAll && others.count > visible.count {
            Button { showsAll = true } label: {
                Text("Show all").appFont(size: 15, weight: .medium).frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityIdentifier("inbox-change-\(id)")
        }
        // Beside the whole list of places: none may fit.
        if showsAll || suggested.isEmpty || others.isEmpty {
            Button { namesList = true } label: { row(symbol: "plus.circle", name: String(localized: "New List…"), why: nil, marked: false) }
                .buttonStyle(.plain)
                .disabled(unnamed)
                .accessibilityIdentifier("inbox-new-list-\(id)")
        }
    }

    private func note(_ words: LocalizedStringKey) -> some View {
        Text(words).appFont(size: 13).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
    }

    private func place(name: String, why: String?, marked: Bool, destination: Destination, identifier: String) -> some View {
        Button { save(destination) } label: { row(symbol: "plus", name: name, why: why, marked: marked) }
            .buttonStyle(.plain)
            .disabled(unnamed)
            .accessibilityIdentifier(identifier)
    }

    private func row(symbol: String, name: String, why: String?, marked: Bool) -> some View {
        let theme = Theme.current
        return HStack(spacing: 10) {
            Image(systemName: symbol)
                .appFont(size: 15)
                .foregroundStyle(theme.accent)
                .frame(minWidth: 22)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                if marked {
                    Label("Suggested", systemImage: "sparkles")
                        .appFont(size: 12, weight: .semibold)
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("inbox-suggestion-\(id)")
                }
                Text(name).appFont(size: 16, weight: marked ? .semibold : .regular)
                if let why { Text(why).appFont(size: 12).foregroundStyle(.secondary) }
            }
            .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(.vertical, 6)
        .padding(.horizontal, marked ? 8 : 0)
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        .overlay {
            // Dashed as every suggestion is, so it isn't told apart by grey alone.
            if marked {
                RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
                    .strokeBorder(Color.secondary, style: StrokeStyle(lineWidth: 1, dash: [5, 4]))
            }
        }
    }

    private func why(_ suggestion: DestinationSuggestion, _ model: InboxChoiceModel) -> String? {
        switch suggestion.reason {
        case "startedHere": String(localized: "You started here")
        case "rule": String(localized: "Your rule")
        case "related": String(localized: "It belongs with something here")
        case "purpose": String(localized: "Fits: \((suggestion.words ?? []).joined(separator: ", "))")
        case "learned" where suggestion.by == "what" || suggestion.by == "concept":
            String(localized: "Chosen for things like it, in a row: \(suggestion.count ?? DestinationLearning.threshold)")
        default: InboxDestinationText.reason(suggestion, shape: model.shape)
        }
    }

    private func save(_ destination: Destination) {
        guard !working, !unnamed else { return }
        let payload: InboxJSON?
        do { payload = try correction() }
        catch let error as InboxEditError { finished(.refused(error.message)); return }
        catch { finished(.refused(String(localized: "That can't be saved. Check the details."))); return }
        working = true
        Task {
            defer { working = false }
            finished(await store.choose(action, destination, payload: payload))
        }
    }
}
