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
    static let timeout: Duration = .seconds(5)
    static let radiusMeters: CLLocationDistance = 50_000

    static func resolve(_ query: String, near place: Place?) async -> Place? {
        #if DEBUG
        if UITestPlaceSeed.isOn {
            return UITestPlaceSeed.places.first { $0.title.localizedCaseInsensitiveContains(query) }?.place
        }
        #endif
        return await withTaskGroup(of: Place?.self) { group in
            group.addTask { await search(query, near: place) }
            group.addTask {
                try? await Task.sleep(for: timeout)
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    private static func search(_ query: String, near place: Place?) async -> Place? {
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = query
        if let place {
            request.region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: place.latitude, longitude: place.longitude),
                                                latitudinalMeters: radiusMeters, longitudinalMeters: radiusMeters)
        }
        guard let item = try? await MKLocalSearch(request: request).start().mapItems.first else { return nil }
        return PlaceSearch.place(from: item, title: query, subtitle: "")
    }
}
