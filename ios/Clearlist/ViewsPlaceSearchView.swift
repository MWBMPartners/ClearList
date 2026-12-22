//
//  ViewsPlaceSearchView.swift
//  Clearlist
//
//  Find a Place (holiday plan M4, docs/plans/designs/M4-places-weather.md §4.2): the event sheet's
//  place picker. Type, tap a suggestion, and it comes back as a Place with its own time zone.
//  Search runs on the device (MapKit), so there's no network of ours and no quota.
//

import SwiftUI

struct PlaceSearchView: View {
    /// The place's text so far: a legacy typed place is the first query, which is how it gets upgraded.
    let initialQuery: String
    let onPick: (Place) -> Void

    @State private var search: PlaceSearch
    @State private var started = false
    @State private var searching = false
    /// F2 §4.2: an empty search opens with the keyboard up; one with a query shows its results with the keyboard down.
    @FocusState private var searchFocused: Bool

    /// `near` (F7 §3, docs/plans/designs/F7-suggest-dont-decide.md) looks for results around a point first: Add Stay's leg.
    init(initialQuery: String, near: TravelPoint? = nil, onPick: @escaping (Place) -> Void) {
        self.initialQuery = initialQuery
        self.onPick = onPick
        _search = State(initialValue: PlaceSearch.standard(near: near))
    }

    var body: some View {
        List {
            Group {
                if search.failed {
                    Section {
                        Text("Place search isn't available right now.")
                            .foregroundStyle(.secondary)
                            .accessibilityIdentifier("place-search-error")
                    }
                } else if search.showsNoResults {
                    Section {
                        Text("No places found")
                            .foregroundStyle(.secondary)
                            .accessibilityIdentifier("place-search-empty")
                    }
                }
                if !search.suggestions.isEmpty {
                    Section {
                        ForEach(search.suggestions) { suggestion in
                            Button { pick(suggestion) } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(suggestion.title)
                                        .font(.app(.body))
                                        .foregroundStyle(.primary)
                                    if !suggestion.subtitle.isEmpty {
                                        Text(suggestion.subtitle)
                                            .font(.app(.footnote))
                                            .foregroundStyle(.secondary)
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("place-result-\(suggestion.id)")
                        }
                    } footer: {
                        if search.resolveFailed {
                            Text("Couldn't find that place. Try another.")
                                .foregroundStyle(Color.warningText)
                                .accessibilityIdentifier("place-search-error")
                        }
                    }
                    .disabled(search.isResolving)
                } else if search.resolveFailed {
                    Section {
                        Text("Couldn't find that place. Try another.")
                            .foregroundStyle(Color.warningText)
                            .accessibilityIdentifier("place-search-error")
                    }
                }
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle("Find a Place")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $search.query, isPresented: $searching, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search for a place")
        #else
        .searchable(text: $search.query, isPresented: $searching, placement: .automatic, prompt: "Search for a place")
        #endif
        .searchFocused($searchFocused)
        .accessibilityIdentifier("place-search-field")
        .task {
            // After the push settles: focus asked for during a navigation transition is dropped.
            guard initialQuery.isEmpty else { return }
            try? await Task.sleep(for: .milliseconds(350))
            searchFocused = true
        }
        .toolbar {
            if search.isResolving {
                ToolbarItem(placement: .confirmationAction) {
                    ProgressView().accessibilityIdentifier("place-search-progress")
                }
            }
        }
        .onAppear {
            guard !started else { return }
            started = true
            search.query = initialQuery
        }
    }

    private func pick(_ suggestion: PlaceSearch.Suggestion) {
        Task {
            guard let place = await search.resolve(suggestion) else { return }
            // End the search before the page goes: closed with it active, iOS can leave the search bar over the page
            // underneath, in place of its Cancel and Add.
            searchFocused = false
            searching = false
            await Task.yield()
            onPick(place)
        }
    }
}
