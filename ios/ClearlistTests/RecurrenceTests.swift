//
//  RecurrenceTests.swift
//  ClearlistTests
//
//  Recurring shared bills and quick expenses, the pure parts (holiday plan M8,
//  docs/plans/designs/M8-balances.md §2.7, §2.8, §6, §11.2): occurrence dates clamped to the month's end
//  from the anchor, "due" on the device's own date, and shares as parts of one unit, from
//  BalanceVectors.json's `recurrence`.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct RecurrenceTests {
    private let file = BalanceVectors.shared

    @Test func occurrencesClampToMonthEnds() {
        for vector in file.recurrence.dates {
            #expect(RecurrenceDates.date(anchor: vector.anchor, repeats: vector.repeats, index: vector.index) == vector.date,
                    "\(vector.anchor) \(vector.repeats) \(vector.index)")
        }
        #expect(RecurrenceDates.repeatsValues == RecurringInterval.allCases.map(\.rawValue))
        // Always from the anchor: the 31st comes back after a short month.
        let monthly = (0..<14).compactMap { RecurrenceDates.date(anchor: "2026-01-31", repeats: "monthly", index: $0) }
        #expect(monthly == ["2026-01-31", "2026-02-28", "2026-03-31", "2026-04-30", "2026-05-31", "2026-06-30", "2026-07-31",
                            "2026-08-31", "2026-09-30", "2026-10-31", "2026-11-30", "2026-12-31", "2027-01-31", "2027-02-28"])
        #expect(RecurrenceDates.date(anchor: "2024-02-29", repeats: "monthly", index: 12) == "2025-02-28")
        #expect(RecurrenceDates.date(anchor: "2024-02-29", repeats: "monthly", index: 48) == "2028-02-29")
        #expect(RecurrenceDates.date(anchor: "2026-11-02", repeats: "weekly", index: 0) == "2026-11-02")
        #expect(RecurrenceDates.date(anchor: "2026-12-31", repeats: "weekly", index: 1) == "2027-01-07")
        #expect(RecurrenceDates.date(anchor: "2026-03-28", repeats: "biweekly", index: 2) == "2026-04-25")
        // Unknown repeats, a negative index or an anchor that isn't a real day: no date.
        #expect(RecurrenceDates.date(anchor: "2026-01-31", repeats: "yearly", index: 1) == nil)
        #expect(RecurrenceDates.date(anchor: "2026-01-31", repeats: "monthly", index: -1) == nil)
        #expect(RecurrenceDates.date(anchor: "2026-02-30", repeats: "monthly", index: 1) == nil)
        #expect(RecurrenceDates.date(anchor: "31/01/2026", repeats: "monthly", index: 1) == nil)
        // Every date of a year of templates is a real day, in order.
        for repeats in RecurrenceDates.repeatsValues {
            let dates = (0..<60).compactMap { RecurrenceDates.date(anchor: "2026-08-31", repeats: repeats, index: $0) }
            #expect(dates.count == 60 && dates == dates.sorted() && Set(dates).count == 60, "\(repeats)")
            #expect(dates.allSatisfy { BillDraft.validDate($0) != nil })
        }
    }

    @Test func dueWhenTheLocalDateArrives() throws {
        for vector in file.recurrence.due {
            #expect(RecurrenceDates.isDue(nextDue: vector.nextDue, today: vector.today) == vector.due, "\(vector)")
        }
        #expect(!RecurrenceDates.isDue(nextDue: "not a date", today: "2026-12-01"))
        #expect(!RecurrenceDates.isDue(nextDue: "2026-12-01", today: ""))
        // The device's own date: 23:30 UTC on 30 November is still the 30th in London, already 1 December in Tokyo.
        let moment = try #require(ISO8601DateFormatter().date(from: "2026-11-30T23:30:00Z"))
        func calendar(_ zone: String) -> Calendar {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = TimeZone(identifier: zone) ?? .gmt
            return calendar
        }
        #expect(RecurrenceDates.today(moment, calendar: calendar("Europe/London")) == "2026-11-30")
        #expect(RecurrenceDates.today(moment, calendar: calendar("Asia/Tokyo")) == "2026-12-01")
        #expect(!RecurrenceDates.isDue(nextDue: "2026-12-01", today: RecurrenceDates.today(moment, calendar: calendar("Europe/London"))))
        #expect(RecurrenceDates.isDue(nextDue: "2026-12-01", today: RecurrenceDates.today(moment, calendar: calendar("Asia/Tokyo"))))
        // A paused template is never due.
        var template = RecurrenceSnapshot(id: file.id("d1"), listID: file.id("10"), createdBy: nil, name: "Rent", currency: "GBP",
                                          amountMinor: 120_000, repeats: "monthly", anchorDate: "2026-01-31", payer: nil,
                                          shares: [], nextIndex: 1, nextDue: "2026-02-28")
        #expect(template.isDue(today: "2026-02-28"))
        #expect(!template.isDue(today: "2026-02-27"))
        #expect(template.date(index: 2) == "2026-03-31")
        template.paused = true
        #expect(!template.isDue(today: "2027-01-01"))
    }

    @Test func todayIsGregorianWhateverTheDevicesCalendar() throws {
        // A phone set to the Buddhist (2569) or Japanese (Reiwa 8) calendar: the date maths is Gregorian (ISO, as
        // Android's LocalDate), in the device's own time zone.
        let moment = try #require(ISO8601DateFormatter().date(from: "2026-11-30T23:30:00Z"))
        func calendar(_ identifier: Calendar.Identifier, _ locale: String, _ zone: String) -> Calendar {
            var calendar = Calendar(identifier: identifier)
            calendar.locale = Locale(identifier: locale)
            calendar.timeZone = TimeZone(identifier: zone) ?? .gmt
            return calendar
        }
        let bangkok = calendar(.buddhist, "th_TH@calendar=buddhist", "Asia/Bangkok")
        #expect(bangkok.component(.year, from: moment) == 2569, "The device's own years")
        #expect(RecurrenceDates.today(moment, calendar: bangkok) == "2026-12-01", "06:30 on 1 December in Bangkok")
        #expect(RecurrenceDates.today(moment, calendar: calendar(.buddhist, "th_TH@calendar=buddhist", "Europe/London")) == "2026-11-30")
        #expect(RecurrenceDates.today(moment, calendar: calendar(.japanese, "ja_JP@calendar=japanese", "Asia/Tokyo")) == "2026-12-01")
        // So "due" reads the same on any calendar.
        let today = RecurrenceDates.today(moment, calendar: bangkok)
        #expect(RecurrenceDates.isDue(nextDue: "2026-12-01", today: today) && !RecurrenceDates.isDue(nextDue: "2026-12-02", today: today))
        #expect(RecurrenceDates.isDue(nextDue: "2026-11-01", today: today), "Not years ahead, and not never")
        let template = RecurrenceSnapshot(id: file.id("d1"), listID: file.id("10"), createdBy: nil, name: "Rent", currency: "GBP",
                                          amountMinor: 120_000, repeats: "monthly", anchorDate: "2026-11-01", payer: nil,
                                          shares: [], nextIndex: 1, nextDue: "2026-12-01")
        #expect(template.isDue(today: today))
        #expect(!template.isDue(today: RecurrenceDates.today(moment, calendar: calendar(.buddhist, "th_TH@calendar=buddhist", "Europe/London"))))
    }

    @Test func partsFromWeightsAddUpToOneUnit() {
        let unit = BillMath.partsPerUnit
        for vector in file.recurrence.parts {
            #expect(QuickSplit.parts(weights: vector.weights) == vector.parts, "\(vector.weights)")
            #expect(vector.parts.reduce(0, +) == unit)
        }
        // Weights of 0 take no part; with none above 0, nothing is shared.
        #expect(QuickSplit.parts(weights: [0, 1, 1]) == [0, 360_360, 360_360])
        #expect(QuickSplit.parts(weights: [0, 0]) == [0, 0])
        #expect(QuickSplit.parts(weights: []) == [])
        // Over 1,000 random splits (1–17 people, weights 1–1000): one unit exactly, each within one part of
        // exact, and the extra parts to the larger remainders, ties to the lower position.
        var rng = SplitMix64(state: 0x5EA2_E5)
        for trial in 0..<1000 {
            let weights = (0..<(1 + rng.r(17))).map { _ in 1 + rng.r(1000) }
            let parts = QuickSplit.parts(weights: weights)
            let whole = weights.reduce(0, +)
            #expect(parts.reduce(0, +) == unit, "trial \(trial)")
            for (index, weight) in weights.enumerated() {
                let floor = unit * weight / whole
                #expect(parts[index] == floor || parts[index] == floor + 1, "trial \(trial)")
            }
            for first in weights.indices {
                for second in weights.indices where first < second {
                    let (r1, r2) = (unit * weights[first] % whole, unit * weights[second] % whole)
                    let (up1, up2) = (parts[first] > unit * weights[first] / whole, parts[second] > unit * weights[second] / whole)
                    if up2 && !up1 { #expect(r2 > r1, "trial \(trial)") }
                }
            }
        }
        // A quick expense's parts: equal, or by its shares.
        let taxi = QuickExpense(name: "Taxi", amountMinor: 4000, currency: "GBP", date: "2026-11-12", payer: .me,
                                people: [.me, .guest(name: "Sam"), .guest(name: "Alex")], weights: nil)
        #expect(taxi.parts() == [240_240, 240_240, 240_240])
        var shares = taxi
        shares.weights = [2, 1, 1]
        #expect(shares.parts() == [360_360, 180_180, 180_180])
        #expect(taxi.validate() == [] && shares.validate() == [])
        let draft = taxi.draft()
        #expect(draft.source == .expense && draft.merchant == "Taxi" && draft.billDate == "2026-11-12" && draft.currency == "GBP")
        #expect(draft.lines.map(\.totalMinor) == [4000] && draft.lines.map(\.quantity) == [1] && draft.lines.map(\.name) == ["Taxi"])
        #expect(draft.lines.map(\.id) == [taxi.lineID])
        var broken = taxi
        broken.name = "   "
        broken.amountMinor = 0
        broken.people = []
        broken.payer = nil
        broken.weights = [1, 100]
        #expect(broken.validate() == [.name, .amount, .people, .payer, .shares])
        broken = taxi
        broken.weights = [1, 1]
        #expect(broken.validate() == [.shares])
        broken.weights = [0, 1, 1]
        #expect(broken.validate() == [.shares])
        broken.weights = nil
        broken.amountMinor = BillMath.maxMinor + 1
        #expect(broken.validate() == [.amount])
    }
}

