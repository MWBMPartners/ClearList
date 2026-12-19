import AppIntents
import Foundation
import Testing
@testable import Clearlist

// What each Siri / Shortcuts intent says and writes, run through `perform()` on a sandbox:
// the App Group inbox points at a temp folder and the shared defaults the intents read are
// saved first and put back after.
// Replies are characterised as they are today. Where today's wording is a logged defect the
// test says so; the entry is in docs/IOS_RECOMMENDED_CHANGES.md.

/// The App Group state the intents read, held for one test and restored after it.
@MainActor
final class IntentSandbox {
    static let scope = "alice"
    private static let keys = [
        AISettings.masterKey, AISettings.addingItemsKey, AISettings.readingListsKey,
        AISettings.readingSpendingKey, AISettings.creatingListsKey, AISettings.checkingOffKey,
        "clearlist.widgetData", "clearlist.spendingSummary", "clearlist.groceryListID",
        "clearlist.aiExport", "clearlist.sharedLists",
    ]
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent("IntentSandbox-\(UUID().uuidString)")
    private let defaults = UserDefaults(suiteName: AppGroup.identifier)!
    private var saved: [String: Any] = [:]
    private var savedOpenListID: Any?

    init(ai: Bool = true) throws {
        for key in Self.keys { saved[key] = defaults.object(forKey: key); defaults.removeObject(forKey: key) }
        savedOpenListID = UserDefaults.standard.object(forKey: "clearlist.openListID")
        UserDefaults.standard.removeObject(forKey: "clearlist.openListID")
        try AppGroupInbox(directory: directory).activate(scope: Self.scope)
        AppGroupService.inboxDirectoryForTesting = directory
        defaults.set(ai, forKey: AISettings.masterKey)
    }

    func restore() {
        AppGroupService.inboxDirectoryForTesting = nil
        for key in Self.keys {
            if let value = saved[key] { defaults.set(value, forKey: key) } else { defaults.removeObject(forKey: key) }
        }
        if let value = savedOpenListID { UserDefaults.standard.set(value, forKey: "clearlist.openListID") }
        else { UserDefaults.standard.removeObject(forKey: "clearlist.openListID") }
        try? FileManager.default.removeItem(at: directory)
    }

    func set(_ key: String, _ allowed: Bool) { defaults.set(allowed, forKey: key) }

    func store(_ lists: [WidgetListSnapshot], grocery: String? = nil) {
        AppGroupService.writeWidgetData(lists, accountScope: Self.scope)
        if let grocery { AppGroupService.writeGroceryListID(grocery, accountScope: Self.scope) }
        AppGroupService.syncLists(lists.map { ListSummary(id: $0.id, name: $0.name, emoji: $0.emoji, accentColorHex: $0.accentColorHex, accountScope: Self.scope) },
                                  accountScope: Self.scope)
    }

    static func item(_ name: String, checked: Bool = false, emoji: String = "🛒") -> WidgetItemSnapshot {
        WidgetItemSnapshot(id: "i-\(name)", name: name, emoji: emoji, quantity: 1, unit: "each", isChecked: checked, tick: "allowed")
    }

    static func list(_ name: String, id: String? = nil, readOnly: Bool = false, pinned: Bool = false,
                     items: [WidgetItemSnapshot] = []) -> WidgetListSnapshot {
        WidgetListSnapshot(id: id ?? "id-\(name)", name: name, emoji: "🛒", accentColorHex: "#34C759", isPinned: pinned,
                           items: items, accountScope: scope, isReadOnly: readOnly)
    }
}

/// The words the intent speaks. The dialog's text is only reachable through the Objective-C
/// string that AppIntents wraps it in, whose resource resolves its own interpolation.
private func said(_ result: some ProvidesDialog) -> String {
    func text(_ value: Any, _ depth: Int) -> String? {
        guard depth < 8 else { return nil }
        if let object = value as? NSObject, object.responds(to: NSSelectorFromString("localizedStringResource")),
           let resource = object.value(forKey: "localizedStringResource") as? NSObject,
           let resolved = resource.perform(NSSelectorFromString("localize"))?.takeUnretainedValue() as? String {
            return resolved
        }
        for child in Mirror(reflecting: value).children { if let found = text(child.value, depth + 1) { return found } }
        return nil
    }
    return text(result, 0) ?? "<unreadable dialog>"
}

