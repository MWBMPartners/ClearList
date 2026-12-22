//
//  UtilitiesSavedPlaces.swift
//  Clearlist
//
//  The trip hub's saved places (ClearList V2, BRIEF §2.8): the trip's ideas, its plans with a place and its checklists'
//  items with a place, each place once. Pure: Android's `SavedPlaces`, cases in ClearlistTests/SavedPlaceVectors.json.
//

import Foundation

nonisolated enum SavedPlaces {
    /// How many the hub shows before "Show All".
    static let shown = 5
    /// About 100 metres, in degrees: two entries of one name this close are one place.
    static let near = 0.001

    struct Entry: Equatable, Sendable {
        var id: String
        /// The item's own name: the title when it has no place.
        var name: String
        var placeName: String?
        var lat: Double?
        var lng: Double?
        var mapsID: String?
        /// The day it is planned on; nil for an idea.
        var day: String?
        /// The checklist it is in; nil on the trip and its stops.
        var list: String?
        var crossedOut = false
    }

    struct Row: Equatable, Sendable, Identifiable {
        var id: String
        var title: String
        var day: String?
        var list: String?
    }

    /// One row a place, standing for it: a plan on a day before an idea before a checklist item, the earliest day first.
    /// Shown: what is on no day (ideas, then lists) before what is, then by day and name. Crossed-out entries are left out.
    static func rows(_ entries: [Entry]) -> [Row] {
        let ranked = entries.filter { !$0.crossedOut }
            .sorted { (rank($0), $0.day ?? "", key($0), $0.id) < (rank($1), $1.day ?? "", key($1), $1.id) }
        var kept: [Entry] = []
        for entry in ranked where !kept.contains(where: { same($0, entry) }) { kept.append(entry) }
        return kept
            .sorted { (position($0), $0.day ?? "", rank($0), key($0), $0.id) < (position($1), $1.day ?? "", rank($1), key($1), $1.id) }
            .map { Row(id: $0.id, title: title($0), day: $0.list == nil ? $0.day : nil, list: $0.list) }
    }

    private static func rank(_ entry: Entry) -> Int { entry.list != nil ? 2 : entry.day != nil ? 0 : 1 }
    private static func position(_ entry: Entry) -> Int { rank(entry) == 0 ? 1 : 0 }
    private static func title(_ entry: Entry) -> String { entry.placeName.flatMap { $0.isEmpty ? nil : $0 } ?? entry.name }

    /// The title as compared: lower case, single spaces.
    private static func key(_ entry: Entry) -> String {
        title(entry).lowercased().split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    private static func same(_ a: Entry, _ b: Entry) -> Bool {
        if let id = a.mapsID, !id.isEmpty, id == b.mapsID { return true }
        guard key(a) == key(b) else { return false }
        guard let aLat = a.lat, let aLng = a.lng, let bLat = b.lat, let bLng = b.lng else { return true }
        return abs(aLat - bLat) <= near && abs(aLng - bLng) <= near
    }
}
