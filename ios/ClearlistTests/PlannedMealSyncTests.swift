//
//  PlannedMealSyncTests.swift
//  ClearlistTests
//
//  `list_items.meal` and `meal_shopping` (20261226100000; android/docs/API_CONTRACT.md §15.1): V1's rows and patches are
//  the same requests as before, so a server without the columns takes them; a meal is sent, merged and cleared whole; and
//  an older app's write leaves it. Android: `PlannedMealSyncTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let link = "0a1b2c3d-0000-4000-8000-00000000000f"
private let columns = ["meal", "meal_shopping"]

@MainActor
@Suite struct PlannedMealSyncTests {
    private let listID = UUID()
    private func pie(_ servings: Int = 4) -> PlannedMeal { PlannedMeal(date: "2026-12-26", slot: .dinner, servings: servings, link: link) }
    private func pasta(_ amount: Int64 = 400) -> MealShoppingRecord {
        MealShoppingRecord(key: "pasta|mass|", name: "pasta", amount: RecipeDocument.amount(String(amount)), unit: .g, link: link)
    }

    private func remote(_ row: [String: Any]) throws -> RemoteListItem {
        var row = row
        row["updated_at"] = "2026-12-22T10:00:00Z"
        return try JSONDecoder().decode(RemoteListItem.self, from: JSONSerialization.data(withJSONObject: row))
    }

