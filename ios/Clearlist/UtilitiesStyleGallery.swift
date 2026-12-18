//
//  UtilitiesStyleGallery.swift
//  Clearlist
//
//  Debug builds only: `-ClearlistGallery <screen>` fills an empty store with
//  the lists the style designs show and opens `screen`, so each style can be
//  screenshotted in light and dark (`-ClearlistStyle`, `-clearlist.colorScheme`).
//

#if DEBUG
import Foundation
import SwiftData
import SwiftUI

/// A screen the gallery opens over Lists.
struct GalleryPage: Identifiable {
    let id: String
}

enum StyleGallery {
    /// home, list, item, grocery, shopping, settings, newlist, archive, analytics, and the newer screens: inbox (with
    /// `-clearlist.uiTestSeedInbox YES`), inboxrules, inboxhelp, rangecalendar, tripai (with `-clearlist.uiTestSeedTripAI YES`),
    /// tripaiedit (the trip AI Edit Suggestion sheet, drawn alone over a sample draft).
    static let screen: String? = {
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: "-ClearlistGallery"), index + 1 < arguments.count else { return nil }
        return arguments[index + 1]
    }()

    static let lovedName = "Things to do with the LOML"
    static let groceriesName = "Groceries"

    /// Adds the design's lists once (a store that already has them is left alone).
    static func seedIfNeeded(in context: ModelContext) {
        guard screen != nil else { return }
        let existing = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        // The countdown screen's event is always 5 h 12 min away, however old the store.
        if screen == "countdown", let loved = existing.first(where: { $0.name == lovedName }) {
            loved.eventDate = Date(timeIntervalSinceNow: 5 * 3_600 + 12 * 60 + 8)
            try? context.save()
        }
        if screen == "weather", let loved = existing.first(where: { $0.name == lovedName }) {
            applyWeatherTrip(to: loved)
            try? context.save()
        }
        guard !existing.contains(where: { $0.name == lovedName }) else { return }

        func list(_ name: String, _ emoji: String, _ type: ListType, _ hex: String, pinned: Bool,
                  items: [(String, String, AisleCategory, Bool)], minutesAgo: Double) -> ClearList {
            let list = ClearList(name: name, emoji: emoji, listType: type, accentColorHex: hex, isPinned: pinned)
            AccountDataMigration.bindNewPersonalList(list)
            context.insert(list)
            for (index, item) in items.enumerated() {
                // Items show no emoji unless one was chosen (here, just the ring).
                let row = ListItem(name: item.0, emoji: item.0 == "Get engaged" ? item.1 : "", category: item.2, sortOrder: index)
                row.createdAt = Date(timeIntervalSinceNow: -(minutesAgo + Double(items.count - index)) * 60)
                row.list = list
                context.insert(row)
                if item.3 { row.toggleChecked() }
            }
            list.updatedAt = Date(timeIntervalSinceNow: -minutesAgo * 60)
            return list
        }

        let groceries = list(groceriesName, "🛒", .grocery, "#34C759", pinned: true, items: [
            ("Milk", "🥛", .dairy, false),
            ("Sourdough", "🍞", .bakery, true),
            ("Bananas", "🍌", .produce, true),
            ("Eggs", "🥚", .dairy, true),
        ], minutesAgo: 51)
        _ = list("Generic packing", "🧳", .packing, "#FF9500", pinned: true, items: [], minutesAgo: 60 * 24 * 7)
        let loved = list(lovedName, "❤️", .todo, "#FF2D55", pinned: false, items: [
            ("The play that goes wrong", "🎭", .other, false),
            ("South African restaurant", "🍽️", .other, false),
            ("Thailand", "🏝️", .other, false),
            ("Titanique", "🚢", .other, false),
            ("Get engaged", "💍", .other, false),
            ("Picnic in the park", "🧺", .other, false),
            ("Wine tasting", "🍷", .other, false),
            ("Cinema night", "🍿", .other, false),
        ], minutesAgo: 47)
        if screen == "countdown" { loved.eventDate = Date(timeIntervalSinceNow: 5 * 3_600 + 12 * 60 + 8) }
        if screen == "weather" { applyWeatherTrip(to: loved) }
        _ = list("Example", "💼", .general, "#007AFF", pinned: false, items: [
            ("Book the hall", "📅", .other, false),
            ("Order the cake", "🎂", .bakery, false),
            ("Send invites", "✉️", .other, false),
            ("Balloons", "🎈", .other, false),
        ], minutesAgo: 60 * 24 * 180)
        let archived = list("Weekend away", "🏕️", .packing, "#5856D6", pinned: false, items: [
            ("Tent", "⛺️", .other, true),
        ], minutesAgo: 60 * 24 * 30)
        archived.isArchived = true
        CustomEmojiService.saveMapping(itemName: "Get engaged", emoji: "💍", in: context)
        // The starter Groceries is this one: don't seed another.
        UserDefaults.standard.set(groceries.id.uuidString, forKey: "clearlist.nativeGroceryListID")
        try? context.save()
    }

    /// The weather screen's trip: London, from 2 days out for 16 days (10 days of forecast, then "typical").
    static func applyWeatherTrip(to list: ClearList) {
        let start = Date(timeIntervalSinceNow: 2 * 86_400)
        let london = Place(name: "London", address: "England, United Kingdom", latitude: 51.5074, longitude: -0.1278,
                           appleMapsID: nil, timeZoneID: "Europe/London")
        list.eventDate = start
        list.eventEndDate = start.addingTimeInterval(15 * 86_400)
        list.eventPlace = london.name
        list.place = london
    }

    /// The list `screen` opens, by name.
    static var listName: String? {
        switch screen {
        case "list", "item", "emoji", "schedule", "event", "countdown", "weather", "shareout", "share", "look": return lovedName
        case "grocery", "shopping", "more", "combine", "recipe": return groceriesName
        case "trip", "tripai": return UITestTripSeed.tripName
        default: return nil
        }
    }
}