// MARK: - The store (T6): templates on the server, their due bills asked for after a pull (§7, §8.4)

private let samID = "00000000-0000-4000-8000-00000000005a"
private func lowerID(_ id: UUID) -> String { id.uuidString.lowercased() }
@MainActor private func rpcAsks(_ server: BillServer) -> [BillServer.Request] {
    server.log.filter { $0.path == "/rest/v1/rpc/clearlist_add_recurring_bill" }
}
@MainActor private func templatePulls(_ server: BillServer) -> Int {
    server.log.filter { $0.method == "GET" && $0.path == "/rest/v1/bill_recurrences" && $0.query.hasPrefix("list_id=") }.count
}

@MainActor private func templateDevice(role: String = "editor") async -> BillDevice {
    let device = BillDevice()
    device.server.hasBalances = true
    device.role = role
    await device.start()
    return device
}

extension BillServer {
    /// A template on the server as another member's write left it: You and Sam share it equally, Sam pays.
    @discardableResult
    func putTemplate(list: UUID, name: String = "Rent", repeats: String = "monthly", anchor: String, nextIndex: Int = 0,
                     paused: Bool = false, deleted: Bool = false) -> UUID {
        let id = UUID()
        put("bill_recurrences", ["id": lowerID(id), "list_id": lowerID(list), "created_by": samID, "name": name, "currency": "GBP",
                                 "amount_minor": 120_000, "repeats": repeats, "anchor_date": anchor,
                                 "shares": [["user_id": userID, "weight": 1, "parts": 360_360], ["user_id": samID, "weight": 1, "parts": 360_360]],
                                 "paused": paused, "next_index": nextIndex,
                                 "next_due": RecurrenceDates.date(anchor: anchor, repeats: repeats, index: nextIndex) ?? anchor,
                                 "payer_user_id": samID, "payer_guest": NSNull(), "last_bill_id": NSNull(),
                                 "deleted_at": deleted ? "2026-11-01T00:00:00Z" : NSNull()])
        return id
    }
}

