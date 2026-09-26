//
//  ModelsDetectedTrip.swift
//  Clearlist
//
//  Detected trip from calendar events or shared booking text.
//  Used by TravelDetectionService to suggest smart packing lists.
//

import Foundation
import SwiftData

@Model
final class DetectedTrip {
    var id: UUID = UUID()
    var destination: String = ""
    var startDate: Date = Date()
    var endDate: Date = Date()

    /// Stored as raw strings for `#Predicate` compatibility.
    var tripTypeRaw: String = TripType.general.rawValue
    var weatherCategoryRaw: String = WeatherCategory.mild.rawValue

    /// "calendar" or "shareSheet"
    var source: String = "calendar"

    /// EKEvent identifier for deduplication of calendar events.
    var calendarEventID: String?

    /// User dismissed this suggestion.
    var isDismissed: Bool = false
    /// User accepted and created a packing list.
    var isConvertedToList: Bool = false
    /// The ID of the created ClearList, if any.
    var convertedListID: UUID?

    var detectedAt: Date = Date()
    /// Original event title or shared text for reference.
    var rawText: String?

    // MARK: - Computed

    var tripType: TripType {
        get { TripType(rawValue: tripTypeRaw) ?? .general }
        set { tripTypeRaw = newValue.rawValue }
    }

    var weatherCategory: WeatherCategory {
        get { WeatherCategory(rawValue: weatherCategoryRaw) ?? .mild }
        set { weatherCategoryRaw = newValue.rawValue }
    }

    var durationDays: Int {
        max(1, Calendar.current.dateComponents([.day], from: startDate, to: endDate).day ?? 1)
    }

    var isUpcoming: Bool {
        startDate > Date()
    }

    // MARK: - Init

    init(
        id: UUID = UUID(),
        destination: String,
        startDate: Date,
        endDate: Date,
        tripTypeRaw: String = TripType.general.rawValue,
        weatherCategoryRaw: String = WeatherCategory.mild.rawValue,
        source: String = "calendar",
        calendarEventID: String? = nil,
        isDismissed: Bool = false,
        isConvertedToList: Bool = false,
        convertedListID: UUID? = nil,
        detectedAt: Date = Date(),
        rawText: String? = nil
    ) {
        self.id = id
        self.destination = destination
        self.startDate = startDate
        self.endDate = endDate
        self.tripTypeRaw = tripTypeRaw
        self.weatherCategoryRaw = weatherCategoryRaw
        self.source = source
        self.calendarEventID = calendarEventID
        self.isDismissed = isDismissed
        self.isConvertedToList = isConvertedToList
        self.convertedListID = convertedListID
        self.detectedAt = detectedAt
        self.rawText = rawText
    }
}