/// The range calendar on its own, as a trip's dates sheet shows it (`-ClearlistGallery rangecalendar`).
struct GalleryRangeCalendar: View {
    @State private var pick = DateRangePick(first: "2026-06-03", last: "2026-06-06")

    var body: some View {
        Form { RangeCalendar(pick: $pick, today: "2026-06-04") }
            .styledList()
            .navigationTitle("Dates")
    }
}

/// The trip AI Edit Suggestion sheet on its own, over a sample draft on a London stop (`-ClearlistGallery tripaiedit`).
struct GalleryTripAIEdit: View {
    private static let zone = "Europe/London"
    private static let stop = TripAIEditStop(id: UUID(uuidString: "00000000-0000-4000-c000-0000000000b1")!, name: "London",
                                             days: ["2027-01-04", "2027-01-05", "2027-01-06"], zoneID: zone)

    private static var draft: TripAISuggestion {
        let tz = TimeZone(identifier: zone) ?? .current
        let place = TripAIPlace(name: "Hyde Park", address: "London W2", lat: 51.5073, lng: -0.1657, tz: zone, mapsId: nil)
        return TripAISuggestion(id: UUID(uuidString: "00000000-0000-4000-c000-0000000000b2")!, listId: stop.id, name: "Walk in Hyde Park",
                                dayDate: "2027-01-04", startAt: TripTime.instant(day: "2027-01-04", minute: 720, zone: tz),
                                endAt: TripTime.instant(day: "2027-01-04", minute: 765, zone: tz), zone: zone, place: place,
                                reason: "A green break between the museum and lunch", travelMinutes: 10, createdAt: Date())
    }

    var body: some View {
        TripAIDraftEditSheet(form: TripAIEditForm(draft: Self.draft, stops: [Self.stop])) { _, _ in true }
    }
}
#endif
