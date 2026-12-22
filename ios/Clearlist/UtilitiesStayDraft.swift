//
//  UtilitiesStayDraft.swift
//  Clearlist
//
//  The choice of where to stay while it is being worked out (V2 P7-2; ARCHITECTURE.md A11): what is stored, what
//  `StayPlanner` is given, and what accepting it writes. Pure. The draft holds only what a person chose or typed. Days,
//  places, bookings and the time a visit takes are read from the trip each time, so they can't go stale here. Travel times
//  are stored only when someone typed them; an estimate or a missing one never is.
//  Android: `core/features-logic` `StayDraft.kt`, the same bytes and answers on ClearlistTests/StayDraftVectors.json.
//

import Foundation

/// The names a stay's two plans have. A stay is read back by them.
nonisolated enum StayPlanNames {
    static let checkIn = "Check in: "
    static let checkOut = "Check out: "
}

nonisolated struct StayDraft: Equatable, Sendable {
    /// A plan of the trip to plan around.
    nonisolated struct Activity: Codable, Equatable, Sendable {
        /// The plan's id, lower case.
        var item: String
        /// It must be on this day. The plan's own day, if it has one, wins.
        var day: String?
        /// How long to allow; nil uses the plan's length.
        var minutes: Int?
        /// 1 (if there's time) to 3 (must see); nil reads as 2.
        var priority: Int?
        /// Opening hours the person typed, "HH:MM", the same every day.
        var opens: String?
        var closes: String?
    }

    /// A place to stay the person added.
    nonisolated struct Base: Codable, Equatable, Sendable {
        var id: String
        var name: String
        var address: String?
        var lat: Double
        var lng: Double
        var zone: String?
        /// A night's price, as the person typed it.
        var price: StayPrice?
        /// "HH:MM", as the person typed them.
        var checkIn: String?
        var checkOut: String?
        var minNights: Int?
    }

    /// A travel time the person typed.
    nonisolated struct Leg: Codable, Hashable, Sendable {
        var from: String
        var to: String
        var minutes: Int
    }

    /// Nights chosen at a base.
    nonisolated struct Stay: Codable, Equatable, Sendable {
        var base: String
        var from: String
        var nights: Int
    }

    /// Lower-case UUID. The accepted plans' ids are made from it, so accepting twice, or on two phones, makes one set.
    var id: String
    var activities: [Activity] = []
    var bases: [Base] = []
    var legs: [Leg] = []
    var stays: [Stay] = []
    /// How many minutes of visits fit in a day; nil is the planner's own.
    var dayMinutes: Int?
    /// How people travel, a `TravelMode` word; nil when not said.
    var mode: String?
    /// The longest comfortable walk or journey, in minutes.
    var longest: Int?

    static let version = 1
    static let maxLength = 16_000
    static let maxActivities = 60
    static let maxBases = 12
    static let maxLegs = 60
    /// The bases a choice may use, and its runs of nights: a stay already booked can split one in two.
    static let maxChosenBases = 3
    static let maxStays = 6
    static let assumedMinutes = 90
    /// How `StayPlanner` names a base it took from a place.
    static let nearPrefix = "near:"
}

// MARK: - Stored text

