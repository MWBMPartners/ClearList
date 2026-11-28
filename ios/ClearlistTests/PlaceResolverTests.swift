//
//  PlaceResolverTests.swift
//  ClearlistTests
//
//  IOS-T39: the add-bar `@ place` resolver takes the first map item's zone and coordinates, falls back to the query as
//  the name, gives up after its timeout, and the travel opener hands the right URL to the system (a fake launcher:
//  no app opens, no network).
//

import CoreLocation
import Foundation
import MapKit
import Testing
@testable import Clearlist

private func mapItem(_ name: String?, lat: Double, lon: Double, zone: String?) -> MKMapItem {
    let item = MKMapItem(location: CLLocation(latitude: lat, longitude: lon), address: nil)
    item.name = name
    item.timeZone = zone.flatMap(TimeZone.init(identifier:))
    return item
}

@MainActor
@Suite struct PlaceResolverTests {

    @Test func resolverTakesTheFirstMatchesZone() {
        let items = [mapItem("Sagrada Família", lat: 41.4036, lon: 2.1744, zone: "Europe/Madrid"),
                     mapItem("Sagrada Família Chapel", lat: 51.5, lon: -0.12, zone: "Europe/London")]
        let place = PlanPlaceResolver.place(from: items, query: "sagrada")
        #expect(place?.name == "Sagrada Família")
        #expect(place?.timeZoneID == "Europe/Madrid")
        #expect(place?.latitude == 41.4036 && place?.longitude == 2.1744)
        #expect(PlanPlaceResolver.place(from: [], query: "nowhere") == nil)
    }

    @Test func aBlankNamedItemIsTitledByTheQueryAndAZonelessOneHasNoZoneID() {
        let place = PlanPlaceResolver.place(from: [mapItem("", lat: 48.85, lon: 2.35, zone: nil)], query: "louvre")
        #expect(place?.name == "louvre")
        #expect(place?.timeZoneID == nil)
        // MapKit names an item made from a bare location "Unknown Location"; that name is kept, not the query.
        #expect(PlanPlaceResolver.place(from: [mapItem(nil, lat: 48.85, lon: 2.35, zone: nil)], query: "louvre")?.name == "Unknown Location")
        // Today's behaviour: a blank-named item is also the query's.
        #expect(PlanPlaceResolver.place(from: [mapItem("  ", lat: 48.85, lon: 2.35, zone: "Europe/Paris")], query: "louvre")?.name == "louvre")
    }

    @Test func theSearchIsCentredOnTheStopsPlaceWithin50Km() {
        let near = Place(name: "Barcelona", latitude: 41.38, longitude: 2.17, timeZoneID: "Europe/Madrid")
        let request = PlanPlaceResolver.request("tapas", near: near)
        #expect(request.naturalLanguageQuery == "tapas")
        #expect(request.region.center.latitude == 41.38 && request.region.center.longitude == 2.17)
        #expect(PlanPlaceResolver.radiusMeters == 50_000)
        // The region is 50 km across (about 0.45 degrees of latitude), not 50 km each way.
        #expect(abs(request.region.span.latitudeDelta - 50_000 / 111_000) < 0.02)
        // No place: no region set (MapKit's default is the whole world).
        #expect(PlanPlaceResolver.request("tapas", near: nil).naturalLanguageQuery == "tapas")
    }

    @Test func resolveReturnsWhatTheSearchFindsAndPassesTheNearPlace() async {
        let near = Place(name: "Barcelona", latitude: 41.38, longitude: 2.17)
        let found = Place(name: "Sagrada", latitude: 41.4, longitude: 2.17, timeZoneID: "Europe/Madrid")
        let seen = LockedBox<[String]>([])
        let place = await PlanPlaceResolver.resolve("sagrada", near: near, search: { query, nearPlace in
            seen.mutate { $0.append("\(query)|\(nearPlace?.name ?? "-")") }
            return found
        })
        #expect(place == found)
        #expect(seen.value == ["sagrada|Barcelona"])
    }

    @Test func resolveGivesUpAtTheTimeout() async {
        let clock = ContinuousClock()
        let start = clock.now
        let place = await PlanPlaceResolver.resolve("slow", near: nil, timeout: .milliseconds(50), search: { _, _ in
            try? await Task.sleep(for: .seconds(30))
            return Place(name: "late", latitude: 0, longitude: 0)
        })
        #expect(place == nil)
        #expect(clock.now - start < .seconds(10))
        #expect(PlanPlaceResolver.timeout == .seconds(5))
    }

    @Test func aSearchThatFindsNothingResolvesToNil() async {
        let place = await PlanPlaceResolver.resolve("zzz", near: nil, search: { _, _ in nil })
        #expect(place == nil)
    }
}

final class LockedBox<Value>: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: Value
    init(_ value: Value) { stored = value }
    var value: Value { lock.lock(); defer { lock.unlock() }; return stored }
    func mutate(_ change: (inout Value) -> Void) { lock.lock(); defer { lock.unlock() }; change(&stored) }
}

private final class FakeLauncher: URLLaunching {
    var plain: [URL] = []
    var universal: [URL] = []
    var universalResult = true
    func open(_ url: URL) { plain.append(url) }
    func open(_ url: URL, universalLinksOnly: Bool, completion: @escaping (Bool) -> Void) {
        #expect(universalLinksOnly)
        universal.append(url)
        completion(universalResult)
    }
}

@MainActor
@Suite(.serialized) struct TravelOpenerTests {
    private func withFake(_ body: (FakeLauncher) -> Void) {
        let saved = TravelOpener.launcher
        defer { TravelOpener.launcher = saved }
        let fake = FakeLauncher()
        TravelOpener.launcher = fake
        body(fake)
    }

    private let from = TravelPoint(lat: 41.38, lng: 2.17)
    private let to = TravelPoint(lat: 41.4036, lng: 2.1744)

    @Test func appleMapsOpensTheLinkDirectly() throws {
        withFake { fake in
            let url = TravelDirections.appleMaps(from: from, to: to, mode: .walk)
            #expect(url?.absoluteString == "https://maps.apple.com/?saddr=41.380000,2.170000&daddr=41.403600,2.174400&dirflg=w")
            guard let url else { return }
            TravelOpener.openAppleMaps(url)
            #expect(fake.plain == [url])
            #expect(fake.universal.isEmpty)
        }
    }

    @Test func googleMapsTriesTheAppFirstAndFallsBackToTheBrowser() throws {
        withFake { fake in
            let url = TravelDirections.googleMaps(from: from, to: to, mode: .transit)
            #expect(url?.absoluteString == "https://www.google.com/maps/dir/?api=1&origin=41.380000,2.170000&destination=41.403600,2.174400&travelmode=transit")
            guard let url else { return }
            // Installed: the universal link opens the app, no second open.
            TravelOpener.openGoogleMaps(url)
            #expect(fake.universal == [url] && fake.plain.isEmpty)
            // Not installed: the same URL opens in the browser.
            fake.universalResult = false
            TravelOpener.openGoogleMaps(url)
            #expect(fake.universal == [url, url] && fake.plain == [url])
        }
    }
}