    @Test func withoutAMealEveryRowAndPatchIsV1s() {
        let item = ListItem(name: "Milk")
        let v1: Set = ["id", "list_id", "user_id", "source", "added_by", "name", "emoji", "quantity", "unit", "category", "is_checked",
                       "sort_order", "notes", "price", "recipe_source", "checked_by", "checked_at"]
        #expect(Set(SupabaseRows.item(item, listID: listID, userID: "u").keys) == v1)
        #expect(Set(SupabaseRows.item(item, listID: listID, userID: "u", soleWriter: true).keys)
            == v1.union(SyncedItemFields.optionalColumns))
        #expect(!SyncedItemFields.optionalColumns.contains { columns.contains($0) })
        let base = SyncedItemFields(item)
        item.name = "Oat milk"
        #expect(Set(SyncedItemFields(item).changes(since: base).keys) == ["name"])
        // Taking away a meal it never had marks nothing.
        #expect(item.setMeal(nil) && item.setMealShopping(nil) && item.mealJSON == nil && item.mealShoppingJSON == nil)
    }

    @Test func aMealIsSentWholeAndClearedWithANull() throws {
        let item = ListItem(name: "Pie")
        let base = SyncedItemFields(item)
        #expect(item.setMeal(pie()) && item.setMealShopping(pasta()))
        let patch = SyncedItemFields(item).changes(since: base)
        #expect(Set(patch.keys) == Set(columns))
        #expect(patch["meal"] as? String == #"{"date":"2026-12-26","link":"\#(link)","servings":4,"slot":"dinner"}"#)
        for sole in [false, true] {
            let row = SupabaseRows.item(item, listID: listID, userID: "u", soleWriter: sole)
            #expect(row["meal"] as? String == item.mealJSON && row["meal_shopping"] as? String == item.mealShoppingJSON)
        }
        // Another member's phone reads the same meal, and nothing is left to send back.
        let theirs = ListItem(name: "Pie")
        let received = SyncedItemFields(try remote(SupabaseRows.item(item, listID: listID, userID: "u")), fallback: theirs)
        received.apply(to: theirs)
        #expect(theirs.meal == pie() && theirs.mealShopping == pasta())
        #expect(SyncedItemFields(theirs).changes(since: received).isEmpty)

        // Taken away: a null for the shared list's PATCH, and on the owner's own row until it is gone for good.
        let sent = SyncedItemFields(item)
        #expect(item.setMeal(nil) && item.setMealShopping(nil) && item.meal == nil)
        let cleared = SyncedItemFields(item).changes(since: sent)
        #expect(Set(cleared.keys) == Set(columns) && cleared.values.allSatisfy { $0 is NSNull })
        let backup = SupabaseRows.item(item, listID: listID, userID: "u", soleWriter: true)
        #expect(columns.allSatisfy { backup[$0] is NSNull })
        // A shared list's full row can land on another member's: no nulls.
        let shared = SupabaseRows.item(item, listID: listID, userID: "u")
        #expect(columns.allSatisfy { shared[$0] == nil })
        // The next pull doesn't undo the mark.
        SyncedItemFields(item).apply(to: item)
        #expect(item.mealJSON == "")
    }

    @Test func anOlderAppsWriteKeepsTheMealAndTwoPeoplesEditsMerge() throws {
        let item = ListItem(name: "Pie")
        item.setMeal(pie())
        var server = SupabaseRows.item(item, listID: listID, userID: "u")
        let base = SyncedItemFields(item)
        // An older app renames it: its PATCH, or its whole row upserted over ours, names no meal column.
        let old = ListItem(name: "Leek pie")
        old.id = item.id
        server.merge(SupabaseRows.item(old, listID: listID, userID: "v")) { _, new in new }
        // Meanwhile this person made it for eight.
        item.setMeal(pie(8))
        let merged = SyncedItemFields(try remote(server), fallback: item).merging(localEdits: SyncedItemFields(item), since: base)
        merged.apply(to: item)
        #expect(item.name == "Leek pie" && item.meal == pie(8))
        // With no local edit, the other person's meal wins, whole.
        let untouched = SyncedItemFields(item)
        server["meal"] = PlannedMeal(date: "2026-12-27", slot: .lunch).encoded()
        SyncedItemFields(try remote(server), fallback: item).merging(localEdits: SyncedItemFields(item), since: untouched).apply(to: item)
        #expect(item.meal == PlannedMeal(date: "2026-12-27", slot: .lunch))
    }

    @Test func aServerOrAJournalWithoutTheColumnsReadsAsNoMeal() throws {
        let row = SupabaseRows.item(ListItem(name: "Milk"), listID: listID, userID: "u")
        #expect(row["meal"] == nil)
        let fields = SyncedItemFields(try remote(row), fallback: ListItem(name: "Milk"))
        #expect(fields.meal == nil && fields.mealShopping == nil)
        // A journal written before them.
        var journal = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(fields)) as? [String: Any])
        for key in ["meal", "mealShopping"] { journal[key] = nil }
        #expect(try JSONDecoder().decode(SyncedItemFields.self, from: JSONSerialization.data(withJSONObject: journal)) == fields)
    }

    @Test func whatThisVersionCantReadIsKeptAndWhatTheServerCantHoldIsNeverSent() throws {
        let item = ListItem(name: "Pie")
        var row = SupabaseRows.item(item, listID: listID, userID: "u")
        row["meal"] = #"{"when":"soon"}"#
        SyncedItemFields(try remote(row), fallback: item).apply(to: item)
        #expect(item.meal == nil && item.mealJSON == #"{"when":"soon"}"#)
        #expect(SupabaseRows.item(item, listID: listID, userID: "u")["meal"] as? String == #"{"when":"soon"}"#)
        // Out of bounds: refused, with nothing changed.
        #expect(!item.setMeal(PlannedMeal(date: "2026-02-30", slot: .dinner)))
        #expect(item.mealJSON == #"{"when":"soon"}"#)
        // Too long for the CHECK (an iCloud copy from a later version): not sent, not cut, not lost.
        let long = String(repeating: "x", count: PlannedMeal.maxLength + 1)
        item.mealJSON = long
        let fields = SyncedItemFields(item)
        #expect(fields.meal == nil)
        fields.apply(to: item)
        #expect(item.mealJSON == long)
    }

    @Test func aCopyKeepsTheMeal() {
        let item = ListItem(name: "Pie")
        item.setMeal(pie())
        item.setMealShopping(pasta())
        let copy = ListTemplates.copy(of: item)
        #expect(copy.meal == pie() && copy.mealShopping == pasta())
    }
}