nonisolated extension StayDraft {
    enum Reading: Equatable, Sendable {
        case none
        case draft(StayDraft)
        /// A newer app wrote it: show nothing of it and don't write over it.
        case newer
        /// Not a draft. It may be replaced.
        case damaged
    }

    static func read(_ text: String?) -> Reading {
        guard let text, !text.isEmpty else { return .none }
        guard let json = RecipeJSON.parse(text, maxBytes: maxLength * 4), let top = json.objectValue, let version = top["v"]?.intValue
        else { return .damaged }
        if version > Self.version { return .newer }
        func rows<T>(_ key: String, _ row: (RecipeJSON.Object) -> T?) -> [T]? {
            guard let value = top[key] else { return [] }
            guard let items = value.arrayValue else { return nil }
            let read = items.compactMap { $0.objectValue.flatMap(row) }
            return read.count == items.count ? read : nil
        }
        guard let id = top["id"]?.stringValue,
              let activities = rows("activities", { o in
                  o["item"]?.stringValue.map {
                      Activity(item: $0, day: o["day"]?.stringValue, minutes: o["minutes"]?.intValue, priority: o["priority"]?.intValue,
                               opens: o["opens"]?.stringValue, closes: o["closes"]?.stringValue)
                  }
              }),
              let bases = rows("bases", { o -> Base? in
                  guard let id = o["id"]?.stringValue, let name = o["name"]?.stringValue, let lat = o["lat6"]?.intValue,
                        let lng = o["lng6"]?.intValue else { return nil }
                  let price = o["price"]?.intValue.flatMap { minor in o["currency"]?.stringValue.map { StayPrice(minor: minor, currency: $0) } }
                  return Base(id: id, name: name, address: o["address"]?.stringValue, lat: Double(lat) / 1e6, lng: Double(lng) / 1e6,
                              zone: o["zone"]?.stringValue, price: price, checkIn: o["checkIn"]?.stringValue,
                              checkOut: o["checkOut"]?.stringValue, minNights: o["minNights"]?.intValue)
              }),
              let legs = rows("legs", { o -> Leg? in
                  guard let from = o["from"]?.stringValue, let to = o["to"]?.stringValue, let minutes = o["minutes"]?.intValue else { return nil }
                  return Leg(from: from, to: to, minutes: minutes)
              }),
              let stays = rows("stays", { o -> Stay? in
                  guard let base = o["base"]?.stringValue, let from = o["from"]?.stringValue, let nights = o["nights"]?.intValue else { return nil }
                  return Stay(base: base, from: from, nights: nights)
              })
        else { return .damaged }
        let draft = StayDraft(id: id, activities: activities, bases: bases, legs: legs, stays: stays, dayMinutes: top["dayMinutes"]?.intValue,
                              mode: top["mode"]?.stringValue, longest: top["longest"]?.intValue)
        return draft.isValid ? .draft(draft) : .damaged
    }

    /// What is stored, or nil when it isn't valid or is too long. A point is whole millionths of a degree, so that both
    /// platforms write the same bytes.
    var text: String? {
        guard isValid else { return nil }
        func object(_ pairs: [(String, RecipeJSON?)]) -> RecipeJSON { .object(RecipeJSON.Object(pairs)) }
        func array(_ items: [RecipeJSON]) -> RecipeJSON? { items.isEmpty ? nil : .array(items) }
        func int(_ value: Int?) -> RecipeJSON? { value.map(RecipeJSON.int) }
        func string(_ value: String?) -> RecipeJSON? { value.map(RecipeJSON.string) }
        let json = object([
            ("v", .int(Self.version)), ("id", .string(id)), ("dayMinutes", int(dayMinutes)),
            ("longest", int(longest)), ("mode", string(mode)),
            ("activities", array(activities.map {
                object([("item", .string($0.item)), ("day", string($0.day)), ("minutes", int($0.minutes)), ("priority", int($0.priority)),
                        ("opens", string($0.opens)), ("closes", string($0.closes))])
            })),
            ("bases", array(bases.map {
                object([("id", .string($0.id)), ("name", .string($0.name)), ("address", string($0.address)), ("lat6", .int(Self.micro($0.lat))),
                        ("lng6", .int(Self.micro($0.lng))), ("zone", string($0.zone)), ("price", int($0.price?.minor)),
                        ("currency", string($0.price?.currency)), ("checkIn", string($0.checkIn)), ("checkOut", string($0.checkOut)),
                        ("minNights", int($0.minNights))])
            })),
            ("legs", array(legs.map { object([("from", .string($0.from)), ("to", .string($0.to)), ("minutes", .int($0.minutes))]) })),
            ("stays", array(stays.map { object([("base", .string($0.base)), ("from", .string($0.from)), ("nights", .int($0.nights))]) })),
        ])
        let text = json.text
        return text.unicodeScalars.count <= Self.maxLength ? text : nil
    }

    private static func micro(_ degrees: Double) -> Int { Int((degrees * 1e6).rounded()) }

    var isValid: Bool {
        func day(_ text: String?) -> Bool { text.map { TripTime.parseDay($0) != nil } ?? true }
        func distinct(_ ids: [String]) -> Bool { Set(ids).count == ids.count && !ids.contains("") }
        let minutes = 0...1440
        func clock(_ text: String?) -> Bool { text.map { StayPlanner.clock($0) != nil } ?? true }
        return !id.isEmpty
            && activities.count <= Self.maxActivities && distinct(activities.map(\.item))
            && activities.allSatisfy { day($0.day) && $0.minutes.map(minutes.contains) ?? true && $0.priority.map((1...3).contains) ?? true }
            && activities.allSatisfy { clock($0.opens) && clock($0.closes) }
            && bases.allSatisfy { clock($0.checkIn) && clock($0.checkOut) && $0.minNights.map((1...StayLimits().maxNights).contains) ?? true }
            && mode.map { TravelMode(rawValue: $0) != nil } ?? true && longest.map((1...1440).contains) ?? true
            && bases.count <= Self.maxBases && distinct(bases.map(\.id))
            && bases.allSatisfy { base in
                !base.name.isEmpty && base.lat.isFinite && abs(base.lat) <= 90 && base.lng.isFinite && abs(base.lng) <= 180
                    && base.price.map { price in
                        (0...StayPlanner.maxMinor).contains(price.minor) && price.currency.utf8.count == 3
                            && price.currency.utf8.allSatisfy { (65...90).contains($0) }
                    } ?? true
            }
            && legs.count <= Self.maxLegs && legs.allSatisfy { $0.from != $0.to && (0...StayPlanner.maxMinutes).contains($0.minutes) }
            && stays.count <= Self.maxStays && Set(stays.map(\.base)).count <= Self.maxChosenBases
            && stays.allSatisfy { day($0.from) && (1...StayLimits().maxNights).contains($0.nights) }
            && dayMinutes.map((1...1440).contains) ?? true
    }
}

