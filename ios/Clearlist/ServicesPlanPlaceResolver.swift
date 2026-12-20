//
//  ServicesPlanPlaceResolver.swift
//  Clearlist
//
//  Resolves the `@ place` of an add-bar plan (holiday plan M5, docs/plans/designs/M5-trips.md §6.6) on the device with
//  MapKit's natural-language search, around the stop's place when it has one. First map item wins; nothing within
//  5 seconds keeps the text as the plan's first notes line ("📍 query"). Never UIKit.
//

import Foundation
import MapKit

@MainActor
enum PlanPlaceResolver {
    nonisolated static let timeout: Duration = .seconds(5)
    static let radiusMeters: CLLocationDistance = 50_000

    static func resolve(_ query: String, near place: Place?, timeout limit: Duration = PlanPlaceResolver.timeout,
                        search: @escaping @Sendable (String, Place?) async -> Place? = { await search($0, near: $1) }) async -> Place? {
        #if DEBUG
        if UITestPlaceSeed.isOn {
            return UITestPlaceSeed.places.first { $0.title.localizedCaseInsensitiveContains(query) }?.place
        }
        #endif
        return await withTaskGroup(of: Place?.self) { group in
            group.addTask { await search(query, place) }
            group.addTask {
                try? await Task.sleep(for: limit)
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    /// The natural-language search, centred on the stop's place when it has one.
    static func request(_ query: String, near place: Place?) -> MKLocalSearch.Request {
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = query
        if let place {
            request.region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: place.latitude, longitude: place.longitude),
                                                latitudinalMeters: radiusMeters, longitudinalMeters: radiusMeters)
        }
        return request
    }

    /// The first map item as a place (carrying its own zone), titled by the query when it has no name.
    static func place(from items: [MKMapItem], query: String) -> Place? {
        guard let item = items.first else { return nil }
        return PlaceSearch.place(from: item, title: query, subtitle: "")
    }

    private static func search(_ query: String, near place: Place?) async -> Place? {
        guard let response = try? await MKLocalSearch(request: request(query, near: place)).start() else { return nil }
        return self.place(from: response.mapItems, query: query)
    }
}
