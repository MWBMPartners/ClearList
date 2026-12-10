//
//  ServicesPlaceSearch.swift
//  Clearlist
//
//  Find a Place (holiday plan M4, docs/plans/designs/M4-places-weather.md
//  §4.2): search as you type with MapKit's completer, on the device (free, no
//  quota of ours, no call to our server), then resolve the tapped suggestion
//  to a Place with MapKit's own IANA time zone. The completer sits behind
//  `PlaceCompleting` so tests can drive the search without MapKit.
//

import CoreLocation
import Foundation
import MapKit
import Observation

/// One completer suggestion, with MapKit's completion object kept for resolving it.
struct PlaceCompletion {
    let title: String
    let subtitle: String
    /// The `MKLocalSearchCompletion` (opaque, so a test completer can pass anything).
    let token: AnyObject?

    init(title: String, subtitle: String, token: AnyObject? = nil) {
        self.title = title
        self.subtitle = subtitle
        self.token = token
    }
}

/// What `PlaceSearch` needs from MapKit: suggestions for a fragment, and a Place for one of them.
@MainActor protocol PlaceCompleting: AnyObject {
    /// The suggestions for the latest fragment.
    var onResults: (([PlaceCompletion]) -> Void)? { get set }
    /// The search failed (offline, throttled, no service).
    var onFailure: (() -> Void)? { get set }
    /// Searches for `fragment` (already trimmed, at least 2 characters), near `near` first when given (F7 §3).
    func search(_ fragment: String, near: TravelPoint?)
    /// Stops the current search; no results follow.
    func cancel()
    /// The first map item for `completion` as a bounded Place, or nil.
    func resolve(_ completion: PlaceCompletion) async -> Place?
}

/// `MKLocalSearchCompleter` for addresses and points of interest (it throttles itself, so there's no
/// debounce), and `MKLocalSearch` to resolve a completion.
@MainActor final class MapKitPlaceCompleter: NSObject, PlaceCompleting, MKLocalSearchCompleterDelegate {
    var onResults: (([PlaceCompletion]) -> Void)?
    var onFailure: (() -> Void)?
    private let completer = MKLocalSearchCompleter()

    override init() {
        super.init()
        completer.resultTypes = [.address, .pointOfInterest]
        completer.delegate = self
    }

    /// F7 §3 (docs/plans/designs/F7-suggest-dont-decide.md): `near` biases the completer to the region around it, as
    /// `PlanPlaceResolver` centres a plan's place on its stop. A completer belongs to one search, whose point never changes.
    func search(_ fragment: String, near: TravelPoint?) {
        if let near {
            completer.region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: near.lat, longitude: near.lng),
                                                  latitudinalMeters: PlanPlaceResolver.radiusMeters,
                                                  longitudinalMeters: PlanPlaceResolver.radiusMeters)
        }
        completer.queryFragment = fragment
    }

    func cancel() {
        completer.cancel()
    }

    func resolve(_ completion: PlaceCompletion) async -> Place? {
        guard let token = completion.token as? MKLocalSearchCompletion else { return nil }
        let search = MKLocalSearch(request: MKLocalSearch.Request(completion: token))
        guard let item = try? await search.start().mapItems.first else { return nil }
        return PlaceSearch.place(from: item, title: completion.title, subtitle: completion.subtitle)
    }

    // The completer calls its delegate on the main queue it was created on.
    nonisolated func completerDidUpdateResults(_ completer: MKLocalSearchCompleter) {
        MainActor.assumeIsolated {
            onResults?(completer.results.map { PlaceCompletion(title: $0.title, subtitle: $0.subtitle, token: $0) })
        }
    }

    nonisolated func completer(_ completer: MKLocalSearchCompleter, didFailWithError error: Error) {
        MainActor.assumeIsolated { onFailure?() }
    }
}

/// The place search's state for `PlaceSearchView`: type into `query`, show `suggestions` (the first 8),
/// and `resolve` the one tapped.
@MainActor @Observable
final class PlaceSearch {
    struct Suggestion: Identifiable, Equatable {
        /// Its position in the results (`place-result-<id>`).
        let id: Int
        let title: String
        let subtitle: String
    }

    static let maxSuggestions = 8
    /// Shorter queries (in characters, once trimmed) show nothing and ask nothing.
    static let minimumQuery = 2

