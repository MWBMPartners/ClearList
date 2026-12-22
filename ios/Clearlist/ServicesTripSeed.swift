//
//  ServicesTripSeed.swift
//  Clearlist
//
//  Debug builds only (holiday plan M5, docs/plans/designs/M5-trips.md §6.1): `-clearlist.uiTestSeedTrip YES` seeds a
//  trip for the UI tests, so they never reach the network: "Spring tour" with a London stop (three days) and a
//  Paris stop (two days), plans across the days and two ideas. Days count from today, so the tests read ids
//  (`day-header-<date>`) from the same helper. `-ClearlistGallery trip` opens the trip on launch (seeding it too).
//  `-clearlist.uiTestSeedTripZone <zone id>` puts the London stop in that zone (a far-away stop for the zone note);
//  `-clearlist.uiTestSeedTripZone none` gives its place no zone at all (the zone-less note).
//
//  `-clearlist.uiTestSeedVotes YES` (with the trip seed; M9c §A8.2) makes the trip a shared one for the account "uitest-me"
//  (role editor; `viewer` gives a viewer), adds a third idea to the London stop and seeds `SharedVotes` in memory (no
//  server): two votes of other people on that third idea and three on a crossed-out fourth. `personal` does the same but leaves the trip personal (the
//  store holds votes for a list that isn't shared: none may show).
//
//  `-clearlist.uiTestSeedTripHub YES` (with the trip seed; V2 P7) gives the trip two travellers and a budget, and the
//  British Museum booking a cancel-by date and a confirmation that says another cost. `-clearlist.uiTestSeedTripOver YES`
//  puts the trip in the past, to copy it.
//

#if DEBUG
import Foundation
import SwiftData

enum UITestTripSeed {
    static let launchKey = "clearlist.uiTestSeedTrip"
    static let tripName = "Spring tour"
    static let londonName = "London"
    static let parisName = "Paris"
    static let votesKey = "clearlist.uiTestSeedVotes"
    static let votesMe = "00000000-0000-4000-8000-0000000000a1"
    static let votesAccountScope = "uitest-votes"

    static var isOn: Bool {
        UserDefaults.standard.bool(forKey: launchKey) || StyleGallery.screen == "trip" || StyleGallery.screen == "tripai"
    }

    /// `-clearlist.uiTestSeedTripZone`: a zone id, "none", or nil for London's own.
    static var zoneOverride: String? { UserDefaults.standard.string(forKey: "clearlist.uiTestSeedTripZone") }

    /// The places of the travel seeds (`-clearlist.uiTestSeedTravel`): the museum, then lunch, the Tower; dinner, then the show.
    static let museum = TravelPoint(lat: 51.5194, lng: -0.127)
    static let dishoom = TravelPoint(lat: 51.5128, lng: -0.1269)
    static let tower = TravelPoint(lat: 51.5081, lng: -0.0759)
    static let padella = TravelPoint(lat: 51.5055, lng: -0.091)
    static let palace = TravelPoint(lat: 51.5133, lng: -0.1318)
    /// The gaps those seeds draw on a default (walking) trip: the key's pairs.
    static let travelPairs: [(TravelPoint, TravelPoint)] = [(museum, dishoom), (dishoom, tower), (padella, palace)]

    /// The tests derive the same days from "today" in London.
    static let londonDays = 3
    static let parisDays = 2
    /// Days from today to the first day: 3, or 0 with `-clearlist.uiTestSeedTripToday YES` (the trip is in progress),
    /// or -10 with `-clearlist.uiTestSeedTripOver YES` (it is over).
    static var firstDayOffset: Int {
        if UserDefaults.standard.bool(forKey: "clearlist.uiTestSeedTripOver") { return -10 }
        return UserDefaults.standard.bool(forKey: "clearlist.uiTestSeedTripToday") ? 0 : 3
    }
    /// `-clearlist.uiTestOpenTripDay London:1` opens the trip on that stop's day (0-based) through the same key a
    /// link or a "Leave in 10 min" tap writes.
    static let openDayKey = "clearlist.uiTestOpenTripDay"

