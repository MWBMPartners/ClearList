//
//  ServicesTripSeed.swift
//  Clearlist
//
//  Debug builds only (holiday plan M5, docs/plans/designs/M5-trips.md §6.1): `-clearlist.uiTestSeedTrip YES` seeds a
//  trip for the UI tests, so they never reach the network: "Spring tour" with a London stop (three days) and a
//  Paris stop (two days), plans across the days and two ideas. Days count from today, so the tests read ids
//  (`day-header-<date>`) from the same helper. `-ClearlistGallery trip` opens the trip on launch (seeding it too).
//

#if DEBUG
import Foundation
import SwiftData

enum UITestTripSeed {
    static let launchKey = "clearlist.uiTestSeedTrip"
    static let tripName = "Spring tour"
    static let londonName = "London"
    static let parisName = "Paris"

    static var isOn: Bool {
        UserDefaults.standard.bool(forKey: launchKey) || StyleGallery.screen == "trip"
    }

    /// The tests derive the same days from "today" in London.
    static let londonDays = 3
    static let parisDays = 2
    /// Days from today to the first day: 3, or 0 with `-clearlist.uiTestSeedTripToday YES` (the trip is in progress).
    static var firstDayOffset: Int { UserDefaults.standard.bool(forKey: "clearlist.uiTestSeedTripToday") ? 0 : 3 }
    /// `-clearlist.uiTestOpenTripDay London:1` opens the trip on that stop's day (0-based) through the same key a
    /// link or a "Leave in 10 min" tap writes.
    static let openDayKey = "clearlist.uiTestOpenTripDay"

