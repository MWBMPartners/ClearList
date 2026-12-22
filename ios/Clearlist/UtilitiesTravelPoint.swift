//
//  UtilitiesTravelPoint.swift
//  Clearlist
//
//  How people travel, a point on the map and the straight line between two: what the travel, day, stay and place rules share.
//  On its own so each of them compiles without the others. Android: `TravelLogic.kt` and `DayOptimise.kt`, on
//  ClearlistTests/TravelVectors.json and OptimiseVectors.json.
//

import Foundation

// MARK: - Modes and points

/// How to get to the next plan. Stored on the earlier plan as `travelModeToNext` (`walk`, `drive`, `transit`);
/// anything else reads as the default.
nonisolated enum TravelMode: String, CaseIterable, Sendable {
    case walk, drive, transit

    /// The stored word for "the trip continues somewhere else: no travel gap after this plan" (a flight's
    /// departure, M9b). It isn't a mode: `effective` reads it as `fallback`, and no request is made for it.
    static let noGap = "none"

    /// The mode a plan's stored word means, else `fallback`.
    static func effective(_ stored: String?, fallback: TravelMode) -> TravelMode {
        stored.flatMap(TravelMode.init(rawValue:)) ?? fallback
    }
}

/// A place's coordinates.
nonisolated struct TravelPoint: Equatable, Hashable, Sendable {
    var lat: Double
    var lng: Double
}

// MARK: - Straight-line estimates (§4.3)

/// The travel time when nothing better is known: the great-circle distance with a detour factor and a speed per mode.
/// Integers after the distance.
nonisolated enum TravelEstimate {
    static let earthRadius = 6_371_000.0

    /// The haversine distance in whole metres, floor(R·c + 0.5).
    static func meters(from a: TravelPoint, to b: TravelPoint) -> Int { wholeMeters(distance(from: a, to: b)) }

    /// The haversine distance in metres.
    static func distance(from a: TravelPoint, to b: TravelPoint) -> Double {
        let dLat = radians(b.lat - a.lat), dLng = radians(b.lng - a.lng)
        let sinLat = sin(dLat / 2), sinLng = sin(dLng / 2)
        let h = sinLat * sinLat + cos(radians(a.lat)) * cos(radians(b.lat)) * sinLng * sinLng
        return earthRadius * 2 * asin(min(1, h.squareRoot()))
    }

    /// floor(x + 0.5): a half goes up. Not `rounded()`, so both platforms round the same doubles the same way.
    static func wholeMeters(_ distance: Double) -> Int { Int(floor(distance + 0.5)) }

    /// Walk: ×1.3 detour at 1.25 m/s. Drive: ×1.4 at 30 km/h, plus 2 min. Transit: ×1.3 at 15 km/h, plus 5 min.
    static func seconds(meters: Int, mode: TravelMode) -> Int {
        switch mode {
        case .walk: return (meters * 104 + 99) / 100
        case .drive: return (meters * 168 + 999) / 1000 + 120
        case .transit: return (meters * 312 + 999) / 1000 + 300
        }
    }

    static func seconds(from a: TravelPoint, to b: TravelPoint, mode: TravelMode) -> Int {
        seconds(meters: meters(from: a, to: b), mode: mode)
    }

    private static func radians(_ degrees: Double) -> Double { degrees * .pi / 180 }
}
