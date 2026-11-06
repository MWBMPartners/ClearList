import Foundation
import Testing
@testable import Clearlist

/// Round 2 (B3): companions — Siri splitting, Watch mirroring and payload size,
/// Live Activity taps, share defaults and travel parsing, crash-safe numbers.
@MainActor
@Suite struct Round2CompanionTests {

    private func item(_ id: String, checked: Bool = false, quantity: Double = 1) -> WidgetItemSnapshot {
        WidgetItemSnapshot(id: id, name: "Item \(id)", emoji: "🛒", quantity: quantity, unit: "each", isChecked: checked)
    }

    private func list(_ id: String, items: [WidgetItemSnapshot], pinned: Bool = false) -> WidgetListSnapshot {
        WidgetListSnapshot(id: id, name: id, emoji: "🛒", accentColorHex: "#34C759", isPinned: pinned,
                           items: items, accountScope: "alice", isReadOnly: false)
    }

    // MARK: R2-J4-09 — one splitting rule for Siri and in-app voice

    @Test func siriSplitsItemsLikeInAppVoice() {
        #expect(splitItemNames("milk and eggs; bread, also jam") == ["milk", "eggs", "bread", "jam"])
        #expect(splitItemNames("Milk AND eggs") == ["Milk", "eggs"])
        #expect(splitItemNames("bananas\napples") == ["bananas", "apples"])
        #expect(splitItemNames(" milk, eggs ,\nbread\n,, ") == ["milk", "eggs", "bread"])
        #expect(splitItemNames("candy") == ["candy"])          // "and" only splits as a word
        #expect(splitItemNames(nil).isEmpty)
        for phrase in ["milk and eggs", "bread; butter, jam also honey", "Milk AND Eggs", "tea", " , "] {
            #expect(splitItemNames(phrase) == VoiceInputService.parseItems(from: phrase), "\(phrase)")
        }
    }

    // MARK: R2-J4-02 — a Watch toggle is mirrored in the widget snapshot

    @Test func mirroringChangesOnlyTheTargetItem() throws {
        let snapshots = [list("a", items: [item("1"), item("2")]), list("b", items: [item("1")])]
        let mirrored = try #require(WidgetListSnapshot.mirroring(checked: true, itemID: "1", listID: "a", in: snapshots))
        #expect(mirrored[0].items.map(\.isChecked) == [true, false])
        #expect(mirrored[1].items.map(\.isChecked) == [false])
        // Already in that state, or an unknown list/item: nothing to write or reload.
        #expect(WidgetListSnapshot.mirroring(checked: false, itemID: "1", listID: "a", in: snapshots) == nil)
        #expect(WidgetListSnapshot.mirroring(checked: true, itemID: "9", listID: "a", in: snapshots) == nil)
        #expect(WidgetListSnapshot.mirroring(checked: true, itemID: "1", listID: "z", in: snapshots) == nil)
    }

    // MARK: Crash sweep — non-finite numbers in companion snapshots

    @Test func nonFiniteMoneyNeverReachesTheWidgetOrBlocksTheSnapshot() throws {
        var snapshot = list("a", items: [item("1", quantity: .nan)])
        snapshot.budget = 50
        snapshot.estimatedSpend = .infinity
        #expect(snapshot.budgetUsageRatio == nil)
        snapshot.budget = .nan
        snapshot.estimatedSpend = 10
        #expect(snapshot.budgetUsageRatio == nil)
        snapshot.budget = .leastNonzeroMagnitude
        snapshot.estimatedSpend = .greatestFiniteMagnitude
        #expect(snapshot.budgetUsageRatio == nil)            // overflows to infinity

        // JSONEncoder throws on NaN/infinity; the snapshot must still be written.
        snapshot.budget = .nan
        snapshot.estimatedSpend = -.infinity
        let data = try JSONEncoder().encode([snapshot])
        let decoded = try #require(try JSONDecoder().decode([WidgetListSnapshot].self, from: data).first)
        #expect(decoded.budget == nil && decoded.estimatedSpend == nil)
        #expect(decoded.items.first?.quantity == 1)
        #expect(decoded.id == "a" && decoded.accountScope == "alice" && decoded.isReadOnly == false)
    }

    @Test func finiteSnapshotsEncodeAsBefore() throws {
        var snapshot = list("a", items: [item("1", checked: true, quantity: 2.5)])
        snapshot.budget = 40
        snapshot.estimatedSpend = 10
        snapshot.eventDate = Date(timeIntervalSinceReferenceDate: 815_000_000)
        let decoded = try JSONDecoder().decode(WidgetListSnapshot.self, from: try JSONEncoder().encode(snapshot))
        #expect(decoded == snapshot)
        #expect(decoded.budgetUsageRatio == 0.25)
        // Snapshots written before the event date existed still decode.
        snapshot.eventDate = nil
        let older = try JSONDecoder().decode(WidgetListSnapshot.self, from: try JSONEncoder().encode(snapshot))
        #expect(older.eventDate == nil)
    }