    private(set) var suggestions: [Suggestion] = []
    /// The completer failed for the current query ("Place search isn't available right now.").
    private(set) var failed = false
    /// A query has been sent and hasn't been answered yet (so "No places found" waits).
    private(set) var isSearching = false
    /// A tapped suggestion is being resolved (the rows are disabled, a progress view shows).
    private(set) var isResolving = false
    /// The last resolve found no place ("Couldn't find that place. Try another.").
    private(set) var resolveFailed = false

    /// The search text. Trimmed, under 2 characters clears the results; otherwise it's searched.
    var query = "" { didSet { update() } }

    /// Whether the current query was answered with nothing ("No places found").
    var showsNoResults: Bool {
        !isSearching && !failed && suggestions.isEmpty && Self.trimmed(query).count >= Self.minimumQuery
    }

    @ObservationIgnored private let completer: PlaceCompleting
    /// F7 §3: the point results are looked for near first (Add Stay's leg), or nil.
    @ObservationIgnored let near: TravelPoint?
    /// MapKit's completions, alongside `suggestions` (same order).
    @ObservationIgnored private var completions: [PlaceCompletion] = []

    /// The search the place picker uses: MapKit's, or in UI tests a canned one (`UITestPlaceSeed`).
    static func standard(near: TravelPoint? = nil) -> PlaceSearch {
        #if DEBUG
        if UITestPlaceSeed.isOn { return PlaceSearch(completer: UITestPlaceSeed.Completer(), near: near) }
        #endif
        return PlaceSearch(near: near)
    }

    init(completer: PlaceCompleting? = nil, near: TravelPoint? = nil) {
        self.completer = completer ?? MapKitPlaceCompleter()
        self.near = near
        self.completer.onResults = { [weak self] in self?.receive($0) }
        self.completer.onFailure = { [weak self] in self?.receiveFailure() }
    }

    /// The tapped suggestion's place (bounded, with MapKit's zone), or nil; nil sets `resolveFailed`.
    /// One resolve at a time.
    func resolve(_ suggestion: Suggestion) async -> Place? {
        guard !isResolving, completions.indices.contains(suggestion.id) else { return nil }
        let completion = completions[suggestion.id]
        guard completion.title == suggestion.title, completion.subtitle == suggestion.subtitle else { return nil }
        isResolving = true
        resolveFailed = false
        let place = await completer.resolve(completion).flatMap(ServerBounds.place)
        isResolving = false
        resolveFailed = place == nil
        return place
    }

    /// A map item as a Place: its name (else the suggestion's title), its short address (else the
    /// subtitle), its coordinate, Apple's place ID and MapKit's IANA zone, within `ServerBounds.place`.
    nonisolated static func place(from item: MKMapItem, title: String, subtitle: String) -> Place? {
        let coordinate = item.location.coordinate
        let name = item.name.flatMap { trimmed($0).isEmpty ? nil : $0 } ?? title
        return ServerBounds.place(Place(name: name, address: item.address?.shortAddress ?? subtitle,
                                        latitude: coordinate.latitude, longitude: coordinate.longitude,
                                        appleMapsID: item.identifier?.rawValue, timeZoneID: item.timeZone?.identifier))
    }

    // MARK: Completer

    private func update() {
        let text = Self.trimmed(query)
        resolveFailed = false
        failed = false
        guard text.count >= Self.minimumQuery else {
            completer.cancel()
            completions = []
            if !suggestions.isEmpty { suggestions = [] }
            isSearching = false
            return
        }
        isSearching = true
        completer.search(text, near: near)
    }

    private func receive(_ results: [PlaceCompletion]) {
        // A late answer for a query that has since been cleared is ignored.
        guard Self.trimmed(query).count >= Self.minimumQuery else { return }
        completions = Array(results.prefix(Self.maxSuggestions))
        suggestions = completions.enumerated().map { Suggestion(id: $0.offset, title: $0.element.title, subtitle: $0.element.subtitle) }
        failed = false
        isSearching = false
    }

    private func receiveFailure() {
        guard Self.trimmed(query).count >= Self.minimumQuery else { return }
        completions = []
        suggestions = []
        failed = true
        isSearching = false
    }

    nonisolated private static func trimmed(_ text: String) -> String {
        text.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
