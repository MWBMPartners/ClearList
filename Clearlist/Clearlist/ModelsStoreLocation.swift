//
//  ModelsStoreLocation.swift
//  Clearlist
//
//  Saved store locations for geo-fenced arrival notifications.
//

import Foundation
import SwiftData

@Model
final class StoreLocation {
    var id: UUID = UUID()
    var name: String = ""
    var latitude: Double = 0
    var longitude: Double = 0
    /// Geofence radius in metres (default 100m).
    var radius: Double = 100
    /// Optional linked list — on arrival, suggest this list for shopping.
    var linkedListID: UUID?
    var createdAt: Date = Date()
    var lastVisitedAt: Date?

    init(
        id: UUID = UUID(),
        name: String,
        latitude: Double,
        longitude: Double,
        radius: Double = 100,
        linkedListID: UUID? = nil,
        createdAt: Date = .now,
        lastVisitedAt: Date? = nil
    ) {
        self.id = id
        self.name = name
        self.latitude = latitude
        self.longitude = longitude
        self.radius = radius
        self.linkedListID = linkedListID
        self.createdAt = createdAt
        self.lastVisitedAt = lastVisitedAt
    }
}
