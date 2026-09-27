//
//  Cycle2PipelineTests.swift
//  ClearlistTests
//
//  Companion data pipeline: which saves refresh which App Group outputs, the
//  unchanged-snapshot gate, the bounded inbox dedup record and its markers, and the
//  one-fetch receipt data behind Siri's spending summary and the AI export.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle2PipelineTests {

    private func makeContext() throws -> (ModelContainer, ModelContext) {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(
            for: ClearList.self, ListItem.self, PurchaseHistory.self, Receipt.self, ReceiptItem.self,
                NutritionCache.self, AppliedInboxOperation.self,
            configurations: config
        )
        return (container, ModelContext(container))
    }

    private final class SaveRecorder: @unchecked Sendable {
        var changes: (lists: Bool, receipts: Bool)?
    }

    /// Saves `context` and returns ContentView's classification of the didSave it posted.
    private func classifySave(_ context: ModelContext) throws -> (lists: Bool, receipts: Bool) {
        let recorder = SaveRecorder()
        let token = NotificationCenter.default.addObserver(forName: ModelContext.didSave, object: context, queue: nil) { notification in
            MainActor.assumeIsolated { recorder.changes = ContentView.companionChanges(in: notification) }
        }
        defer { NotificationCenter.default.removeObserver(token) }
        try context.save()
        return try #require(recorder.changes)
    }

    // MARK: Refresh gate

    @Test func checkOffsRefreshListsButNeverRecomputeReceiptData() throws {
        let (_, context) = try makeContext()
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        let items = (0..<10).map { ListItem(name: "Item \($0)", sortOrder: $0) }
        for item in items { item.list = list; context.insert(item) }
        #expect(try classifySave(context) == (true, false))

        // "Check off 10 items in shopping mode": each save touches the item, its list
        // and a new PurchaseHistory row — lists refresh, receipt data stays cached.
        var receiptRecomputes = 0
        for item in items {
            item.toggleChecked()
            list.markAsUpdated()
            PurchaseHistoryService.record(item, listName: list.name, in: context)
            let changes = try classifySave(context)
            #expect(changes.lists)
            if changes.receipts { receiptRecomputes += 1 }
        }
        #expect(receiptRecomputes == 0)

        // Purchase history or inbox markers alone refresh nothing.
        context.insert(PurchaseHistory(itemName: "milk", quantity: 1, unit: "each", listName: "Groceries"))
        #expect(try classifySave(context) == (false, false))
        context.insert(AppliedInboxOperation(operationID: UUID(), accountScope: "guest"))
        #expect(try classifySave(context) == (false, false))

        // Receipts and nutrition rows are what the spending summary and AI read.
        let receipt = Receipt(storeName: "Tesco", total: 3)
        context.insert(receipt)
        #expect(try classifySave(context) == (false, true))
        context.insert(NutritionCache(normalizedItemName: "milk"))
        #expect(try classifySave(context) == (false, true))
        context.delete(receipt)
        #expect(try classifySave(context).receipts)
    }

    @Test func aSaveWithoutChangeDetailsRefreshesEverything() {
        let bare = Notification(name: ModelContext.didSave)
        #expect(ContentView.companionChanges(in: bare) == (true, true))
    }

    @Test func identicalSnapshotBytesAreNotRewritten() throws {
        let suite = "cycle2.pipeline.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let first = try JSONEncoder().encode(WidgetListSnapshot.sampleData)
        var edited = WidgetListSnapshot.sampleData
        edited.items[0].isChecked = true
        let second = try JSONEncoder().encode(edited)

        #expect(AppGroupService.replace("widget", with: first, in: defaults))
        #expect(!AppGroupService.replace("widget", with: first, in: defaults))
        #expect(AppGroupService.replace("widget", with: second, in: defaults))
        #expect(defaults.data(forKey: "widget") == second)
        #expect(WidgetListSnapshot.sampleData != edited)
    }

    // MARK: Inbox dedup record

    private func inbox() -> AppGroupInbox {
        AppGroupInbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
    }

    private func storedState(_ inbox: AppGroupInbox) throws -> AppGroupInbox.State {
        try JSONDecoder().decode(AppGroupInbox.State.self,
                                 from: Data(contentsOf: inbox.directory.appendingPathComponent("inbox.json")))
    }

    @Test func redeliveredWatchToggleIsReportedAndNeverQueuedTwice() throws {
        let inbox = inbox()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        let id = UUID()
        #expect(try inbox.enqueue("tap", kind: "toggle", scope: "alice", id: id))
        #expect(try !inbox.enqueue("tap", kind: "toggle", scope: "alice", id: id))
        #expect(try inbox.read(String.self, kind: "toggle", scope: "alice").count == 1)
        try inbox.acknowledge(ids: [id], kind: "toggle", scope: "alice")
        #expect(try !inbox.enqueue("tap", kind: "toggle", scope: "alice", id: id))
        #expect(try inbox.read(String.self, kind: "toggle", scope: "alice").isEmpty)
        // Operations with inbox-assigned IDs are always new.
        #expect(try inbox.enqueue("siri", kind: "toggle", scope: "alice"))
    }

    @Test func completedIDsOnlyRecordRedeliverableOperationsAndStayBounded() throws {
        let inbox = inbox()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try inbox.activate(scope: "alice")
        for index in 0..<200 { try inbox.enqueue("siri \(index)", kind: "import", scope: "alice") }
        try inbox.acknowledge(ids: Set(try inbox.read(String.self, kind: "import", scope: "alice").map(\.id)),
                              kind: "import", scope: "alice")
        #expect(try storedState(inbox).completedIDs["alice"] == nil)

        var watchIDs: [UUID] = []
        for _ in 0..<1_050 {
            let id = UUID()
            watchIDs.append(id)
            try inbox.enqueue("tap", kind: "toggle", scope: "alice", id: id)
            try inbox.acknowledge(ids: [id], kind: "toggle", scope: "alice")
        }
        let completed = try #require(try storedState(inbox).completedIDs["alice"])
        #expect(completed == Array(watchIDs.suffix(AppGroupInbox.completedIDLimit)))
        #expect(try !inbox.enqueue("tap", kind: "toggle", scope: "alice", id: watchIDs.last!))
    }

    @Test func legacyUnboundedRecordIsReadAndTrimmedOnTheNextAcknowledgment() throws {
        let inbox = inbox()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        try FileManager.default.createDirectory(at: inbox.directory, withIntermediateDirectories: true)
        // Older builds stored a Set of every acknowledged ID.
        let legacyIDs = Set((0..<5_000).map { _ in UUID() })
        let legacy: [String: Any] = ["version": 1, "activeScope": "alice", "legacyMigrated": true, "operations": [],
                                     "completedIDs": ["alice": legacyIDs.map(\.uuidString)]]
        try JSONSerialization.data(withJSONObject: legacy).write(to: inbox.directory.appendingPathComponent("inbox.json"))

        #expect(try !inbox.enqueue("tap", kind: "toggle", scope: "alice", id: legacyIDs.first!))
        try inbox.enqueue("siri", kind: "import", scope: "alice")
        try inbox.acknowledge(ids: Set(try inbox.read(String.self, kind: "import", scope: "alice").map(\.id)),
                              kind: "import", scope: "alice")
        #expect(try storedState(inbox).completedIDs["alice"]?.count == AppGroupInbox.completedIDLimit)
    }

    @Test func unchangedTransactionsDoNotRewriteTheInbox() throws {
        let inbox = inbox()
        defer { try? FileManager.default.removeItem(at: inbox.directory) }
        let url = inbox.directory.appendingPathComponent("inbox.json")
        func fileNumber() throws -> Int {
            try #require(try FileManager.default.attributesOfItem(atPath: url.path)[.systemFileNumber] as? Int)
        }
        try inbox.activate(scope: "alice")
        let written = try fileNumber()
        // The Watch re-activates the same scope on every applicationContext.
        try inbox.activate(scope: "alice")
        _ = try inbox.orderedToggles(kind: "toggle", scope: "alice")
        #expect(try fileNumber() == written)
        try inbox.enqueue("new", kind: "import", scope: "alice")
        #expect(try fileNumber() != written)
    }

    @Test func snapshotReadCostWithBoundedVersusLegacyRecord() throws {
        func timePerRead(completedCount: Int) throws -> Duration {
            let inbox = inbox()
            defer { try? FileManager.default.removeItem(at: inbox.directory) }
            var state = AppGroupInbox.State()
            state.activeScope = "alice"
            state.completedIDs["alice"] = (0..<completedCount).map { _ in UUID() }
            try FileManager.default.createDirectory(at: inbox.directory, withIntermediateDirectories: true)
            try JSONEncoder().encode(state).write(to: inbox.directory.appendingPathComponent("inbox.json"))
            let clock = ContinuousClock()
            #expect(try inbox.activeScope() == "alice")
            return try clock.measure { for _ in 0..<50 { _ = try inbox.activeScope() } } / 50
        }
        // Every widget/Siri snapshot read checks the active scope. A year of 30
        // companion actions a day left ~11k IDs; the record now tops out at 1000.
        let legacy = try timePerRead(completedCount: 11_000)
        let bounded = try timePerRead(completedCount: AppGroupInbox.completedIDLimit)
        print("W6A-INBOX activeScope() per read: 11000 IDs \(legacy) → 1000 IDs \(bounded)")
        #expect(bounded < legacy)
    }

    // MARK: Applied-operation markers

    @Test func markerLookupFetchesOnlyTheBatchInTheAccount() throws {
        let (_, context) = try makeContext()
        let batch = [UUID(), UUID()]
        context.insert(AppliedInboxOperation(operationID: batch[0], accountScope: "alice"))
        context.insert(AppliedInboxOperation(operationID: batch[1], accountScope: "bob"))
        for _ in 0..<50 { context.insert(AppliedInboxOperation(operationID: UUID(), accountScope: "alice")) }
        try context.save()
        let markers = try ContentView.appliedInboxMarkers(for: batch + [UUID()], accountScope: "alice", in: context)
        #expect(markers.map(\.operationID) == [batch[0]])
    }

    // MARK: Receipt data

    /// 400 receipts over ~12 weeks (item j bought 100 - 2j times, so the top 20 is
    /// unambiguous), 50 older receipts and nutrition rows for 20 of the items.
    private func seedReceipts(_ context: ModelContext, now: Date) {
        var receipts: [Receipt] = []
        for index in 0..<400 {
            let receipt = Receipt(storeName: ["Tesco", "Aldi", "Lidl"][index % 3],
                                  receiptDate: now.addingTimeInterval(-Double(index) * 5 * 3600), total: 10 + Double(index % 17))
            context.insert(receipt)
            receipts.append(receipt)
        }
        for index in 0..<50 {
            context.insert(Receipt(storeName: "Old", receiptDate: now.addingTimeInterval(-Double(100 + index) * 86_400), total: 5))
        }
        for name in 0..<40 {
            for purchase in 0..<(100 - 2 * name) {
                let item = ReceiptItem(name: "Item \(name)", category: .produce, quantity: 1,
                                       unitPrice: 1 + Double((name + purchase) % 9) / 4)
                context.insert(item)
                receipts[(purchase * 7 + name * 13) % receipts.count].items.append(item)
            }
            if name < 20 {
                context.insert(NutritionCache(normalizedItemName: "item \(name)", caloriesPer100g: 100, proteinPer100g: 5,
                                              nutriScore: .b))
            }
        }
    }

    /// The per-call reference: one receipt fetch per former AnalyticsService call:
    /// 4 totals for Siri, then the AI export's 4 totals, 3 breakdowns, an all-receipts
    /// fetch kept to 20, top items and one price-history fetch per top item (34 fetches).
    private func legacyReceiptData(_ context: ModelContext, now: Date) -> (SpendingSummary, AIExportService.ReceiptSections) {
        func fetch(_ start: Date, _ end: Date) -> [Receipt] { AnalyticsService.fetchReceipts(from: start, to: end, in: context) }
        let calendar = Calendar.current
        let monthStart = calendar.dateInterval(of: .month, for: now)!.start
        let lastMonthStart = calendar.date(byAdding: .month, value: -1, to: monthStart)!
        let weekStart = calendar.dateInterval(of: .weekOfYear, for: now)!.start
        let threeMonthsAgo = calendar.date(byAdding: .month, value: -3, to: now)!
        func totals() -> (month: Double, lastMonth: Double, week: Double, trips: Int) {
            (AnalyticsService.totalSpend(fetch(monthStart, now)), AnalyticsService.totalSpend(fetch(lastMonthStart, monthStart)),
             AnalyticsService.totalSpend(fetch(weekStart, now)), fetch(monthStart, now).count)
        }
        let siri = totals()
        let summary = SpendingSummary(thisMonthTotal: siri.month, lastMonthTotal: siri.lastMonth, thisWeekTotal: siri.week,
                                      thisMonthTripCount: siri.trips, currency: "GBP", syncedAt: now)
        let ai = totals()
        let spending = AIExportSpending(
            thisMonthTotal: ai.month, lastMonthTotal: ai.lastMonth, thisWeekTotal: ai.week, tripCount: ai.trips, currency: "GBP",
            categoryBreakdown: AnalyticsService.categoryBreakdown(fetch(threeMonthsAgo, now)).map {
                AIExportCategorySpend(category: $0.category.displayName, amount: $0.amount, percentage: $0.percentage)
            },
            storeBreakdown: AnalyticsService.storeComparison(fetch(threeMonthsAgo, now)).map {
                AIExportStoreSpend(store: $0.store, totalSpend: $0.totalSpend, tripCount: $0.tripCount, averageSpend: $0.averageSpend)
            })
        let nutrition = AnalyticsService.nutritionReport(fetch(threeMonthsAgo, now), in: context).map {
            AIExportNutrition(avgCaloriesPerShop: $0.summary.avgCaloriesPerShop, totalProtein: $0.summary.totalProtein,
                              totalCarbs: $0.summary.totalCarbs, totalFat: $0.summary.totalFat,
                              nutriScoreDistribution: Dictionary(uniqueKeysWithValues: $0.summary.nutriScoreDistribution.map { ($0.key.rawValue, $0.value) }),
                              receiptCount: $0.summary.receiptCount)
        }
        let all = (try? context.fetch(FetchDescriptor<Receipt>(sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]))) ?? []
        var histories: [String: [AIExportPricePoint]] = [:]
        for top in AnalyticsService.topItems(fetch(threeMonthsAgo, now), limit: 20) {
            histories[top.name.lowercased()] = AnalyticsService.itemPriceHistory(fetch(threeMonthsAgo, now), normalizedName: top.name)
                .map { AIExportPricePoint(date: $0.date, price: $0.price) }
        }
        return (summary, AIExportService.ReceiptSections(
            spending: spending, nutrition: nutrition,
            recentPurchases: all.prefix(20).map { AIExportPurchase(date: $0.receiptDate, store: $0.storeName, total: $0.total, itemCount: $0.items.count) },
            itemPriceHistories: histories))
    }

    @Test func oneFetchReceiptDataMatchesTheLegacyExportAndIsFaster() throws {
        let (_, context) = try makeContext()
        let now = Date()
        seedReceipts(context, now: now)
        try context.save()

        let (legacySummary, legacy) = legacyReceiptData(context, now: now)
        let (summary, optionalSections) = AIExportService.receiptData(in: context, includingAI: true, now: now)
        let sections = try #require(optionalSections)
        #expect(summary.thisMonthTotal == legacySummary.thisMonthTotal)
        #expect(summary.lastMonthTotal == legacySummary.lastMonthTotal)
        #expect(summary.thisWeekTotal == legacySummary.thisWeekTotal)
        #expect(summary.thisMonthTripCount == legacySummary.thisMonthTripCount)
        #expect(sections.spending.thisMonthTotal == legacy.spending.thisMonthTotal)
        #expect(sections.spending.tripCount == legacy.spending.tripCount)
        #expect(sections.spending.categoryBreakdown?.map(\.amount) == legacy.spending.categoryBreakdown?.map(\.amount))
        #expect(sections.spending.storeBreakdown?.map(\.store).sorted() == legacy.spending.storeBreakdown?.map(\.store).sorted())
        #expect(sections.nutrition?.avgCaloriesPerShop == legacy.nutrition?.avgCaloriesPerShop)
        #expect(sections.nutrition?.nutriScoreDistribution == legacy.nutrition?.nutriScoreDistribution)
        #expect(sections.recentPurchases.map(\.date) == legacy.recentPurchases.map(\.date))
        #expect(sections.itemPriceHistories.count == 20)
        #expect(Set(sections.itemPriceHistories.keys) == Set(legacy.itemPriceHistories.keys))
        for (name, points) in legacy.itemPriceHistories {
            #expect(sections.itemPriceHistories[name]?.map(\.price).sorted() == points.map(\.price).sorted())
            #expect(sections.itemPriceHistories[name]?.map(\.date) == points.map(\.date))
        }

        // AI off: only Siri's totals, from the same single fetch.
        #expect(AIExportService.receiptData(in: context, includingAI: false, now: now).sections == nil)

        let clock = ContinuousClock()
        let runs = 2
        let before = clock.measure { for _ in 0..<runs { _ = legacyReceiptData(context, now: now) } } / runs
        let after = clock.measure { for _ in 0..<runs { _ = AIExportService.receiptData(in: context, includingAI: true, now: now) } } / runs
        print("W6A-AIEXPORT receipt data per refresh (450 receipts, 2440 items): legacy \(before) → one-fetch \(after)")
        #expect(after < before)
    }
}
