import Foundation
import SwiftData
import Testing
@testable import Clearlist

private final class DinnerBundleToken {}

private func draft(_ raw: Any?) throws -> DinnerDraft {
    let o = try #require(raw as? [String: Any])
    func text(_ row: [String: Any], _ key: String) -> String? { row[key] as? String }
    func money(_ row: [String: Any], _ key: String) -> Int64? { (row[key] as? NSNumber)?.int64Value }
    func rows(_ key: String) -> [[String: Any]] { o[key] as? [[String: Any]] ?? [] }
    var d = DinnerDraft(currency: o["currency"] as! String)
    d.title = o["title"] as! String
    d.day = text(o, "day")
    d.time = text(o, "time")
    d.guests = o["guests"] as? Int
    d.budgetMinor = money(o, "budget")
    d.dishes = rows("dishes").map { .init(id: text($0, "id")!, saved: $0["saved"] as? Bool ?? false, name: text($0, "name")!, who: text($0, "who")) }
    d.shopping = rows("shopping").map { .init(id: text($0, "id")!, saved: $0["saved"] as? Bool ?? false, name: text($0, "name")!, priceMinor: money($0, "price")) }
    d.jobs = rows("jobs").map { .init(id: text($0, "id")!, saved: $0["saved"] as? Bool ?? false, name: text($0, "name")!,
                                      daysBefore: $0["daysBefore"] as? Int ?? 0, time: text($0, "time"), who: text($0, "who")) }
    return d
}

/// The shared cases of `DinnerPlanVectors.json`.
@Suite struct DinnerPlanVectorTests {
    private func cases(_ key: String) throws -> [[String: Any]] {
        let url = try #require(Bundle(for: DinnerBundleToken.self).url(forResource: "DinnerPlanVectors", withExtension: "json"))
        let all = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
        return try #require(all[key] as? [[String: Any]])
    }

    @Test func preparationLines() throws {
        for row in try cases("jobLines") {
            let job = DinnerPlan.job(row["line"] as! String, id: "j")
            #expect(job.name == row["name"] as? String)
            #expect(job.time == row["time"] as? String, "\(job.name)")
        }
    }

    @Test func merging() throws {
        for row in try cases("merge") {
            let out = DinnerPlan.merge(try draft(row["into"]), adding: try draft(row["add"]))
            #expect(out.title == row["title"] as? String && out.day == row["day"] as? String && out.time == row["time"] as? String)
            #expect(out.guests == row["guests"] as? Int && out.budgetMinor == (row["budget"] as? NSNumber)?.int64Value)
            #expect(out.dishes.map(\.name) == row["dishes"] as? [String])
            #expect(out.shopping.map(\.name) == row["shopping"] as? [String])
            #expect(out.jobs.map(\.name) == row["jobs"] as? [String])
        }
    }

    @Test func money() throws {
        for row in try cases("money") {
            let sum = DinnerPlan.money(try draft(row["draft"]))
            #expect(sum.planned == (row["planned"] as! NSNumber).int64Value && sum.unpriced == row["unpriced"] as? Int)
            #expect(sum.left == (row["left"] as? NSNumber)?.int64Value)
        }
    }

    @Test func problems() throws {
        for row in try cases("problems") {
            #expect(DinnerPlan.problems(try draft(row["draft"])).map(\.rawValue) == row["problems"] as? [String])
        }
    }

    @Test func changes() throws {
        for row in try cases("changes") {
            let out = DinnerPlan.changes(from: try draft(row["from"]), to: try draft(row["to"]))
            #expect(out.isEmpty == row["empty"] as? Bool)
            if out.isEmpty { continue }
            #expect(out.title == row["title"] as? Bool && out.date == row["date"] as? Bool && out.budget == row["budget"] as? Bool)
            #expect(out.dishes.map(\.name) == row["newDishes"] as? [String])
            #expect(out.shopping.map(\.name) == row["newShopping"] as? [String])
            #expect(out.jobs.map(\.name) == row["newJobs"] as? [String])
            let edits = try #require(row["edits"] as? [[String: Any]]).map { e -> DinnerPlan.Edit in
                var edit = DinnerPlan.Edit(id: e["id"] as! String)
                edit.name = e["name"] as? String
                if let who = e["who"] { edit.setsWho = true; edit.who = who as? String }
                if let price = e["price"] { edit.setsPrice = true; edit.priceMinor = (price as? NSNumber)?.int64Value }
                if let due = e["due"] as? [String: Any] {
                    edit.setsDue = true
                    edit.due = DinnerPlan.Due(daysBefore: due["daysBefore"] as! Int, time: due["time"] as! String)
                }
                return edit
            }
            #expect(out.edits == edits)
        }
    }
}

// MARK: - Saving

@MainActor
private struct Store {
    let container: ModelContainer
    var context: ModelContext { container.mainContext }
    var writer: DinnerPlanWriter { DinnerPlanWriter(context: context) }