extension BillServer {
    /// The template's payer, changed on the server.
    func changePayer(_ id: UUID, to user: String) {
        guard var row = row("bill_recurrences", lowerID(id)) else { return }
        row["payer_user_id"] = user
        put("bill_recurrences", row)
    }
}

/// `days` before the device's date in the tests (2026-11-12), "yyyy-MM-dd".
private func daysBefore(_ days: Int) -> String {
    let calendar = BillClock.calendar
    let start = calendar.date(from: DateComponents(year: 2026, month: 11, day: 12))!
    let day = calendar.dateComponents([.year, .month, .day], from: calendar.date(byAdding: .day, value: -days, to: start)!)
    return String(format: "%04d-%02d-%02d", day.year!, day.month!, day.day!)
}

extension RecurrenceTests {
    @Test func materializeAsksOnlyForDueTemplatesAsOwnersOrEditors() async throws {
        let device = await templateDevice(role: "editor")
        defer { device.remove() }
        let list = UUID()
        let due = device.server.putTemplate(list: list, name: "Rent", anchor: "2026-11-01")
        device.server.putTemplate(list: list, name: "Gym", anchor: "2026-11-20")              // next month's
        device.server.putTemplate(list: list, name: "Paused", anchor: "2026-11-01", paused: true)
        device.server.putTemplate(list: list, name: "Gone", anchor: "2026-11-01", deleted: true)
        device.server.putTemplate(list: list, name: "Today", repeats: "weekly", anchor: "2026-11-12")
        device.server.clearLog()
        await device.bills.refresh(listIDs: [list])
        await device.bills.settle()
        let asks = rpcAsks(device.server)
        #expect(asks.count == 2, "Rent, and the weekly one due today: \(asks.map { $0.body ?? "" })")
        let rent = try #require(asks.first { ($0.body as? [String: Any])?["p_recurrence"] as? String == lowerID(due) })
        #expect(rent.body as? NSDictionary == ["p_recurrence": lowerID(due), "p_index": 0] && rent.prefer == nil)
        // The server made the bill (closed, recurring); the device pulled it and the template's next date.
        let bills = device.bills.bills(listID: list)
        #expect(bills.count == 2 && bills.allSatisfy { $0.source == .recurring && !$0.isOpen })
        let template = try #require(device.bills.recurrences(listID: list).first { $0.id == due })
        #expect(template.nextIndex == 1 && template.nextDue == "2026-12-01" && !template.isDue(today: "2026-11-12"))
        #expect(templatePulls(device.server) == 2, "Pulled once more after making them")
        #expect(device.bills.lastError == nil && device.bills.outbox.isEmpty)
        // Asked once: a second pull finds nothing due.
        device.server.clearLog()
        await device.bills.refresh(listIDs: [list])
        await device.bills.settle()
        #expect(rpcAsks(device.server).isEmpty)

        // A viewer never asks (the server would say forbidden), nor anyone on a server without M8.
        for (role, balances) in [("viewer", true), ("owner", false)] {
            let other = BillDevice()
            defer { other.remove() }
            other.server.hasBalances = balances
            other.role = role
            await other.start()
            if balances { other.server.putTemplate(list: list, anchor: "2026-11-01") }
            other.server.clearLog()
            await other.bills.refresh(listIDs: [list])
            await other.bills.settle()
            await other.bills.materializeDue(listIDs: [list])
            #expect(rpcAsks(other.server).isEmpty, "\(role), balances \(balances)")
        }
    }

