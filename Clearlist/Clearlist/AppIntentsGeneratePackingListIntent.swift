//
//  AppIntentsGeneratePackingListIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Pack for a trip in Clearlist"
//  Generates a smart packing list for a trip.
//

import AppIntents
import Foundation

struct GeneratePackingListIntent: AppIntent {

    static let title: LocalizedStringResource = "Generate Packing List"
    static let description = IntentDescription(
        "Generate a smart packing list for a trip.",
        categoryName: "Lists"
    )

    @Parameter(title: "Destination")
    var destination: String

    @Parameter(title: "Trip Type", description: "beach, city, business, adventure, ski, camping, cruise, roadTrip, family, or general.")
    var tripType: String?

    @Parameter(title: "Days", description: "Number of days for the trip.")
    var days: Int?

    @Parameter(title: "Weather", description: "tropical, warm, mild, cold, or arctic.")
    var weather: String?

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canCreateLists else {
            throw AISettings.permissionDeniedError(for: "Creating packing lists")
        }

        // Clamped like the generator, so the dialog states the trip length actually planned.
        let range = PackingListGenerator.dayRange
        let numDays = min(max(days ?? 7, range.lowerBound), range.upperBound)
        let start = Date.now
        let end = Calendar.current.date(byAdding: .day, value: numDays, to: start) ?? start

        let request = APIPackingRequest(
            destination: destination,
            startDate: start,
            endDate: end,
            tripType: tripType ?? "general",
            weatherCategory: weather ?? "mild"
        )

        let api = ClearlistLocalAPI()
        try api.generatePackingList(request: request)

        return .result(dialog: "Generating a \(numDays)-day packing list for \(destination). Open Clearlist to see it.")
    }
}