@MainActor
@Suite(.serialized, .appGroupExclusive) struct IntentPerformTests {

    private func sandbox(ai: Bool = true) throws -> IntentSandbox { try IntentSandbox(ai: ai) }

    private var scope: String { IntentSandbox.scope }
    private func item(_ n: String, checked: Bool = false, emoji: String = "🛒") -> WidgetItemSnapshot { IntentSandbox.item(n, checked: checked, emoji: emoji) }
    private func list(_ n: String, readOnly: Bool = false, pinned: Bool = false, items: [WidgetItemSnapshot] = []) -> WidgetListSnapshot {
        IntentSandbox.list(n, readOnly: readOnly, pinned: pinned, items: items)
    }

    // MARK: Permissions

    @Test func aiOffThrowsBeforeReading() async throws {
        let box = try sandbox(ai: false)
        defer { box.restore() }
        box.store([list("Groceries", items: [item("Milk")])])

        func readList() async throws { var i = ReadListIntent(); i.listName = "Groceries"; _ = try await i.perform() }
        func summary() async throws { var i = GetListSummaryIntent(); i.listName = "Groceries"; _ = try await i.perform() }
        func addItems() async throws { var i = AddItemsToListIntent(); i.listName = "Groceries"; i.itemNames = "eggs"; _ = try await i.perform() }
        func addGrocery() async throws { var i = AddToGroceryListIntent(); i.itemNames = "eggs"; _ = try await i.perform() }
        func checkOne() async throws { var i = CheckOffItemIntent(); i.itemName = "Milk"; _ = try await i.perform() }
        func checkMany() async throws { var i = CheckOffItemsIntent(); i.listName = "Groceries"; i.itemNames = "Milk"; _ = try await i.perform() }
        func create() async throws { var i = CreateListIntent(); i.listName = "X"; _ = try await i.perform() }
        func pack() async throws { var i = GeneratePackingListIntent(); i.destination = "Rome"; _ = try await i.perform() }
        func price() async throws { var i = GetItemPriceHistoryIntent(); i.itemName = "milk"; _ = try await i.perform() }
        let calls: [(String, () async throws -> Void)] = [
            ("readList", readList), ("summary", summary), ("addItems", addItems), ("addGrocery", addGrocery),
            ("checkOne", checkOne), ("checkMany", checkMany), ("create", create), ("pack", pack), ("price", price),
            ("groceryCount", { _ = try await GroceryCountIntent().perform() }),
            ("readGrocery", { _ = try await ReadGroceryListIntent().perform() }),
            ("spending", { _ = try await GrocerySpendingIntent().perform() }),
            ("spendingData", { _ = try await GetSpendingDataIntent().perform() }),
            ("nutrition", { _ = try await GetNutritionProfileIntent().perform() }),
            ("export", { _ = try await GetFullAnalyticsExportIntent().perform() }),
        ]
        for (name, call) in calls {
            do { try await call(); Issue.record("\(name) ran with AI off") }
            catch let error as AIPermissionError {
                guard case .aiDisabled = error else { Issue.record("\(name): \(error)"); continue }
            }
        }
        #expect(try AppGroupService.readQueue(accountScope: scope).isEmpty)
        #expect(try AppGroupService.readCreateListQueue(accountScope: scope).isEmpty)
    }