    /// The votes seed's value: "viewer" or "editor"; nil when the seed is off.
    static var votesRole: String? {
        guard let value = UserDefaults.standard.string(forKey: votesKey) else { return nil }
        return ["viewer", "owner", "personal"].contains(value.lowercased()) ? value.lowercased() : "editor"
    }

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
        let londonZoneID: String? = switch zoneOverride {
        case "none": nil
        case let id?: id
        default: "Europe/London"
        }
        let london = Place(name: "London", address: "England, United Kingdom", latitude: 51.5074, longitude: -0.1278,
                           appleMapsID: nil, timeZoneID: londonZoneID)
        let paris = Place(name: "Paris", address: "France", latitude: 48.8566, longitude: 2.3522,
                          appleMapsID: nil, timeZoneID: "Europe/Paris")
        let zone = TimeZone(identifier: "Europe/London") ?? .current
        let today = TripTime.localDate(Date(), zone: zone)
        // The London stop's plans are written in the stop's zone (the phone's when it has none).
        let stopZone = londonZoneID.flatMap(TimeZone.init(identifier:)) ?? .autoupdatingCurrent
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
                  place: Place? = nil, ref: String? = nil, cost: Int? = nil, crossedOut: Bool = false, mode: String? = nil) {
            guard let stop else { return }
            let item = ListItem(name: name, emoji: "", category: .other, sortOrder: order)
            item.dayDate = day
            if let minute { item.startAt = TripTime.instant(day: day ?? dayAt(0), minute: minute, zone: zone) }
            item.durationMinutes = duration
            item.place = place
            item.bookingRef = ref
            item.travelModeToNext = mode
            if crossedOut { item.setCrossedOut(true, by: nil) }
            if let cost { item.costMinor = cost; item.currency = "GBP" }
            context.insert(item)
            stop.items.append(item)
        }
        let paZone = TimeZone(identifier: "Europe/Paris") ?? zone
        plan("British Museum", in: stopLondon, day: dayAt(0), minute: 630, duration: 90, zone: stopZone, order: 0,
             place: Place(name: "British Museum", address: "Great Russell Street", latitude: 51.5194, longitude: -0.127,
                          appleMapsID: nil, timeZoneID: "Europe/London"), ref: "ABC123", cost: 2400)
        // `-clearlist.uiTestSeedTravel stub` gives more plans places, so the travel gaps (M6) have something to join.
        let travel = UITestTravelSeed.isOn
        func spot(_ name: String, _ point: TravelPoint) -> Place? {
            travel ? Place(name: name, address: "London", latitude: point.lat, longitude: point.lng, appleMapsID: nil,
                           timeZoneID: "Europe/London") : nil
        }
        // `-clearlist.uiTestSeedTravel none`: lunch "ends elsewhere", so no gap follows it.
        let noneAfterLunch = UITestTravelSeed.isNone
        plan("Lunch at Dishoom", in: stopLondon, day: dayAt(0), minute: 780, duration: 60, zone: stopZone, order: 1,
             place: spot("Dishoom Covent Garden", UITestTripSeed.dishoom), mode: noneAfterLunch ? TravelMode.noGap : nil)
        plan("Tower of London", in: stopLondon, day: dayAt(0), minute: 900, duration: 120, zone: stopZone, order: 2,
             place: spot("Tower of London", UITestTripSeed.tower))
        if travel {
            // Crossed out between lunch and the Tower: the gap joins the two plans on either side of it.
            plan("Hyde Park picnic", in: stopLondon, day: dayAt(0), minute: 840, duration: 60, zone: stopZone, order: 3,
                 place: spot("Hyde Park", TravelPoint(lat: 51.5073, lng: -0.1657)), crossedOut: true)
        }
        plan("West End show", in: stopLondon, day: dayAt(1), minute: 1170, duration: 150, zone: stopZone, order: 0,
             place: spot("Palace Theatre", UITestTripSeed.palace))
        if travel {
            plan("Dinner at Padella", in: stopLondon, day: dayAt(1), minute: 1080, duration: 60, zone: stopZone, order: 1,
                 place: spot("Padella Borough Market", UITestTripSeed.padella))
        }
        plan("Borough Market", in: stopLondon, day: nil, minute: nil, duration: nil, zone: stopZone, order: 0)
        plan("Thames walk", in: stopLondon, day: nil, minute: nil, duration: nil, zone: stopZone, order: 1)
        if votesRole != nil {
            plan("Camden Market", in: stopLondon, day: nil, minute: nil, duration: nil, zone: stopZone, order: 2)
            // Crossed out with three votes: no button, and it counts as no votes in the order.
            plan("Old idea", in: stopLondon, day: nil, minute: nil, duration: nil, zone: stopZone, order: 3, crossedOut: true)
        }
        if travel {
            // The optimise day (M9a §4): a timed anchor, then three untimed plans in a deliberately bad order.
            plan("Hotel breakfast", in: stopLondon, day: dayAt(2), minute: 480, duration: 60, zone: stopZone, order: 0,
                 place: spot("Covent Garden hotel", TravelPoint(lat: 51.5117, lng: -0.124)))
            plan("Tate Modern", in: stopLondon, day: dayAt(2), minute: nil, duration: nil, zone: stopZone, order: 1,
                 place: spot("Tate Modern", TravelPoint(lat: 51.5076, lng: -0.0994)))
            plan("Natural History Museum", in: stopLondon, day: dayAt(2), minute: nil, duration: nil, zone: stopZone, order: 2,
                 place: spot("Natural History Museum", TravelPoint(lat: 51.4967, lng: -0.1764)))
            plan("St Paul's Cathedral", in: stopLondon, day: dayAt(2), minute: nil, duration: nil, zone: stopZone, order: 3,
                 place: spot("St Paul's Cathedral", TravelPoint(lat: 51.5138, lng: -0.0984)))
        }
        plan("Eiffel Tower", in: stopParis, day: dayAt(londonDays), minute: 660, duration: 120, zone: paZone, order: 0)
        if UserDefaults.standard.bool(forKey: "clearlist.uiTestSeedTripHub"),
           let museum = stopLondon?.items.first(where: { $0.name == "British Museum" }) {
            root.tripTravellers = 2
            root.tripBudget = TripHubMoney(minor: 100_000, currency: "GBP")
            museum.cancelByText = "\(dayAt(-1)) 18:00 Europe/London"
            museum.bookingSaid = BookingSaid(facts: BookingFacts(reference: "ABC123", startDate: dayAt(0), startTime: "10:30",
                                                                 startZone: "Europe/London", costMinor: 2600, currency: "GBP"),
                                             sentAt: nil)
        }
        for list in lists { list.markAsUpdated() }
        if let role = votesRole, let stopLondon {
            if role != "personal" {
                for list in lists {
                    list.isSharedRemotely = true
                    list.sharedAccountScope = votesAccountScope
                    list.shareRole = role
                }
            }
            let third = stopLondon.items.first { $0.name == "Camden Market" }
            let old = stopLondon.items.first { $0.name == "Old idea" }
            func vote(_ item: ListItem?, _ user: Int) -> [(itemID: UUID, listID: UUID, userID: String, voted: Bool)] {
                item.map { [(itemID: $0.id, listID: stopLondon.id, userID: "00000000-0000-4000-8000-0000000000b\(user)", voted: true)] } ?? []
            }
            let rows = vote(third, 1) + vote(third, 2) + vote(old, 1) + vote(old, 2) + vote(old, 3)
            SharedVotes.shared.seedForUITests(me: votesMe, role: role == "personal" ? "editor" : role, rows: rows)
        }
        try? context.save()
        if UITestTripAISeed.isOn, let stopLondon {
            UITestTripAISeed.seed(root: root, london: stopLondon, zone: stopZone, firstDay: dayAt(0), secondDay: dayAt(1),
                                  shared: votesRole != nil && votesRole != "personal", canManage: votesRole != "viewer")
        }
        if let spec = UserDefaults.standard.string(forKey: openDayKey) {
            let parts = spec.split(separator: ":")
            if parts.count == 2, let offset = Int(parts[1]), let stop = lists.first(where: { $0.name == String(parts[0]) }) {
                let target = TripDayLink.Target(stopID: stop.id.uuidString.lowercased(), day: dayAt(offset))
                UserDefaults.standard.set(TripDayLink.stored(target), forKey: LeaveReminders.openTripDayKey)
                // At once, as a widget or reminder tap that launches the app does: Home opens the request as soon as the
                // trip is visible to the account (it tries again at every save), so no wait is guessed here.
                UserDefaults.standard.set(root.id.uuidString.lowercased(), forKey: "clearlist.openListID")
            }
        }
    }
}

