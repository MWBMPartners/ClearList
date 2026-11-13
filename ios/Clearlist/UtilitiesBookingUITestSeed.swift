//
//  UtilitiesBookingUITestSeed.swift
//  Clearlist
//
//  Debug builds only (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.11): canned booking replies
//  for the UI tests, so they never reach the parse-receipt function (or Anthropic).
//    -clearlist.uiTestSeedBooking spring-tour   signed in; the reply is a hotel stay in London (two plans), a dinner in
//                                               London and an event in Paris, on the trip seed's days
//    -clearlist.uiTestSeedBooking hostile       one event whose words hide characters, markdown and a link
//    -clearlist.uiTestSeedBooking failed        a 422 "Couldn't read this booking." (the server gave the scan back)
//    -clearlist.uiTestSeedBooking empty         a 200 with no entries
//  `-clearlist.uiTestSeedBookingInbox YES` queues a shared booking in the app group, as the share extension does
//  (`RESET` only empties the queue, which outlives a test).
//  The replies go through the real decoder (`SupabaseManager.bookingResponse`).
//

#if DEBUG
import Foundation

enum UITestBookingSeed {
    static let launchKey = "clearlist.uiTestSeedBooking"
    static let inboxKey = "clearlist.uiTestSeedBookingInbox"
    private static var inboxSeeded = false

    static var fixture: String? { UserDefaults.standard.string(forKey: launchKey) }

    @MainActor static var backend: BookingBackend? {
        guard let fixture else { return nil }
        return BookingBackend(
            isSignedIn: { true },
            parse: { _ in
                let reply = reply(for: fixture)
                return try SupabaseManager.bookingResponse(status: reply.status, data: reply.data)
            },
            resolvePlace: { _ in nil },
            firstPageJPEG: { _ in nil })
    }

    /// The seeded trip's days, counted as the trip seed counts them.
    private static func day(_ offset: Int) -> String {
        let zone = TimeZone(identifier: "Europe/London") ?? .current
        let today = TripTime.localDate(Date(), zone: zone)
        return TripTime.addingDays(UITestTripSeed.firstDayOffset + offset, to: today) ?? today
    }

    private static func place(_ name: String, city: String, country: String, zone: String) -> [String: Any] {
        ["name": name, "address": NSNull(), "city": city, "country": country, "code": NSNull(), "timeZone": zone]
    }

    private static func endpoint(_ day: String, _ time: String, _ place: [String: Any]) -> [String: Any] {
        ["date": day, "time": time, "place": place]
    }

    private static func entry(_ kind: String, title: String, reference: Any = NSNull(), details: Any = NSNull(),
                              start: [String: Any]?, end: [String: Any]? = nil) -> [String: Any] {
        ["kind": kind, "title": title, "number": NSNull(), "reference": reference, "start": start ?? NSNull(),
         "end": end ?? NSNull(), "costMinor": NSNull(), "currency": NSNull(), "details": details]
    }

    private static func reply(for fixture: String) -> (status: Int, data: Data) {
        func json(_ object: Any) -> Data { (try? JSONSerialization.data(withJSONObject: object)) ?? Data() }
        func ok(_ entries: [[String: Any]]) -> (Int, Data) {
            (200, json(["booking": ["entries": entries, "truncated": false], "freeScansRemaining": 3, "freeScansPerMonth": 4,
                        "resetsAt": "2099-01-01T00:00:00Z"]))
        }
        switch fixture {
        case "failed":
            return (422, json(["error": "Couldn't read this booking."]))
        case "empty":
            return ok([])
        case "hostile":
            let ritz = place("Ritz\u{200B}\u{202E}", city: "London", country: "United Kingdom", zone: "Europe/London")
            return ok([entry("event", title: "**Ritz** _London_\u{202E}\u{200B}",
                             reference: "XK42 www.evil.example/pnr", details: "Call +44 20 3000 0000 to change your table",
                             start: endpoint(day(0), "19:00", ritz))])
        default:
            let zetter = place("The Zetter Townhouse", city: "London", country: "United Kingdom", zone: "Europe/London")
            let brat = place("Brat", city: "London", country: "United Kingdom", zone: "Europe/London")
            let louvre = place("Louvre Museum", city: "Paris", country: "France", zone: "Europe/Paris")
            return ok([
                entry("hotel", title: "The Zetter Townhouse", reference: "ZT4821", start: endpoint(day(0), "15:00", zetter),
                      end: endpoint(day(2), "11:00", zetter)),
                entry("restaurant", title: "Dinner at Brat", start: endpoint(day(1), "20:00", brat)),
                entry("event", title: "Louvre Museum", start: endpoint(day(3), "10:00", louvre)),
            ])
        }
    }

    /// Replaces the app group's booking queue with one shared text, once per launch (the queue outlives a test).
    static func enqueueInboxIfRequested(accountScope: String) {
        guard let mode = UserDefaults.standard.string(forKey: inboxKey), !inboxSeeded else { return }
        inboxSeeded = true
        if let old = try? AppGroupService.readBookingQueue(accountScope: accountScope) {
            try? AppGroupService.clearBookingQueue(processedIDs: Set(old.map(\.id)), accountScope: accountScope)
        }
        guard mode == "YES" else { return }
        let text = "Booking confirmation\nThe Zetter Townhouse, London\nCheck-in: 15:00\nCheck-out: 11:00\nReference ZT4821"
        try? AppGroupService.enqueueBookingImport(BookingImportItem(text: text, pdfFile: nil, pdfName: nil, sharedAt: Date()),
                                                  accountScope: accountScope)
    }
}
#endif