    @Test func aSubPermissionTurnedOffNamesTheAction() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries", items: [item("Milk")])])
        box.set(AISettings.readingListsKey, false)
        do { _ = try await GroceryCountIntent().perform(); Issue.record("ran") }
        catch let error as AIPermissionError {
            guard case .featureDisabled("Reading lists") = error else { Issue.record("\(error)"); return }
        }
        box.set(AISettings.addingItemsKey, false)
        var add = AddToGroceryListIntent(); add.itemNames = "eggs"
        await #expect(throws: AIPermissionError.self) { _ = try await add.perform() }
        #expect(try AppGroupService.readQueue(accountScope: scope).isEmpty)
    }

    // MARK: Read List

    @Test func readListSpeaksRemainingOrDone() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([
            list("Party", items: [item("Cake"), item("Candles"), item("Balloons"), item("Plates", checked: true)]),
            list("Done", items: [item("A", checked: true), item("B", checked: true)]),
            list("Blank"),
            list("One", items: [item("Salt")]),
        ])
        var read = ReadListIntent()
        read.listName = "party"
        #expect(said(try await read.perform()) == "🛒 Party — 3 items remaining: \(spokenList(["Cake", "Candles", "Balloons"])).")
        read.listName = "Done"
        #expect(said(try await read.perform()) == "🛒 Done is all done! 2 items checked off.")
        // An empty list has nothing unchecked, so it reads as finished.
        read.listName = "Blank"
        #expect(said(try await read.perform()) == "🛒 Blank is all done! 0 items checked off.")
        // Recommended change 1.10: a count of one reads "1 item".
        read.listName = "One"
        #expect(said(try await read.perform()) == "🛒 One — 1 item remaining: Salt.")
    }

    @Test func readListWithAMissingNameSpeaksTheErrorAndListsTheOthers() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries"), list("Trip")])
        var read = ReadListIntent()
        read.listName = "Garden"
        #expect(said(try await read.perform()) == "No list named 'Garden' found. Available: 🛒 Groceries, 🛒 Trip")
        box.store([])
        #expect(said(try await read.perform()) == "No list named 'Garden' found. Open ClearList first to sync your lists.")
    }

    @Test func readListReadsAViewOnlyList() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Shared", readOnly: true, items: [item("Tea"), item("Jam")])])
        var read = ReadListIntent()
        read.listName = "Shared"
        #expect(said(try await read.perform()) == "🛒 Shared — 2 items remaining: Tea and Jam.")
    }

    @Test func listSummarySpeaksTheCounts() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Mix", items: [item("a", checked: true), item("b"), item("c")]), list("One", items: [item("x")]), list("Empty")])
        var summary = GetListSummaryIntent()
        summary.listName = "Mix"
        #expect(said(try await summary.perform()) == "🛒 Mix: 3 items total, 1 done (33% complete).")
        summary.listName = "Empty"
        #expect(said(try await summary.perform()) == "🛒 Empty: 0 items total, 0 done (0% complete).")
        // Recommended change 1.10: "1 item total".
        summary.listName = "One"
        #expect(said(try await summary.perform()) == "🛒 One: 1 item total, 0 done (0% complete).")
        summary.listName = "Nope"
        #expect(said(try await summary.perform()).hasPrefix("No list named 'Nope' found."))
    }

    // MARK: Grocery list

    @Test func groceryCountSpeaksLeftDoneOrEmpty() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries", items: [item("a"), item("b"), item("c", checked: true)])])
        #expect(said(try await GroceryCountIntent().perform()) == "You have 2 items left on your grocery list.")
        box.store([list("Groceries", items: [item("a", checked: true), item("b", checked: true)])])
        #expect(said(try await GroceryCountIntent().perform()) == "All 2 items are checked off. You're all done!")
        box.store([list("Groceries")])
        #expect(said(try await GroceryCountIntent().perform()) == "Your grocery list is empty.")
        // Recommended change 1.10: "1 item left", and one item done says so in the singular.
        box.store([list("Groceries", items: [item("a")])])
        #expect(said(try await GroceryCountIntent().perform()) == "You have 1 item left on your grocery list.")
        box.store([list("Groceries", items: [item("a", checked: true)])])
        #expect(said(try await GroceryCountIntent().perform()) == "Your 1 item is checked off. You're all done!")
    }

    @Test func groceryIntentsNeedASyncedList() async throws {
        let box = try sandbox()
        defer { box.restore() }
        await #expect(throws: ClearlistIntentError.self) { _ = try await GroceryCountIntent().perform() }
        do { _ = try await ReadGroceryListIntent().perform() }
        catch { #expect(error.localizedDescription == "No grocery list found. Open ClearList first to sync your lists.") }
        box.store([list("Trip", readOnly: true)])
        var add = AddToGroceryListIntent(); add.itemNames = "milk"
        do { _ = try await add.perform(); Issue.record("wrote to a view-only list") }
        catch { #expect(error.localizedDescription == "Your lists are view-only, so nothing was changed. Open ClearList to refresh your access.") }
        #expect(try AppGroupService.readQueue(accountScope: scope).isEmpty)
    }

    @Test func groceryListIsTheStoredOneThenPinnedThenFirst() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("A", items: [item("a1")]), list("B", pinned: true, items: [item("b1")]), list("C", items: [item("c1")])])
        #expect(said(try await ReadGroceryListIntent().perform()) == "You have 1 item: b1.")
        box.store([list("A", items: [item("a1")]), list("B", pinned: true, items: [item("b1")]), list("C", items: [item("c1")])], grocery: "id-C")
        #expect(said(try await ReadGroceryListIntent().perform()) == "You have 1 item: c1.")
    }

    @Test func readGroceryListSpeaksUncheckedItems() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries", items: [item("Milk"), item("Eggs"), item("Bread", checked: true)])])
        #expect(said(try await ReadGroceryListIntent().perform()) == "You have 2 items: Milk and Eggs.")
        let twelve = (1...12).map { item("n\($0)") }
        box.store([list("Groceries", items: twelve)])
        #expect(said(try await ReadGroceryListIntent().perform())
                == "You have 12 items: \(spokenList((1...10).map { "n\($0)" })), and 2 more.")
        // Nothing unchecked (a finished list as well as an empty one) reads as empty.
        box.store([list("Groceries", items: [item("Milk", checked: true)])])
        #expect(said(try await ReadGroceryListIntent().perform()).hasPrefix("Your grocery list is empty."))
    }

    @Test func startShoppingOpensTheGroceryList() async throws {
        let box = try sandbox(ai: false)   // not gated by the AI switch
        defer { box.restore() }
        box.store([list("Groceries")])
        #expect(StartShoppingIntent.openAppWhenRun)
        #expect(said(try await StartShoppingIntent().perform()) == "Opening 🛒 Groceries. Tap Start Shopping to begin!")
        #expect(UserDefaults.standard.string(forKey: "clearlist.openListID") == "id-Groceries")
    }

    // MARK: Writes

    @Test func addItemsRefusesViewOnlyEnqueuesOnce() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Shared", readOnly: true), list("Groceries")])
        var add = AddItemsToListIntent()
        add.listName = "Shared"; add.itemNames = "milk"
        await #expect(throws: ClearlistIntentError.self) { _ = try await add.perform() }
        #expect(try AppGroupService.readQueue(accountScope: scope).isEmpty)

        add.listName = "groceries"; add.itemNames = "milk, eggs and bread"; add.recipeSource = "Pancakes"
        #expect(said(try await add.perform()) == "Added 3 items from Pancakes to 🛒 Groceries. Open ClearList to see them.")
        let queued = try AppGroupService.readQueue(accountScope: scope)
        #expect(queued.count == 1)
        #expect(queued[0].payload.listID == "id-Groceries")
        #expect(queued[0].payload.items.map(\.name) == ["milk", "eggs", "bread"])
        #expect(queued[0].payload.recipeSource == "Pancakes")

        add.itemNames = "salt"; add.recipeSource = ""
        #expect(said(try await add.perform()) == "Added 1 item to 🛒 Groceries. Open ClearList to see them.")
        #expect(try AppGroupService.readQueue(accountScope: scope).last?.payload.recipeSource == nil)
        #expect(try AppGroupService.readQueue(accountScope: scope).count == 2)
    }

    @Test func addItemsWithNoNamesThrowsAndWritesNothing() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries")])
        var add = AddItemsToListIntent()
        add.listName = "Groceries"; add.itemNames = " , ,"
        do { _ = try await add.perform(); Issue.record("accepted blank names") }
        catch { #expect(error.localizedDescription == "No item names were provided.") }
        #expect(try AppGroupService.readQueue(accountScope: scope).isEmpty)
    }

    @Test func addToGroceryListNamesTheItemOrTheCount() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries")])
        var add = AddToGroceryListIntent()
        add.itemNames = "milk"
        #expect(said(try await add.perform()) == "Added milk to 🛒 Groceries.")
        add.itemNames = "eggs, bread"
        #expect(said(try await add.perform()) == "Added 2 items to 🛒 Groceries.")
        let queued = try AppGroupService.readQueue(accountScope: scope)
        #expect(queued.map(\.payload.items.count) == [1, 2])
        #expect(queued.allSatisfy { $0.payload.listID == "id-Groceries" && $0.payload.recipeSource == nil })
    }

    @Test func checkOffItemQueuesAndMirrorsTheToggle() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries", items: [item("Milk", emoji: "🥛"), item("Bread", emoji: "")])])
        var check = CheckOffItemIntent()
        check.itemName = "milk"
        #expect(said(try await check.perform()) == "Checked off 🥛 Milk.")
        let toggles = try AppGroupService.readToggleQueue(accountScope: scope)
        #expect(toggles.map(\.payload.itemID) == ["i-Milk"] && toggles.map(\.payload.targetChecked) == [true])
        #expect(AppGroupService.readWidgetData().first?.items.map(\.isChecked) == [true, false])

        check.itemName = "caviar"
        #expect(said(try await check.perform()) == "I couldn't find \"caviar\" on your grocery list.")
        #expect(try AppGroupService.readToggleQueue(accountScope: scope).count == 1)

        // Logged defect 1.9: an item with no emoji leaves a double space.
        check.itemName = "bread"
        #expect(said(try await check.perform()) == "Checked off  Bread.")
    }

    @Test func checkOffItemRefusesAViewOnlyGroceryList() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries", readOnly: true, items: [item("Milk")])])
        var check = CheckOffItemIntent()
        check.itemName = "Milk"
        await #expect(throws: ClearlistIntentError.self) { _ = try await check.perform() }
        #expect(try AppGroupService.readToggleQueue(accountScope: scope).isEmpty)
    }

    @Test func checkOffItemsReportsWhatItFoundAndWhatItMissed() async throws {
        let box = try sandbox()
        defer { box.restore() }
        box.store([list("Groceries", items: [item("Milk"), item("Oat milk"), item("Eggs")]), list("Shared", readOnly: true, items: [item("Tea")])])
        var check = CheckOffItemsIntent()
        check.listName = "Groceries"; check.itemNames = "milk, milk, caviar"
        // The second "milk" falls through to the next unchecked match, not the same item twice.
        #expect(said(try await check.perform()) == "Checked off milk, milk. Couldn't find: caviar.")
        #expect(try AppGroupService.readToggleQueue(accountScope: scope).map(\.payload.itemID) == ["i-Milk", "i-Oat milk"])

        check.itemNames = "zzz"
        #expect(said(try await check.perform()) == "Couldn't find: zzz.")
        check.itemNames = " , "
        #expect(said(try await check.perform()) == "No item names were provided. Say the items to check off, separated by commas.")

        // A view-only list is not offered to a writing intent.
        check.listName = "Shared"; check.itemNames = "Tea"
        #expect(said(try await check.perform()).hasPrefix("No list named 'Shared' found. Available: 🛒 Groceries"))
        #expect(try AppGroupService.readToggleQueue(accountScope: scope).count == 2)
    }

    @Test func createListQueuesTheListAndSpeaksTheCount() async throws {
        let box = try sandbox()
        defer { box.restore() }
        var create = CreateListIntent()
        create.listName = "Camping"
        #expect(said(try await create.perform()) == "Creating Camping. Open ClearList to see it.")
        create.listName = "Party"; create.listType = "todo"; create.items = "cake, candles"
        #expect(said(try await create.perform()) == "Creating Party with 2 items. Open ClearList to see it.")
        // Recommended change 1.10: "with 1 item".
        create.listName = "Gift"; create.items = "card"
        #expect(said(try await create.perform()) == "Creating Gift with 1 item. Open ClearList to see it.")

        let queued = try AppGroupService.readCreateListQueue(accountScope: scope).map(\.payload)
        #expect(queued.map(\.name) == ["Camping", "Party", "Gift"])
        #expect(queued.map(\.listTypeRaw) == ["general", "todo", "todo"])
        #expect(queued.map(\.itemNames) == [[], ["cake", "candles"], ["card"]])
        #expect(queued.allSatisfy { $0.emoji == nil })
    }

    @Test func packingListClampsTheDaysAndQueuesTheTrip() async throws {
        let box = try sandbox()
        defer { box.restore() }
        var pack = GeneratePackingListIntent()
        pack.destination = "Lisbon"
        #expect(said(try await pack.perform()) == "Generating a 7-day packing list for Lisbon. Open ClearList to see it.")
        pack.days = 0
        #expect(said(try await pack.perform()).hasPrefix("Generating a 1-day packing list"))
        pack.days = 500; pack.tripType = "ski"; pack.weather = "cold"
        #expect(said(try await pack.perform()).hasPrefix("Generating a 60-day packing list"))

        let trips = try AppGroupService.readTravelQueue(accountScope: scope).map(\.payload)
        #expect(trips.count == 3)
        #expect(trips.map(\.tripTypeRaw) == ["general", "general", "ski"])
        #expect(trips.map(\.weatherCategoryRaw) == ["mild", "mild", "cold"])
        #expect(trips[0].rawText == "AI-generated packing list for Lisbon")
        let start = try #require(trips[2].startDate), end = try #require(trips[2].endDate)
        #expect(Calendar.current.dateComponents([.day], from: start, to: end).day == 60)
    }

    // MARK: The widget / Live Activity toggle

    @Test func toggleEditsSnapshotAndQueues() async throws {
        let box = try sandbox(ai: false)   // the widget tap is not an AI action
        defer { box.restore() }
        box.store([list("Groceries", items: [item("Milk"), item("Eggs", checked: true)])])
        // The intent carries the state shown; a tap on an unchecked item checks it.
        _ = try await ToggleItemIntent(listID: "id-Groceries", itemID: "i-Milk", isChecked: false, accountScope: scope).perform()
        var queued = try AppGroupService.readToggleQueue(accountScope: scope)
        #expect(queued.map(\.payload.itemID) == ["i-Milk"] && queued.map(\.payload.targetChecked) == [true])
        #expect(AppGroupService.readWidgetData().first?.items.map(\.isChecked) == [true, true])

        _ = try await ToggleItemIntent(listID: "id-Groceries", itemID: "i-Eggs", isChecked: true, accountScope: scope).perform()
        queued = try AppGroupService.readToggleQueue(accountScope: scope)
        #expect(queued.count == 2 && queued.last?.payload.targetChecked == false)
        #expect(AppGroupService.readWidgetData().first?.items.map(\.isChecked) == [true, false])
    }

    @Test func aToggleOnAListThatCannotBeChangedDoesNothing() async throws {
        let box = try sandbox(ai: false)
        defer { box.restore() }
        box.store([list("Shared", readOnly: true, items: [item("Tea")]), list("Mine", items: [item("Jam")])])
        _ = try await ToggleItemIntent(listID: "id-Shared", itemID: "i-Tea", isChecked: false, accountScope: scope).perform()
        _ = try await ToggleItemIntent(listID: "id-Nope", itemID: "i-Tea", isChecked: false, accountScope: scope).perform()
        _ = try await ToggleItemIntent(listID: "id-Mine", itemID: "i-Jam", isChecked: false, accountScope: "bob").perform()
        #expect(try AppGroupService.readToggleQueue(accountScope: scope).isEmpty)
        #expect(AppGroupService.readWidgetData().flatMap(\.items).allSatisfy { !$0.isChecked })
    }

    // MARK: Spending and analytics

    private func spending(trips: Int) -> SpendingSummary {
        SpendingSummary(thisMonthTotal: 123.5, lastMonthTotal: 80, thisWeekTotal: 20, thisMonthTripCount: trips, currency: "GBP", syncedAt: .now)
    }

    @Test func grocerySpendingSpeaksTheMonthOrAsksForReceipts() async throws {
        let box = try sandbox()
        defer { box.restore() }
        #expect(said(try await GrocerySpendingIntent().perform()) == "No spending data available yet. Open ClearList and scan some receipts first.")
        AppGroupService.writeSpendingSummary(spending(trips: 1), accountScope: scope)
        #expect(said(try await GrocerySpendingIntent().perform()) == "You've spent \((123.5).asCurrency) on groceries this month across 1 shop.")
        AppGroupService.writeSpendingSummary(spending(trips: 4), accountScope: scope)
        #expect(said(try await GrocerySpendingIntent().perform()) == "You've spent \((123.5).asCurrency) on groceries this month across 4 shops.")
    }

    private func export(spending: AIExportSpending? = nil, nutrition: AIExportNutrition? = nil,
                        prices: [String: [AIExportPricePoint]]? = nil) throws -> Data {
        try JSONEncoder().encode(AIExportBlob(lists: nil, spending: spending, nutrition: nutrition, recentPurchases: nil,
                                              itemPriceHistories: prices, exportedAt: .now))
    }

    @Test func spendingDataSpeaksTripsAndTopCategories() async throws {
        let box = try sandbox()
        defer { box.restore() }
        #expect(said(try await GetSpendingDataIntent().perform()) == "No spending data available. Scan some receipts in ClearList first.")
        AppGroupService.writeSpendingSummary(spending(trips: 1), accountScope: scope)
        #expect(said(try await GetSpendingDataIntent().perform())
                == "This month: \((123.5).asCurrency) across 1 shop. Last month: \((80.0).asCurrency).")
        AppGroupService.writeSpendingSummary(spending(trips: 3), accountScope: scope)
        let cats = [("Dairy", 40.4), ("Produce", 30.0), ("Bakery", 20.9), ("Drinks", 5.0)].map { AIExportCategorySpend(category: $0.0, amount: 1, percentage: $0.1) }
        AppGroupService.writeAIExport(try export(spending: AIExportSpending(thisMonthTotal: 0, lastMonthTotal: 0, thisWeekTotal: 0, tripCount: 3,
                                                                           currency: "GBP", categoryBreakdown: cats, storeBreakdown: nil)),
                                      accountScope: scope)
        #expect(said(try await GetSpendingDataIntent().perform())
                == "This month: \((123.5).asCurrency) across 3 shops. Last month: \((80.0).asCurrency). Top categories: Dairy (40%), Produce (30%), Bakery (20%).")
    }

    @Test func nutritionProfileSpeaksWholeNumbersOrAsksForReceipts() async throws {
        let box = try sandbox()
        defer { box.restore() }
        #expect(said(try await GetNutritionProfileIntent().perform()) == "No nutrition data available. Scan receipts in ClearList so it can analyse your purchases.")
        let nutrition = AIExportNutrition(avgCaloriesPerShop: 2150.9, totalProtein: 80.5, totalCarbs: 10, totalFat: 0.4,
                                          nutriScoreDistribution: [:], receiptCount: 4)
        AppGroupService.writeAIExport(try export(nutrition: nutrition), accountScope: scope)
        #expect(said(try await GetNutritionProfileIntent().perform()) == "On average, \(2150.formatted()) calories per shop. In total, 80g protein, 10g carbs and 0g fat across 4 receipts.")
    }

    @Test func priceHistorySpeaksAverageAndRange() async throws {
        let box = try sandbox()
        defer { box.restore() }
        var price = GetItemPriceHistoryIntent()
        price.itemName = "Milk"
        #expect(said(try await price.perform()) == "No price history found for \"Milk\". Scan receipts in ClearList to track prices.")
        let points = [1.0, 2.0, 3.0].map { AIExportPricePoint(date: .now, price: $0) }
        AppGroupService.writeAIExport(try export(prices: ["milk": points]), accountScope: scope)
        // The history is keyed by the lower-cased name; the reply keeps the name as spoken.
        #expect(said(try await price.perform()) == "Milk: average \((2.0).asCurrency), range \((1.0).asCurrency)–\((3.0).asCurrency) over 3 purchases.")
    }

    @Test func analyticsExportReturnsTheStoredJSON() async throws {
        let box = try sandbox()
        defer { box.restore() }
        let empty = try await GetFullAnalyticsExportIntent().perform()
        #expect(said(empty) == "No export data available. Open ClearList to sync your data.")
        #expect(empty.value == "")
        let data = try export()
        AppGroupService.writeAIExport(data, accountScope: scope)
        let result = try await GetFullAnalyticsExportIntent().perform()
        #expect(said(result) == "Export ready — \(data.count) bytes of structured data.")
        #expect(result.value == String(data: data, encoding: .utf8))
        box.set(AISettings.readingSpendingKey, false)
        await #expect(throws: AIPermissionError.self) { _ = try await GetFullAnalyticsExportIntent().perform() }
    }

    // MARK: Shortcuts

    @Test func shortcutsStayWithinAppleLimit() {
        // Apple allows ten Siri shortcuts; the provider lists ten (the Save to ClearList
        // capture shortcut took the tenth slot), which is the most Apple permits.
        #expect(ClearlistShortcutsProvider.appShortcuts.count == 10)
    }

    // MARK: Account switch (IOS-T44)

    @Test func writesRefuseAfterAccountSwitch() throws {
        let box = try sandbox()
        defer { box.restore() }
        let groceries = list("Groceries", items: [item("Milk")])
        box.store([groceries])

        // The API remembers the account that was active when the intent started.
        let api = ClearlistLocalAPI()
        try api.createList(name: "Before", type: "general", items: [])
        #expect(try AppGroupService.readCreateListQueue(accountScope: scope).count == 1)

        // Another account becomes active before the writes land.
        try AppGroupInbox(directory: box.directory).activate(scope: "bob")

        func refused(_ body: () throws -> Void) {
            do { try body(); Issue.record("write reached the new account") }
            catch AppGroupInboxError.accountChanged {}
            catch { Issue.record("\(error)") }
        }
        refused { try api.addItems(to: "id-Groceries", items: [ImportItem(name: "Eggs")], recipeSource: nil) }
        refused { try api.createList(name: "After", type: "general", items: []) }
        refused { try api.generatePackingList(TravelImportItem(destination: "Rome", startDate: nil, endDate: nil, tripTypeRaw: "city", weatherCategoryRaw: "mild", rawText: "x")) }
        refused { _ = try api.checkOff(["Milk"], in: groceries) }

        // Nothing reached the account that is active now ...
        #expect(try AppGroupService.readQueue(accountScope: "bob").isEmpty)
        #expect(try AppGroupService.readToggleQueue(accountScope: "bob").isEmpty)
        #expect(try AppGroupService.readTravelQueue(accountScope: "bob").isEmpty)
        #expect(try AppGroupService.readCreateListQueue(accountScope: "bob").isEmpty)
        // ... and the first account kept only what was written before the switch.
        try AppGroupInbox(directory: box.directory).activate(scope: scope)
        #expect(try AppGroupService.readQueue(accountScope: scope).isEmpty)
        #expect(try AppGroupService.readToggleQueue(accountScope: scope).isEmpty)
        #expect(try AppGroupService.readTravelQueue(accountScope: scope).isEmpty)
        #expect(try AppGroupService.readCreateListQueue(accountScope: scope).count == 1)
    }

    @Test func addItemsRefusesAListFromAnotherAccount() throws {
        let box = try sandbox()
        defer { box.restore() }
        // The list summary on file belongs to a different account than the active one.
        AppGroupService.syncLists([ListSummary(id: "L", name: "Other", emoji: "🛒", accentColorHex: "#000000", accountScope: "bob")], accountScope: "bob")
        do { try ClearlistLocalAPI().addItems(to: "L", items: [ImportItem(name: "x")], recipeSource: nil); Issue.record("wrote") }
        catch AppGroupInboxError.accountChanged {}
        #expect(try AppGroupService.readQueue(accountScope: scope).isEmpty)
    }

    @Test func checkOffRefusesAListSnapshotFromAnotherAccount() throws {
        let box = try sandbox()
        defer { box.restore() }
        var foreign = list("Groceries", items: [item("Milk")])
        foreign.accountScope = "bob"
        do { _ = try ClearlistLocalAPI().checkOff(["Milk"], in: foreign); Issue.record("wrote") }
        catch AppGroupInboxError.accountChanged {}
        #expect(try AppGroupService.readToggleQueue(accountScope: scope).isEmpty)
    }
}