/// `-clearlist.uiTestSeedTripAI YES` (with the trip seed; AI trips I2): the London stop holds AI suggestions, with no
/// server: a timed one on the first day (between the museum and lunch), an unchecked Idea, and on a second day one
/// with a poll open. The trip stays a personal (local) one unless `-clearlist.uiTestSeedVotes editor|viewer` shares
/// it; a viewer can't decide. Actions change the state in memory (`TripAIStore.seedForUITests`), and accepting on
/// the local trip inserts the plan through `TripAILocalApply`.
enum UITestTripAISeed {
    static let key = "clearlist.uiTestSeedTripAI"
    static let scope = "uitest-ai"
    static let walk = UUID(uuidString: "00000000-0000-4000-c000-0000000000a1")!
    static let idea = UUID(uuidString: "00000000-0000-4000-c000-0000000000a2")!
    static let poll = UUID(uuidString: "00000000-0000-4000-c000-0000000000a3")!
    static var isOn: Bool { UserDefaults.standard.bool(forKey: key) }

    @MainActor
    static func seed(root: ClearList, london: ClearList, zone: TimeZone, firstDay: String, secondDay: String, shared: Bool, canManage: Bool) {
        let me = UUID(uuidString: UITestTripSeed.votesMe) ?? UUID()
        let now = Date(timeIntervalSince1970: (Date().timeIntervalSince1970 / 60).rounded(.down) * 60)
        func at(_ day: String, _ minute: Int) -> Date? { TripTime.instant(day: day, minute: minute, zone: zone) }
        let park = TripAIPlace(name: "Hyde Park", address: "London W2", lat: 51.5073, lng: -0.1657, tz: "Europe/London", mapsId: nil)
        let drafts = [
            TripAISuggestion(id: walk, listId: london.id, name: "Walk in Hyde Park", dayDate: firstDay, startAt: at(firstDay, 720),
                             endAt: at(firstDay, 765), zone: zone.identifier, place: park, reason: "A green break between the museum and lunch",
                             travelMinutes: 10, routeSource: "apple", routeCheckedAt: now, createdAt: now),
            TripAISuggestion(id: idea, listId: london.id, name: "Greenwich Market", zone: zone.identifier,
                             reason: "Food stalls by the river", validation: "needs_checking", createdAt: now.addingTimeInterval(1)),
            TripAISuggestion(id: poll, listId: london.id, name: "Sky Garden", dayDate: secondDay, startAt: at(secondDay, 600),
                             endAt: at(secondDay, 660), zone: zone.identifier, reason: "Views over the city", travelMinutes: 15,
                             pollOpen: shared, interested: shared ? 2 : 0, notInterested: shared ? 1 : 0, createdAt: now.addingTimeInterval(2)),
        ]
        let state = TripAIState(tripId: root.id, mode: shared ? .shared : .local, available: true, isOwner: canManage,
                                canManage: canManage, ownerId: me, memberCount: shared ? 4 : 1, suggestions: drafts, serverTime: now)
        TripAIStore.shared.seedForUITests(state, scope: scope)
    }
}
#endif