// MARK: - The trip, as the draft reads it

nonisolated struct StayTripPlan: Codable, Equatable, Sendable {
    /// Lower case.
    var id: String
    /// The trip or the stop it is in, lower case.
    var node: String
    var name: String
    var day: String?
    var minutes: Int?
    var lat: Double?
    var lng: Double?
    var cancelled: Bool?
}

nonisolated struct StayTripNode: Codable, Equatable, Sendable {
    var id: String
    /// Its own days, sorted.
    var days: [String]
    /// It has stops of its own.
    var hasStops: Bool?
}

nonisolated struct StayTrip: Codable, Equatable, Sendable {
    /// Every day of the trip, sorted.
    var days: [String]
    /// The trip first, then its stops in order. Packing and to-do lists aren't among them.
    var nodes: [StayTripNode]
    var plans: [StayTripPlan]
}

/// A stay the trip already has: its check-in plan and its check-out plan.
nonisolated struct BookedStay: Codable, Equatable, Sendable {
    /// The check-in plan's id.
    var id: String
    var hotel: String
    var checkIn: String
    var checkOut: String
    var lat: Double?
    var lng: Double?
}

nonisolated struct StaySetup: Codable, Equatable, Sendable {
    var input: StayInput
    /// Activities whose length nobody gave: 90 minutes was assumed. Say so.
    var assumedMinutes: [String]
    /// Activities that have left the trip or were cancelled.
    var gone: [String]
    /// Activities, and stays already on the trip, without a place on the map: they can't be planned around.
    var unplaced: [String]
}

nonisolated struct StayWrite: Codable, Equatable, Sendable {
    var checkInID: String
    var checkOutID: String
    var base: String
    /// Where both plans go.
    var node: String
    var checkIn: String
    var checkOut: String
}

nonisolated struct StayDayWrite: Codable, Equatable, Sendable {
    var item: String
    var day: String
}

nonisolated struct StayAcceptance: Codable, Equatable, Sendable {
    /// ok or refused.
    var status: String
    /// noStays, baseMissing, outsideTrip or overlap.
    var refusal: String?
    var stays: [StayWrite] = []
    var days: [StayDayWrite] = []
    /// Activities left where they are: they have a day, or their stop doesn't have the suggested one.
    var leftAlone: [String] = []
}