    @Test func materializeStopsAtTwelvePerPull() async throws {
        let device = await templateDevice(role: "owner")
        defer { device.remove() }
        let list = UUID()
        // A weekly template nobody asked for in 29 weeks: 30 bills are due.
        let id = device.server.putTemplate(list: list, name: "Cleaner", repeats: "weekly", anchor: daysBefore(29 * 7))
        device.server.clearLog()
        await device.bills.refresh(listIDs: [list])
        await device.bills.settle()
        let order = device.server.log.compactMap { request -> String? in
            if request.path == "/rest/v1/rpc/clearlist_add_recurring_bill" { return "ask" }
            if request.method == "GET", request.path == "/rest/v1/bill_recurrences", request.query.hasPrefix("list_id=") { return "pull" }
            return nil
        }
        #expect(order == ["pull"] + Array(repeating: "ask", count: 12) + ["pull"] + Array(repeating: "ask", count: 12) + ["pull"],
                "Twelve a pull, then the pull; twenty-four a session: \(order)")
        #expect(rpcAsks(device.server).compactMap { ($0.body as? [String: Any])?["p_index"] as? Int } == Array(0..<24), "One at a time, in order")
        #expect(int(device.server.row("bill_recurrences", lowerID(id))?["next_index"]) == 24)
        #expect(device.bills.recurrences(listID: list).first?.isDue(today: "2026-11-12") == true, "Still due: the next session goes on")
        // The next session makes the rest (six), and stops when nothing's due.
        device.restart()
        device.server.clearLog()
        await device.start()
        await device.bills.refresh(listIDs: [list])
        await device.bills.settle()
        #expect(rpcAsks(device.server).count == 6 && int(device.server.row("bill_recurrences", lowerID(id))?["next_index"]) == 30)
        #expect(device.bills.bills(listID: list).count == 30)
    }

    @Test func existsAndStaleRepliesPull() async throws {
        // Another phone made it (exists) or this one is behind (stale): pull, then ask again from the server's index.
        // Not due, paused, gone, forbidden: skip, no pull.
        for status in ["exists", "stale", "not_due", "paused", "gone", "forbidden"] {
            let device = await templateDevice()
            defer { device.remove() }
            let list = UUID()
            device.server.putTemplate(list: list, anchor: "2026-11-01")
            device.server.scripted["/rest/v1/rpc/clearlist_add_recurring_bill"] = [(200, ["status": status, "next_index": 0,
                                                                                         "next_due": "2026-11-01"])]
            device.server.clearLog()
            await device.bills.refresh(listIDs: [list])
            await device.bills.settle()
            let order = device.server.log.compactMap { request -> String? in
                if request.path == "/rest/v1/rpc/clearlist_add_recurring_bill" { return "ask" }
                if request.method == "GET", request.path == "/rest/v1/bill_recurrences", request.query.hasPrefix("list_id=") { return "pull" }
                return nil
            }
            if status == "exists" || status == "stale" {
                #expect(Array(order.prefix(3)) == ["pull", "ask", "pull"], "\(status): \(order)")
                #expect(device.bills.bills(listID: list).count == 1, "\(status): the next ask, from the pulled index, made it")
            } else {
                #expect(order == ["pull", "ask"], "\(status) skips the template: \(order)")
                #expect(device.bills.bills(listID: list).isEmpty)
            }
        }
    }

    @Test func aTemplateStillBeingSentIsntAskedFor() async throws {
        // The M8 milestone review: a template whose insert hasn't reached the server yet isn't asked for (the server would
        // answer forbidden, and the ask would count against the session's 24); once its insert is in, the next pass asks.
        let device = await templateDevice(role: "editor")
        defer { device.remove() }
        let list = UUID()
        // The template's POST is held on its way, so its insert is still in the outbox.
        final class Gate { var held = true }
        let gate = Gate()
        device.server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_recurrences" else { return nil }
            while gate.held { try? await Task.sleep(for: .milliseconds(5)) }
            return nil
        }
        let rent = RecurrenceDraft(name: "Rent", amountMinor: 120_000, currency: "GBP", repeats: "monthly", anchorDate: "2026-11-01",
                                   payer: .me, people: [.me, .member(userID: samID)], weights: nil)
        let id = try device.bills.createRecurrence(rent, listID: list)
        #expect(try #require(device.bills.recurrence(id: id)).isDue(today: "2026-11-12"), "Shown, and due")
        #expect(device.bills.outbox.contains { $0.table == "bill_recurrences" && $0.rowID == lowerID(id) }, "Its insert is still queued")
        device.server.clearLog()
        await device.bills.materializeDue(listIDs: [list])
        #expect(rpcAsks(device.server).isEmpty, "Not asked while its insert waits")
        // Its insert lands; the next pass asks for it.
        gate.held = false
        await device.bills.settle()
        #expect(!device.bills.outbox.contains { $0.table == "bill_recurrences" })
        device.server.clearLog()
        await device.bills.materializeDue(listIDs: [list])
        await device.bills.settle()
        #expect(Set(rpcAsks(device.server).compactMap { ($0.body as? [String: Any])?["p_recurrence"] as? String }) == [lowerID(id)])
    }

    @Test func aServerWithoutTheRecurringRPCStopsForTheSession() async throws {
        let device = await templateDevice()
        defer { device.remove() }
        let list = UUID()
        device.server.putTemplate(list: list, anchor: "2026-11-01")
        device.server.missingRPCs = ["clearlist_add_recurring_bill"]
        device.server.clearLog()
        await device.bills.refresh(listIDs: [list])
        await device.bills.settle()
        #expect(rpcAsks(device.server).count == 1 && device.bills.lastError == nil, "Asked once, quietly")
        device.server.missingRPCs = []
        device.server.clearLog()
        await device.bills.refresh(listIDs: [list])
        await device.bills.settle()
        #expect(rpcAsks(device.server).isEmpty, "Not again this session")
        // Network trouble and 5xx stop the pass; the next pull asks again.
        let other = await templateDevice()
        defer { other.remove() }
        other.server.putTemplate(list: list, anchor: "2026-11-01")
        other.server.scripted["/rest/v1/rpc/clearlist_add_recurring_bill"] = [(503, ["message": "unavailable"])]
        await other.bills.refresh(listIDs: [list])
        await other.bills.settle()
        #expect(rpcAsks(other.server).count == 1 && other.bills.bills(listID: list).isEmpty)
        other.server.clearLog()
        await other.bills.refresh(listIDs: [list])
        await other.bills.settle()
        #expect(rpcAsks(other.server).count == 1 && other.bills.bills(listID: list).count == 1)
    }

    @Test func templatesSendOnlySetColumns() async throws {
        let device = await templateDevice(role: "editor")
        defer { device.remove() }
        let list = UUID()
        device.server.clearLog()
        let rent = RecurrenceDraft(name: "  Rent  ", amountMinor: 120_000, currency: "GBP", repeats: "monthly", anchorDate: "2026-11-30",
                                   payer: .me, people: [.me, .member(userID: samID.uppercased()), .guest(name: " Jo ")], weights: [2, 1, 1])
        let id = try device.bills.createRecurrence(rent, listID: list)
        let shown = try #require(device.bills.recurrences(listID: list).first)
        #expect(shown.id == id && shown.createdBy == device.me && shown.nextIndex == 0 && shown.nextDue == "2026-11-30", "Shown at once")
        await device.bills.settle()
        let post = try #require(device.server.writes.first)
        #expect(post.method == "POST" && post.path == "/rest/v1/bill_recurrences" && post.prefer == "resolution=ignore-duplicates,return=representation")
        let body = try #require(post.body as? [String: Any])
        #expect(Set(body.keys) == ["id", "list_id", "name", "currency", "amount_minor", "repeats", "anchor_date", "shares", "paused",
                                   "payer_user_id"], "Never created_by, next_index, next_due or last_bill_id; the payer's one column")
        #expect(body["name"] as? String == "Rent" && body["payer_user_id"] as? String == device.me && body["paused"] as? Bool == false)
        let shares = try #require(body["shares"] as? [[String: Any]])
        #expect(shares.map { Set($0.keys) } == [["user_id", "weight", "parts"], ["user_id", "weight", "parts"], ["name", "weight", "parts"]])
        #expect(shares.map { $0["user_id"] as? String ?? $0["name"] as? String } == [device.me, samID, "Jo"], "Ids lowercase, names trimmed")
        #expect(shares.compactMap { int($0["parts"]) } == [360_360, 180_180, 180_180] && shares.compactMap { int($0["weight"]) } == [2, 1, 1])
        #expect(device.bills.recurrences(listID: list).first?.nextDue == "2026-11-30" && device.bills.lastError == nil)

        // An edit sends what changed; the payer's two columns together.
        device.server.clearLog()
        var edited = RecurrenceDraft(try #require(device.bills.recurrence(id: id)))
        edited.name = "Rent (flat 2)"
        edited.payer = .guest(name: "Jo")
        #expect(try device.bills.updateRecurrence(edited, id: id) == id)
        await device.bills.settle()
        let patch = try #require(device.server.writes.first)
        #expect(patch.method == "PATCH" && patch.query == "id=eq.\(lowerID(id))" && patch.prefer == "return=representation")
        #expect((patch.body as? [String: Any]).map { Set($0.keys) } == ["name", "payer_user_id", "payer_guest"])
        #expect((patch.body as? [String: Any])?["payer_user_id"] is NSNull && (patch.body as? [String: Any])?["payer_guest"] as? String == "Jo")
        // Pause (the editor's toggle, an edit of `paused` alone: `setPaused` went in the B1 simplification); then a delete
        // is a tombstone, a barrier.
        device.server.clearLog()
        var paused = RecurrenceDraft(try #require(device.bills.recurrence(id: id)))
        paused.paused = true
        #expect(try device.bills.updateRecurrence(paused, id: id) == id)
        await device.bills.settle()
        #expect(device.server.writes.count == 1 && (device.server.writes.first?.body as? NSDictionary) == ["paused": true])
        #expect(device.bills.recurrence(id: id)?.paused == true)
        device.server.clearLog()
        try device.bills.deleteRecurrence(id)
        #expect(device.bills.recurrences(listID: list).isEmpty)
        await device.bills.settle()
        #expect((device.server.writes.first?.body as? [String: Any]).map { Set($0.keys) } == ["deleted_at"])
        #expect(device.server.row("bill_recurrences", lowerID(id))?["deleted_at"] is String)
    }

    @Test func aScheduleChangeReplacesTheTemplate() async throws {
        let device = await templateDevice(role: "owner")
        defer { device.remove() }
        let list = UUID()
        let old = device.server.putTemplate(list: list, anchor: "2026-11-01", nextIndex: 1)
        await device.bills.refresh(listIDs: [list])
        var weekly = RecurrenceDraft(try #require(device.bills.recurrence(id: old)))
        weekly.repeats = "weekly"
        weekly.anchorDate = "2026-11-16"
        device.server.clearLog()
        let new = try device.bills.updateRecurrence(weekly, id: old)
        #expect(new != old && device.bills.recurrences(listID: list).map(\.id) == [new], "The schedule is never edited in place")
        await device.bills.settle()
        #expect(device.server.writes.map { "\($0.method) \($0.query)" } == ["PATCH id=eq.\(lowerID(old))", "POST "])
        #expect((device.server.writes[0].body as? [String: Any]).map { Set($0.keys) } == ["deleted_at"])
        let insert = try #require(device.server.writes[1].body as? [String: Any])
        #expect(insert["repeats"] as? String == "weekly" && insert["anchor_date"] as? String == "2026-11-16" && insert["id"] as? String == lowerID(new))
        #expect(device.server.row("bill_recurrences", lowerID(new))?["next_index"] as? Int == 0, "It starts again from its own first date")
        #expect(device.server.row("bill_recurrences", lowerID(old))?["deleted_at"] is String, "The old one stops; its bills stay")
        // A viewer who manages a template (its paying member) edits it, but can't replace it: that's a new template.
        device.role = "viewer"
        let paying = device.server.putTemplate(list: list, name: "Water", anchor: "2026-11-01")
        device.server.changePayer(paying, to: device.me)
        await device.bills.refresh(listIDs: [list])
        await device.bills.settle()
        var moved = RecurrenceDraft(try #require(device.bills.recurrence(id: paying)))
        #expect(device.bills.canManage(try #require(device.bills.recurrence(id: paying))))
        moved.anchorDate = "2026-11-05"
        #expect(throws: BillStoreError.recurrenceForbidden) { try device.bills.updateRecurrence(moved, id: paying) }
    }

    /// A template made months ago (its first date long out of a new one's window) is still edited in place: a new
    /// amount, a pause. The server checks the first date's window only when a template is made or its date moves, so
    /// only a new schedule needs a recent first date (T8 review: every rent older than 62 days couldn't be edited).
    @Test func anOldTemplateIsEditedInPlaceAndOnlyANewScheduleNeedsARecentDate() async throws {
        let device = await templateDevice(role: "owner")
        defer { device.remove() }
        let list = UUID()
        let old = device.server.putTemplate(list: list, anchor: daysBefore(140), nextIndex: 5)   // next: 25 Nov
        await device.bills.refresh(listIDs: [list])
        await device.bills.settle()
        let template = try #require(device.bills.recurrence(id: old))
        var raised = RecurrenceDraft(template)
        raised.amountMinor = 125_000
        #expect(raised.validate(today: "2026-11-12", editing: template).isEmpty, "The editor's Save stays on")
        #expect(raised.validate(today: "2026-11-12") == [.date], "As a new template it would need a recent first date")
        device.server.clearLog()
        #expect(try device.bills.updateRecurrence(raised, id: old) == old, "Edited in place")
        await device.bills.settle()
        #expect(device.server.writes.map { "\($0.method) \($0.query)" } == ["PATCH id=eq.\(lowerID(old))"])
        #expect((device.server.writes.first?.body as? [String: Any]).map { Set($0.keys) } == ["amount_minor"])
        #expect(device.bills.lastError == nil && device.bills.recurrence(id: old)?.amountMinor == 125_000)
        // Paused from the editor: the same.
        var paused = RecurrenceDraft(try #require(device.bills.recurrence(id: old)))
        paused.paused = true
        device.server.clearLog()
        try device.bills.updateRecurrence(paused, id: old)
        await device.bills.settle()
        #expect((device.server.writes.first?.body as? [String: Any]).map { Set($0.keys) } == ["paused"])
        // A new schedule from the same old date is a new template: its first date must be recent.
        let current = try #require(device.bills.recurrence(id: old))
        var weekly = RecurrenceDraft(current)
        weekly.repeats = "weekly"
        #expect(weekly.validate(today: "2026-11-12", editing: current) == [.date])
        #expect(throws: BillStoreError.recurrenceForbidden) { try device.bills.updateRecurrence(weekly, id: old) }
        weekly.anchorDate = "2026-11-16"
        #expect(weekly.validate(today: "2026-11-12", editing: current).isEmpty)
    }

    @Test func recurrenceRefusalsAreExplained() async throws {
        let device = await templateDevice(role: "owner")
        defer { device.remove() }
        let list = UUID()
        for index in 0..<20 { device.server.putTemplate(list: list, name: "T\(index)", anchor: "2026-12-01") }
        // The device hasn't pulled them: the server refuses the 21st.
        let draft = RecurrenceDraft(name: "Rent", amountMinor: 1000, currency: "GBP", repeats: "monthly", anchorDate: "2026-12-01",
                                    payer: .me, people: [.me])
        try device.bills.createRecurrence(draft, listID: list)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "A list can have at most 20 recurring bills.")
        #expect(device.bills.outbox.isEmpty && device.bills.recurrences(listID: list).count == 20, "Dropped and pulled")
        // …which the device now knows.
        #expect(throws: BillStoreError.tooManyRecurrences) { try device.bills.createRecurrence(draft, listID: list) }
        // An edit the policy refuses (no row matches): "You can't change this recurring bill."
        let template = try #require(device.bills.recurrences(listID: list).first)
        device.server.role = "editor"   // the server knows better: not the creator, not paying, not the owner
        var renamed = RecurrenceDraft(template)
        renamed.name = "Renamed"
        try device.bills.updateRecurrence(renamed, id: template.id)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "You can't change this recurring bill.")
        #expect(device.bills.recurrence(id: template.id)?.name == template.name, "Pulled back")
        // Bad drafts never leave the device.
        var bad = draft
        bad.anchorDate = "2025-01-01"
        #expect(bad.validate(today: "2026-11-12") == [.date])
        #expect(throws: BillStoreError.recurrenceForbidden) { try device.bills.updateRecurrence(bad, id: template.id) }
    }
}

private func int(_ value: Any?) -> Int64? { (value as? NSNumber)?.int64Value }