    @Test func spokenNumbersNeverTrap() {
        #expect(spokenInt(.nan) == 0)
        #expect(spokenInt(.infinity) == .max)
        #expect(spokenInt(-.infinity) == .min)
        #expect(spokenInt(1e300) == .max)
        #expect(spokenInt(-1e300) == .min)
        #expect(spokenInt(2.9) == 2)
        #expect(spokenInt(-2.9) == -2)
    }

    // MARK: R2-J4-13 — the share sheet defaults to the primary grocery list

    @Test func shareDefaultsToThePrimaryGroceryList() {
        let lists = [ListSummary(id: "todo", name: "To-do", emoji: "✅", accentColorHex: "#000000"),
                     ListSummary(id: "grocery", name: "Groceries", emoji: "🛒", accentColorHex: "#000000")]
        #expect(ListSummary.defaultDestinationID(in: lists, groceryID: "grocery") == "grocery")
        #expect(ListSummary.defaultDestinationID(in: lists, groceryID: "deleted") == "todo")
        #expect(ListSummary.defaultDestinationID(in: lists, groceryID: nil) == "todo")
        #expect(ListSummary.defaultDestinationID(in: [], groceryID: "grocery") == "")
    }

    // MARK: R2-J4-05 — a Live Activity tap without a shopping screen

    private func state(checked: Int, items: [LiveActivityItem]?, total: Int? = nil) -> ShoppingActivityAttributes.ContentState {
        ShoppingActivityAttributes.ContentState(checkedCount: checked, currentAisle: "🥛 Dairy",
                                                currentAisleItems: items, totalItems: total)
    }

    private func liveItem(_ id: String, checked: Bool = false) -> LiveActivityItem {
        LiveActivityItem(id: id, listID: "list", name: id, emoji: "🥛", isChecked: checked)
    }