    @MainActor
    static func seedIfRequested(in context: ModelContext) {
        guard isOn else { return }
        let existing = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        // Every launch starts from the same trip: an earlier test's edits must not leak into the next.
        for old in existing where old.name == tripName && old.parentListID == nil {
            for member in TripTreeEdits.subtree(of: old, in: existing) { context.delete(member) }
        }
        try? context.save()
        // A card dismissed or a day link left by an earlier launch must not leak into this one.
        UserDefaults.standard.set(false, forKey: LeaveReminders.dismissedKey)
        UserDefaults.standard.removeObject(forKey: LeaveReminders.openTripDayKey)
        let london = Place(name: "London", address: "England, United Kingdom", latitude: 51.5074, longitude: -0.1278,
                           appleMapsID: nil, timeZoneID: "Europe/London")
        let paris = Place(name: "Paris", address: "France", latitude: 48.8566, longitude: 2.3522,
                          appleMapsID: nil, timeZoneID: "Europe/Paris")
        let zone = TimeZone(identifier: "Europe/London") ?? .current
        let today = TripTime.localDate(Date(), zone: zone)
        func dayAt(_ offset: Int) -> String { TripTime.addingDays(firstDayOffset + offset, to: today) ?? today }

        let root = ClearList(name: tripName, emoji: "🧭", listType: .general, accentColorHex: "#2DD4BF")
        AccountDataMigration.bindNewPersonalList(root)
        root.layout = TripLayout.itinerary
        root.eventDate = TripTime.noon(day: dayAt(0), zone: zone)
        root.eventEndDate = TripTime.noon(day: dayAt(londonDays + parisDays - 1), zone: zone)
        context.insert(root)

        var lists = [root]
        let stopLondon = TripTreeEdits.addStop(named: londonName, place: london, firstDay: dayAt(0), lastDay: dayAt(londonDays - 1),
                                               under: root, lists: lists, in: context)
        if let stopLondon { lists.append(stopLondon) }
        let stopParis = TripTreeEdits.addStop(named: parisName, place: paris, firstDay: dayAt(londonDays),
                                              lastDay: dayAt(londonDays + parisDays - 1), under: root, lists: lists, in: context)
        if let stopParis { lists.append(stopParis) }

        func plan(_ name: String, in stop: ClearList?, day: String?, minute: Int?, duration: Int?, zone: TimeZone, order: Int,
                  place: Place? = nil, ref: String? = nil, cost: Int? = nil, crossedOut: Bool = false) {
            guard let stop else { return }
            let item = ListItem(name: name, emoji: "", category: .other, sortOrder: order)
            item.dayDate = day
            if let minute { item.startAt = TripTime.instant(day: day ?? dayAt(0), minute: minute, zone: zone) }
            item.durationMinutes = duration
            item.place = place
            item.bookingRef = ref
            if crossedOut { item.setCrossedOut(true, by: nil) }
            if let cost { item.costMinor = cost; item.currency = "GBP" }
            context.insert(item)
            stop.items.append(item)
        }
        let paZone = TimeZone(identifier: "Europe/Paris") ?? zone
        plan("British Museum", in: stopLondon, day: dayAt(0), minute: 630, duration: 90, zone: zone, order: 0,
             place: Place(name: "British Museum", address: "Great Russell Street", latitude: 51.5194, longitude: -0.127,
                          appleMapsID: nil, timeZoneID: "Europe/London"), ref: "ABC123", cost: 2400)
        // `-clearlist.uiTestSeedTravel stub` gives more plans places, so the travel gaps (M6) have something to join.
        let travel = UITestTravelSeed.isOn
        func spot(_ name: String, _ lat: Double, _ lng: Double) -> Place? {
            travel ? Place(name: name, address: "London", latitude: lat, longitude: lng, appleMapsID: nil, timeZoneID: "Europe/London") : nil
        }
        plan("Lunch at Dishoom", in: stopLondon, day: dayAt(0), minute: 780, duration: 60, zone: zone, order: 1,
             place: spot("Dishoom Covent Garden", 51.5128, -0.1269))
        plan("Tower of London", in: stopLondon, day: dayAt(0), minute: 900, duration: 120, zone: zone, order: 2,
             place: spot("Tower of London", 51.5081, -0.0759))
        if travel {
            // Crossed out between lunch and the Tower: the gap joins the two plans on either side of it.
            plan("Hyde Park picnic", in: stopLondon, day: dayAt(0), minute: 840, duration: 60, zone: zone, order: 3,
                 place: spot("Hyde Park", 51.5073, -0.1657), crossedOut: true)
        }
        plan("West End show", in: stopLondon, day: dayAt(1), minute: 1170, duration: 150, zone: zone, order: 0,
             place: spot("Palace Theatre", 51.5133, -0.1318))
        if travel {
            plan("Dinner at Padella", in: stopLondon, day: dayAt(1), minute: 1080, duration: 60, zone: zone, order: 1,
                 place: spot("Padella Borough Market", 51.5055, -0.091))
        }
        if travel {
            // The optimise day (M9a §4): a timed anchor, then three untimed plans in a deliberately bad order.
            plan("Hotel breakfast", in: stopLondon, day: dayAt(2), minute: 480, duration: 60, zone: zone, order: 0,
                 place: spot("Covent Garden hotel", 51.5117, -0.124))
            plan("Tate Modern", in: stopLondon, day: dayAt(2), minute: nil, duration: nil, zone: zone, order: 1,
                 place: spot("Tate Modern", 51.5076, -0.0994))
            plan("Natural History Museum", in: stopLondon, day: dayAt(2), minute: nil, duration: nil, zone: zone, order: 2,
                 place: spot("Natural History Museum", 51.4967, -0.1764))
            plan("St Paul's Cathedral", in: stopLondon, day: dayAt(2), minute: nil, duration: nil, zone: zone, order: 3,
                 place: spot("St Paul's Cathedral", 51.5138, -0.0984))
        }
        plan("Borough Market", in: stopLondon, day: nil, minute: nil, duration: nil, zone: zone, order: 0)
        plan("Thames walk", in: stopLondon, day: nil, minute: nil, duration: nil, zone: zone, order: 1)
        plan("Eiffel Tower", in: stopParis, day: dayAt(londonDays), minute: 660, duration: 120, zone: paZone, order: 0)
        for list in lists { list.markAsUpdated() }
        try? context.save()
        if let spec = UserDefaults.standard.string(forKey: openDayKey) {
            let parts = spec.split(separator: ":")
            if parts.count == 2, let offset = Int(parts[1]), let stop = lists.first(where: { $0.name == String(parts[0]) }) {
                let target = TripDayLink.Target(stopID: stop.id.uuidString.lowercased(), day: dayAt(offset))
                UserDefaults.standard.set(TripDayLink.stored(target), forKey: LeaveReminders.openTripDayKey)
                // A moment later, like a tap would: the account and the lists screen are ready by then.
                let rootID = root.id.uuidString.lowercased()
                Task { @MainActor in
                    try? await Task.sleep(for: .seconds(2))
                    UserDefaults.standard.set(rootID, forKey: "clearlist.openListID")
                }
            }
        }
    }
}
#endif