nonisolated extension StayDraft {
    /// The stays already on the trip, by check-in day.
    static func booked(_ trip: StayTrip) -> [BookedStay] {
        let live = trip.plans.filter { $0.cancelled != true && $0.day != nil }
        func hotel(_ plan: StayTripPlan, _ prefix: String) -> String? {
            guard plan.name.hasPrefix(prefix) else { return nil }
            let name = plan.name.dropFirst(prefix.count).trimmingCharacters(in: .whitespacesAndNewlines)
            return name.isEmpty ? nil : name
        }
        return live.compactMap { plan -> BookedStay? in
            guard let name = hotel(plan, StayPlanNames.checkIn), let first = plan.day else { return nil }
            let outs = live.filter { hotel($0, StayPlanNames.checkOut) == name }.compactMap(\.day).filter { $0 > first }
            return outs.min().map { BookedStay(id: plan.id, hotel: name, checkIn: first, checkOut: $0, lat: plan.lat, lng: plan.lng) }
        }.sorted { ($0.checkIn, $0.id) < ($1.checkIn, $1.id) }
    }

    /// Guesses from straight-line distances between every two of the bases, the chosen activities and the stays already
    /// booked that have a point.
    func estimates(_ trip: StayTrip) -> [StayLeg] {
        var points: [(id: String, at: TravelPoint)] = bases.map { ($0.id, TravelPoint(lat: $0.lat, lng: $0.lng)) }
        let chosen = Set(activities.map(\.item))
        for plan in trip.plans where chosen.contains(plan.id) && plan.cancelled != true {
            if let lat = plan.lat, let lng = plan.lng { points.append((plan.id, TravelPoint(lat: lat, lng: lng))) }
        }
        for stay in Self.booked(trip) {
            if let lat = stay.lat, let lng = stay.lng { points.append((stay.id, TravelPoint(lat: lat, lng: lng))) }
        }
        return points.flatMap { from in
            points.filter { $0.id != from.id }.map { to in
                StayLeg(from: from.id, to: to.id,
                        minutes: StayPlanner.estimatedMinutes(meters: TravelEstimate.distance(from: from.at, to: to.at), mode: mode), kind: "estimated")
            }
        }
    }

    /// What to give `StayPlanner`. `estimates` are travel times the app worked out (kind "estimated"). One the person typed
    /// holds both ways unless the other way was typed too, and always wins; a pair in neither stays unknown.
    func setup(_ trip: StayTrip, estimates: [StayLeg] = []) -> StaySetup {
        let plans = Dictionary(trip.plans.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var places: [StayPlace] = [], assumed: [String] = [], gone: [String] = [], unplaced: [String] = []
        for activity in activities {
            guard let plan = plans[activity.item], plan.cancelled != true else { gone.append(activity.item); continue }
            guard let lat = plan.lat, let lng = plan.lng else { unplaced.append(activity.item); continue }
            let minutes = activity.minutes ?? plan.minutes
            if minutes == nil { assumed.append(activity.item) }
            places.append(StayPlace(id: plan.id, lat: lat, lng: lng, visitMinutes: min(max(minutes ?? Self.assumedMinutes, 0), 1440),
                                    priority: activity.priority ?? 2, fixedDay: plan.day ?? activity.day,
                                    opens: activity.opens, closes: activity.closes))
        }
        var bookings: [StayBooking] = []
        for stay in Self.booked(trip) {
            if let lat = stay.lat, let lng = stay.lng {
                bookings.append(StayBooking(id: stay.id, lat: lat, lng: lng, checkIn: stay.checkIn, checkOut: stay.checkOut))
            } else {
                unplaced.append(stay.id)
            }
        }
        let ids = Set(places.map(\.id) + bases.map(\.id) + bookings.map(\.id))
        var typed = legs.map { StayLeg(from: $0.from, to: $0.to, minutes: $0.minutes, kind: "known") }
        var pairs = Set(typed.map { StayPairKey(from: $0.from, to: $0.to) })
        for leg in legs where pairs.insert(StayPairKey(from: leg.to, to: leg.from)).inserted {
            typed.append(StayLeg(from: leg.to, to: leg.from, minutes: leg.minutes, kind: "known"))
        }
        let travel = (typed + estimates.filter { !pairs.contains(StayPairKey(from: $0.from, to: $0.to)) })
            .filter { ids.contains($0.from) && ids.contains($0.to) }
        let input = StayInput(days: trip.days, places: places,
                              bases: bases.map {
                                  StayBase(id: $0.id, lat: $0.lat, lng: $0.lng, price: $0.price, checkIn: $0.checkIn,
                                           checkOut: $0.checkOut, minNights: $0.minNights)
                              },
                              travel: travel, bookings: bookings, dayVisitMinutes: dayMinutes, maxLegMinutes: longest)
        return StaySetup(input: input, assumedMinutes: assumed, gone: gone, unplaced: unplaced)
    }

    /// This draft with one of the planner's options chosen: the nights that aren't booked yet. A base the planner took
    /// from an activity's place becomes one the person can rename ("Near …"): no hotel is known there.
    func choosing(_ option: StayPlan, _ trip: StayTrip) -> StayDraft {
        var draft = self
        draft.stays = []
        let booked = Self.booked(trip)
        for block in option.stays {
            var base = block.baseId
            let free = (0..<block.nights).compactMap { TripTime.addingDays($0, to: block.from) }
                .filter { night in !booked.contains { $0.checkIn <= night && night < $0.checkOut } }
            guard let first = free.first else { continue }
            let source = base.hasPrefix(Self.nearPrefix) ? String(base.dropFirst(Self.nearPrefix.count)) : base
            if !draft.bases.contains(where: { $0.id == base }), let plan = trip.plans.first(where: { $0.id == source }),
               let lat = plan.lat, let lng = plan.lng {
                let stay = booked.first { $0.id == base }
                let used = Set(draft.bases.map(\.id))
                base = (1...).lazy.map { "b\($0)" }.first { !used.contains($0) } ?? base
                draft.bases.append(Base(id: base, name: stay?.hotel ?? "Near \(plan.name)", lat: lat, lng: lng))
            }
            var run = Stay(base: base, from: first, nights: 0)
            for night in free {
                if TripTime.addingDays(run.nights, to: run.from) != night {
                    draft.stays.append(run)
                    run = Stay(base: base, from: night, nights: 0)
                }
                run.nights += 1
            }
            draft.stays.append(run)
        }
        return draft
    }

    /// What accepting writes: a check-in and a check-out plan per chosen stay, and a day for activities that have none.
    /// `days` is activity id to day, from the option on screen; leave it empty to write the stays alone. All or nothing. A
    /// stay already on the trip on the same nights isn't written again.
    func accept(_ trip: StayTrip, days suggested: [String: String] = [:]) -> StayAcceptance {
        func refused(_ why: String) -> StayAcceptance { StayAcceptance(status: "refused", refusal: why) }
        guard !stays.isEmpty else { return refused("noStays") }
        let booked = Self.booked(trip)
        var taken: [(from: String, to: String)] = []
        var result = StayAcceptance(status: "ok")
        for stay in stays.sorted(by: { ($0.from, $0.base) < ($1.from, $1.base) }) {
            guard let base = bases.first(where: { $0.id == stay.base }) else { return refused("baseMissing") }
            guard let to = TripTime.addingDays(stay.nights, to: stay.from), trip.days.contains(stay.from), trip.days.contains(to)
            else { return refused("outsideTrip") }
            let name = base.name.trimmingCharacters(in: .whitespacesAndNewlines)
            if booked.contains(where: { $0.hotel == name && $0.checkIn == stay.from && $0.checkOut == to }) { continue }
            guard !taken.contains(where: { $0.from < to && stay.from < $0.to }), !booked.contains(where: { $0.checkIn < to && stay.from < $0.checkOut })
            else { return refused("overlap") }
            taken.append((stay.from, to))
            let node = trip.nodes.first { $0.hasStops != true && $0.days.contains(stay.from) && $0.days.contains(to) } ?? trip.nodes.first
            guard let node else { return refused("outsideTrip") }
            let key = "clearlist.stay.\(id).\(stay.base).\(stay.from)."
            result.stays.append(StayWrite(checkInID: NamedID.uuid(key + "in").uuidString.lowercased(),
                                          checkOutID: NamedID.uuid(key + "out").uuidString.lowercased(),
                                          base: stay.base, node: node.id, checkIn: stay.from, checkOut: to))
        }
        let nodes = Dictionary(trip.nodes.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        for activity in activities {
            guard let day = suggested[activity.item], let plan = trip.plans.first(where: { $0.id == activity.item }), plan.cancelled != true,
                  plan.day != day else { continue }
            if plan.day == nil, nodes[plan.node]?.days.contains(day) == true {
                result.days.append(StayDayWrite(item: plan.id, day: day))
            } else {
                result.leftAlone.append(plan.id)
            }
        }
        return result
    }

    private struct StayPairKey: Hashable { var from: String; var to: String }
}