    init() throws {
        container = try ModelContainer(
            for: ClearList.self, ListItem.self, AppliedInboxOperation.self, StoreLayout.self, PurchaseHistory.self, Receipt.self,
            ReceiptItem.self, HouseholdMember.self, UserCustomItem.self, CustomEmojiMapping.self, Recipe.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    }

    var lists: [ClearList] { (try? context.fetch(FetchDescriptor<ClearList>())) ?? [] }
    var items: [ListItem] { (try? context.fetch(FetchDescriptor<ListItem>())) ?? [] }

    var filled: DinnerDraft {
        var draft = DinnerDraft(currency: "GBP")
        draft.title = "Saturday dinner"
        draft.day = "2027-01-09"
        draft.time = "19:00"
        draft.budgetMinor = 10_000
        draft.dishes = [.init(id: "n1", name: "Roast chicken")]
        draft.shopping = [.init(id: "n2", name: "2 kg potatoes", priceMinor: 250)]
        draft.jobs = [.init(id: "n3", name: "Make stock", daysBefore: 1, time: "18:00")]
        return draft
    }
}

private struct DiskFull: Error {}

@MainActor
@Suite struct DinnerPlanWriterTests {
    @Test func aNewDinnerIsSavedTogetherAndReadsBackAsItWas() async throws {
        let store = try Store()
        let saved = try await store.writer.save(store.filled, from: store.writer.draft(of: nil), project: nil, people: [])
        #expect(saved.notice == nil)
        #expect(saved.project.projectKind == .dinnerParty && saved.project.projectBudget?.minor == 10_000)
        let shopping = try #require(store.writer.shoppingList(of: saved.project))
        #expect(shopping.items.map(\.name) == ["potatoes"] && shopping.items.first?.unit == "kg")

        let back = store.writer.draft(of: saved.project)
        #expect(back.title == "Saturday dinner" && back.day == "2027-01-09" && back.time == "19:00")
        #expect(back.dishes.map(\.name) == ["Roast chicken"] && back.jobs.map(\.name) == ["Make stock"])
        #expect(back.jobs.first?.daysBefore == 1 && back.jobs.first?.time == "18:00")
        #expect(back.shopping.map(\.priceMinor) == [250])
        #expect(DinnerPlan.changes(from: back, to: back).isEmpty)
    }

    @Test func aFailedSaveLeavesNothingBehind() async throws {
        let store = try Store()
        var writer = store.writer
        writer.commit = { _ in throw DiskFull() }
        await #expect(throws: DinnerSaveError.self) {
            _ = try await writer.save(store.filled, from: writer.draft(of: nil), project: nil, people: [])
        }
        #expect(store.lists.isEmpty && store.items.isEmpty)
    }

    @Test func aFailedEditLeavesTheDinnerAsItWas() async throws {
        let store = try Store()
        let project = try await store.writer.save(store.filled, from: store.writer.draft(of: nil), project: nil, people: []).project
        let original = store.writer.draft(of: project)
        var edited = original
        edited.title = "Sunday lunch"
        edited.dishes[0].name = "Nut roast"
        edited.jobs.append(.init(id: "n9", name: "Lay the table"))
        var writer = store.writer
        writer.commit = { _ in throw DiskFull() }
        await #expect(throws: DinnerSaveError.self) {
            _ = try await writer.save(edited, from: original, project: project, people: [])
        }
        #expect(store.writer.draft(of: project) == original)
        #expect(store.items.count == 3)
    }

    /// The save takes what was waiting first, so the project's items are unread when its name changes: the order in which
    /// `rollback()` closes the app on iOS 27 (`undoUnsaved`).
    @Test func aFailedEditAfterAnotherSaveIsTakenBackToo() async throws {
        let store = try Store()
        let project = try await store.writer.save(store.filled, from: store.writer.draft(of: nil), project: nil, people: []).project
        let original = store.writer.draft(of: project)
        var edited = original
        edited.title = "Sunday lunch"
        edited.dishes.append(.init(id: "n8", name: "Trifle"))
        edited.jobs.append(.init(id: "n9", name: "Lay the table"))
        project.markAsUpdated()
        for item in project.items { item.notes = "Waiting to be saved" }
        var writer = store.writer
        writer.commit = { _ in throw DiskFull() }
        await #expect(throws: DinnerSaveError.self) {
            _ = try await writer.save(edited, from: original, project: project, people: [])
        }
        #expect(project.name == "Saturday dinner" && store.items.count == 3 && !store.context.hasChanges)
    }

    @Test func aViewerSavesNothing() async throws {
        let store = try Store()
        let project = ProjectEdits.create(name: "Theirs", type: .dinnerParty, date: nil, budget: nil, in: store.context)
        project.isSharedRemotely = true
        project.shareRole = "viewer"
        try store.context.save()
        var draft = store.filled
        draft.day = nil
        draft.jobs = []
        await #expect(throws: DinnerSaveError.self) {
            _ = try await store.writer.save(draft, from: store.writer.draft(of: project), project: project, people: [])
        }
        #expect(store.items.isEmpty && store.lists.count == 1)
    }
}