    @Test func tappedIslandItemFlipsAndCountFollows() throws {
        let before = state(checked: 2, items: [liveItem("milk"), liveItem("eggs", checked: true)])
        let after = try #require(before.reflectingTap(itemID: "milk", listID: "list", checked: true, total: 5,
                                                      countsUnshownItem: false))
        #expect(after.checkedCount == 3)
        #expect(after.currentAisleItems?.map(\.isChecked) == [true, true])
        #expect(after.currentAisle == "🥛 Dairy")

        let undone = try #require(after.reflectingTap(itemID: "eggs", listID: "list", checked: false, total: 5,
                                                      countsUnshownItem: false))
        #expect(undone.checkedCount == 2)

        // Already shown in that state (a repeated tap): nothing changes.
        #expect(before.reflectingTap(itemID: "eggs", listID: "list", checked: true, total: 5, countsUnshownItem: true) == nil)
        // Same item ID in another list is a different row.
        #expect(before.reflectingTap(itemID: "milk", listID: "other", checked: true, total: 5, countsUnshownItem: false) == nil)
    }

    @Test func unshownItemOnlyMovesTheCountOfItsOwnList() throws {
        let before = state(checked: 1, items: [liveItem("milk")])
        #expect(before.reflectingTap(itemID: "bread", listID: "list", checked: true, total: 5, countsUnshownItem: false) == nil)
        let counted = try #require(before.reflectingTap(itemID: "bread", listID: "list", checked: true, total: 5,
                                                        countsUnshownItem: true))
        #expect(counted.checkedCount == 2)
        #expect(counted.currentAisleItems == before.currentAisleItems)
    }

    @Test func tapCountStaysWithinZeroAndTotal() throws {
        let full = state(checked: 5, items: nil)
        #expect(try #require(full.reflectingTap(itemID: "x", listID: "list", checked: true, total: 5,
                                                countsUnshownItem: true)).checkedCount == 5)
        let empty = state(checked: 0, items: nil)
        #expect(try #require(empty.reflectingTap(itemID: "x", listID: "list", checked: false, total: 5,
                                                 countsUnshownItem: true)).checkedCount == 0)
        let extreme = state(checked: .max, items: nil)
        #expect(try #require(extreme.reflectingTap(itemID: "x", listID: "list", checked: true, total: .max,
                                                   countsUnshownItem: true)).checkedCount == .max)
        let corrupt = state(checked: -4, items: nil)
        #expect(try #require(corrupt.reflectingTap(itemID: "x", listID: "list", checked: true, total: -1,
                                                   countsUnshownItem: true)).checkedCount == 0)
    }

    // MARK: R2-J4-07 — a Watch context too large for WatchConnectivity is trimmed

    @Test func oversizedWatchPayloadFallsBackToUncheckedItems() throws {
        let longName = String(repeating: "x", count: 200)
        func bigList(_ id: String) -> WidgetListSnapshot {
            list(id, items: (0..<300).map { index in
                WidgetItemSnapshot(id: "\(id)-\(index)", name: longName, emoji: "🛒", quantity: 1, unit: "each",
                                   isChecked: index % 2 == 0)
            })
        }
        let lists = [bigList("a"), bigList("groceries"), bigList("c")]
        let levels = WatchPayload.candidates(lists, groceryListID: "groceries")
        #expect(levels.count == 4)
        #expect(levels[0] == lists)
        #expect(levels[1].allSatisfy { $0.items.count == 100 && $0.items.allSatisfy { !$0.isChecked } })
        #expect(levels[2].allSatisfy { $0.items.count == 25 })
        #expect(levels[3].map(\.id) == ["groceries"])

        #expect(WatchPayload.encoded(levels[0]) == nil)        // over the limit: not sent as is
        let smallest = try #require(WatchPayload.encoded(levels[3]))
        #expect(smallest.count <= WatchPayload.byteLimit)
        #expect(try JSONDecoder().decode([WidgetListSnapshot].self, from: smallest).first?.items.count == 25)
    }

    @Test func smallWatchPayloadIsSentComplete() throws {
        let lists = [list("groceries", items: [item("1", checked: true), item("2")])]
        let data = try #require(WatchPayload.encoded(WatchPayload.candidates(lists, groceryListID: "groceries")[0]))
        #expect(try JSONDecoder().decode([WidgetListSnapshot].self, from: data) == lists)
        #expect(WatchPayload.candidates([], groceryListID: "").first?.isEmpty == true)   // sign-out
    }

    // MARK: R2-J4-15 — deterministic travel parsing; shares need a real booking

    @Test func destinationAndWeatherUseTheEarliestPlaceInTheText() {
        for _ in 0..<5 {   // Dictionary order varies between runs; the answer must not.
            #expect(TravelParsing.destination(in: "Paris then London then Rome") == "Paris")
            #expect(TravelParsing.destination(in: "Rome, with a day in Paris") == "Rome")
            #expect(TravelParsing.weatherRaw(destination: "New York and Miami", month: 4) == "cold")
            #expect(TravelParsing.weatherRaw(destination: "Miami and New York", month: 4) == "tropical")
        }
        #expect(TravelParsing.destination(in: "Hotel in Lisbon, flight to Paris, trip to Rome") == "Paris")
        #expect(TravelParsing.earliestPhrase(["York", "New York"], in: TravelParsing.normalizedWords("New York")) == "New York")
        #expect(TravelParsing.earliestPhrase(["Paris"], in: TravelParsing.normalizedWords("Parisian")) == nil)
    }

    @Test func sharedTextNeedsAStrongSignOrTwoWeakOnes() {
        // Everyday shares that mention one travel word stay item imports.
        #expect(!TravelParsing.isLikelyBooking("Holiday cookies: flour, sugar, butter"))
        #expect(!TravelParsing.isLikelyBooking("Check out this Southwest chicken salad"))
        #expect(!TravelParsing.isLikelyBooking("Cruise control cupcakes"))
        #expect(!TravelParsing.isLikelyBooking("Headed to the shops: milk, eggs"))
        #expect(!TravelParsing.isLikelyBooking("MIX the SAN Marzano tomatoes"))   // one code-like word
        #expect(!TravelParsing.isLikelyBooking(""))
        // Strong signs: a trip phrase, an airline, a hotel.
        #expect(TravelParsing.isLikelyBooking("Trip to Rome in May"))
        #expect(TravelParsing.isLikelyBooking("Your easyJet booking"))
        #expect(TravelParsing.isLikelyBooking("Hilton reservation"))
        // Two weaker ones.
        #expect(TravelParsing.isLikelyBooking("Flight BA117 LHR"))
        #expect(TravelParsing.isLikelyBooking("LHR→JFK"))
        #expect(TravelParsing.isLikelyBooking("Check-in from 3pm on arrival"))
        #expect(!TravelParsing.isLikelyBooking("Check-in 3pm, check out the Southwest menu"))   // everyday words only
        // Calendar detection keeps its single-signal rule.
        #expect(TravelParsing.isTravelText("Flight BA117"))
    }
}
