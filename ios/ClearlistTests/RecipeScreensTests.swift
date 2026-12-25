//
//  RecipeScreensTests.swift
//  ClearlistTests
//
//  The recipe and meal plan screens' logic (ClearList V2 Phase 6): pasted text (RecipeTextVectors.json), what a recipe
//  shows for other servings, a list item's quantity, the editor, the week, moving link ids, the four recipe calls
//  (android/docs/API_CONTRACT.md §16) with conflicts and private recipes, planning and shopping. No network:
//  `TreeServer` (TripTreeEngineTests) stands in.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func carbonara() -> RecipeDocument {
    var doc = RecipeDocument()
    doc.title = "Carbonara"
    doc.servings = 2
    for line in ["200 g spaghetti", "2 eggs", "a little pepper"] { doc.ingredients.append(.reading(line, id: doc.nextID("i"))) }
    doc.steps.append(RecipeDocument.Step(id: doc.nextID("s"), text: "Boil the pasta"))
    doc.dietary = [.init(text: "Contains egg", fromSource: true), .init(text: "No good for Sam", fromSource: false)]
    return doc
}

// MARK: - Pure

@MainActor @Suite struct RecipeScreenLogicTests {
    private struct Vectors: Decodable {
        struct Case: Decodable {
            let name: String, text: String, title: String
            let servings: Int?
            let ingredients: [String], steps: [String]
        }
        let cases: [Case]
    }

    @Test func pastedTextReadsAsTheVectorsSay() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("RecipeTextVectors.json")
        let vectors = try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
        #expect(!vectors.cases.isEmpty)
        for test in vectors.cases {
            let draft = RecipeTextDraft.read(test.text)
            #expect(draft.title == test.title, "\(test.name)")
            #expect(draft.servings == test.servings, "\(test.name)")
            #expect(draft.ingredients == test.ingredients, "\(test.name)")
            #expect(draft.steps == test.steps, "\(test.name)")
        }
    }

    @Test func servingsScaleWhatIsShownAndKeepUnclearAmounts() {
        let lines = carbonara().ingredients.map { RecipeLineText.line($0, servings: 2, wanted: 3) }
        #expect(lines[0] == .init(text: "300 g spaghetti", asWritten: "200 g spaghetti"))
        #expect(lines[1].text == "3 eggs")
        #expect(lines[2] == .init(text: "a little pepper"))
        #expect(RecipeLineText.line(carbonara().ingredients[0], servings: nil, wanted: 3).asWritten == nil)
        #expect(RecipeLineText.line(carbonara().ingredients[0], servings: 2, wanted: 2).text == "200 g spaghetti")
    }

    @Test func anAmountStandsApartOnlyWhereTheWordsBeginWithIt() {
        func columns(_ line: String, servings: Int? = 2, wanted: Int? = 2) -> [String?] {
            let read = RecipeLineText.columns(.reading(line, id: "i1"), servings: servings, wanted: wanted)
            return [read.amount, read.words]
        }
        #expect(columns("200 g spaghetti") == ["200 g", "spaghetti"])
        #expect(columns("200 g spaghetti", wanted: 4) == ["400 g", "spaghetti"])
        #expect(columns("2 lemons") == ["2", "lemons"])
        #expect(columns("a little pepper") == [nil, "a little pepper"])
        #expect(columns("salt") == [nil, "salt"])
    }

    @Test func timesReadShortAndLong() {
        #expect([5, 60, 90].map(RecipeLineText.time) == ["5 min", "1 h", "1 h 30"])
        var document = carbonara()
        #expect(RecipeLineText.time(document) == nil)
        (document.prepMinutes, document.cookMinutes) = (5, 20)
        #expect(RecipeLineText.time(document) == "25 min")
    }

    /// The same colour on every phone: Android has the same cases.
    @Test func aRecipesColourComesFromItsName() {
        #expect(["Tomato Pasta", "tomato pasta", "Green Curry", "Crème brûlée", ""].map(RecipeHue.hex)
            == ["#FF2D55", "#FF2D55", "#5856D6", "#FF9500", "#30B0C7"])
    }

    @Test func anItemThePlanAddedStaysItsOwnUntilSomeoneChangesIt() throws {
        let amount = try #require(RecipeDocument.amount("2..3"))
        let record = MealShoppingRecord(key: "k", name: "eggs", amount: amount, unit: nil, link: lower(UUID()))
        let given = MealQuantity.item(amount, unit: nil, pack: nil)
        #expect(given.quantity == 3 && given.unit == "each")
        let same = MealQuantity.shopping(id: "a", name: "eggs", quantity: 3, unit: "each", done: false, record: record)
        #expect(!same.userEdited && same.amount == amount)
        let edited = MealQuantity.shopping(id: "a", name: "eggs", quantity: 6, unit: "each", done: false, record: record)
        #expect(edited.userEdited && edited.amount?.text == "6")
        let typed = MealQuantity.shopping(id: "b", name: "milk", quantity: 1, unit: "each", done: false, record: nil)
        #expect(typed.userEdited && typed.amount == nil)
        #expect(MealQuantity.shopping(id: "c", name: "milk", quantity: 1.5, unit: "L", done: false, record: nil).unit == .l)
    }

    @Test func editingKeepsWhatWasNotChanged() throws {
        var base = carbonara()
        base.source = RecipeDocument.Source(url: "https://example.com/c", site: "example.com", typed: false)
        base.ingredients[0].section = "Pasta"
        var form = RecipeForm(base, tags: ["Italian"], notes: "Good")
        #expect(form.dietary == "No good for Sam" && form.tags == "Italian")
        #expect(form.document(over: base) == base)
        form.ingredients[1].text = "3 eggs"
        form.ingredients.append(.init(text: "50 g parmesan"))
        form.steps.append(.init(text: "Stir", minutes: "5", handsOn: true, equipment: "hob, Hob"))
        let new = try #require(form.document(over: base))
        #expect(new.ingredients.map(\.id) == ["i1", "i2", "i3", "i5"])
        #expect(new.ingredients[0].section == "Pasta" && new.ingredients[1].amount?.text == "3")
        #expect(new.steps[1].minutes == 5 && new.steps[1].equipment == ["hob"])
        #expect(new.dietary == base.dietary && new.source == base.source)
        form.servings = "none"
        #expect(form.problem != nil && form.document(over: base) == nil)
        form.servings = "4"
        form.title = "  "
        #expect(form.problem == "Add a title.")
    }

    @Test func searchFindsTitlesIngredientsAndTags() {
        func finds(_ query: String) -> Bool {
            RecipeSearch.matches(query, title: "Crème brûlée", ingredients: ["4 egg yolks"], tags: ["French"])
        }
        #expect(finds("creme") && finds("yolk") && finds("french egg") && !finds("french beef"))
    }

    @Test func theWeekStartsOnTheCalendarsDay() throws {
        let utc = try #require(TimeZone(identifier: "UTC"))
        let date = try #require(MealWeek.date("2026-12-23", timeZone: utc))
        #expect(MealWeek.days(containing: date, firstWeekday: 2, timeZone: utc).first == "2026-12-21")
        #expect(MealWeek.days(containing: date, firstWeekday: 1, timeZone: utc).first == "2026-12-20")
        #expect(MealWeek.days(containing: date, firstWeekday: 2, timeZone: utc).last == "2026-12-27")
    }

    @Test func aMovedLinkIsRewrittenInMealsAndShoppingOnly() throws {
        let old = UUID(), new = UUID()
        let meal = try #require(PlannedMeal(date: "2026-12-26", slot: .dinner, servings: 4, link: lower(old)).encoded())
        let moved = try #require(MealLinks.moved(meal: meal, [old: new]))
        #expect(PlannedMeal.decode(moved)?.link == lower(new) && PlannedMeal.decode(moved)?.servings == 4)
        #expect(MealLinks.moved(meal: meal, [UUID(): new]) == nil && MealLinks.moved(meal: nil, [old: new]) == nil)
        let record = try #require(MealShoppingRecord(key: "k", name: "eggs", amount: nil, unit: nil, link: lower(old)).encoded())
        #expect(MealShoppingRecord.decode(try #require(MealLinks.moved(shopping: record, [old: new])))?.link == lower(new))
    }
}

// MARK: - Server and storage

@MainActor
@Suite(.serialized) final class RecipeSharingTests {
    private let device: TreeDevice
    private nonisolated let scope: String
    private var server: TreeServer { device.server }
    private var context: ModelContext { device.context }
    private var store: ProjectLinkStore { device.engine.projectLinks }

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    private func plan(shared: Bool) -> ClearList {
        let list = ClearList(name: "Week", emoji: "🥘")
        list.layout = ProjectLayout.project
        list.projectType = ProjectType.mealPlan.rawValue
        list.backupAccountScope = scope
        if shared { share(list) }
        context.insert(list)
        return list
    }

    private func share(_ list: ClearList) {
        list.isSharedRemotely = true
        list.sharedAccountScope = scope
        list.shareRole = "owner"
        list.shareOwnerId = scope
    }

    private func planner(_ list: ClearList) -> MealPlanner { MealPlanner(plan: list, context: context, engine: device.engine) }

    private func body(_ path: String) -> [String: Any]? { server.writes.last { $0.path == path }?.body as? [String: Any] }

    @Test func savingReportsAConflictAndKeepsTheOldRevision() async throws {
        let recipe = try #require(RecipeLibrary.add(carbonara(), in: context))
        try await device.start()
        var reply: [String: Any] = ["status": "saved", "revision": 1]
        server.intercept = { _ in jsonReply(200, reply) }
        #expect(try await store.recipes.publish(recipe))
        #expect(recipe.sharedRevision == 1)
        #expect(body(RecipeWire.savePath)?["p_revision"] as? Int == 0)
        reply = ["status": "conflict", "revision": 3]
        #expect(try await !store.recipes.publish(recipe))
        #expect(recipe.sharedRevision == 1)
    }

    @Test func keepingMineSavesOverTheServersRevision() async throws {
        let recipe = try #require(RecipeLibrary.add(carbonara(), in: context))
        recipe.sharedRevision = 1
        try await device.start()
        var theirs = carbonara()
        theirs.title = "Theirs"
        server.intercept = { request in
            request.url!.path == RecipeWire.readPath
                ? jsonReply(200, ["recipeId": "", "revision": 3, "mine": true, "document": theirs.encoded()!, "dietaryWithheld": false])
                : jsonReply(200, ["status": "saved", "revision": 4])
        }
        try await store.recipes.resolve(recipe, keepMine: true)
        #expect(body(RecipeWire.savePath)?["p_revision"] as? Int == 3 && recipe.sharedRevision == 4 && recipe.name == "Carbonara")
        try await store.recipes.resolve(recipe, keepMine: false)
        #expect(recipe.name == "Theirs" && recipe.sharedRevision == 3)
    }

    @Test func aReadTakesTheDocumentAsJSONOrTextAndSaysWhenNotesAreWithheld() throws {
        let text = try #require(carbonara().encoded())
        let object = try JSONSerialization.jsonObject(with: Data(text.utf8))
        for document in [object, text as Any] {
            let data = try JSONSerialization.data(withJSONObject: ["revision": 2, "mine": false, "document": document, "dietaryWithheld": true])
            let read = try #require(RecipeWire.read(data))
            #expect(read.document?.title == "Carbonara" && read.dietaryWithheld && !read.mine)
        }
    }

    @Test func refusalsAreNamed() {
        func refusal(_ status: Int, _ code: String, _ hint: String? = nil) -> RecipeWire.Refusal {
            var body: [String: Any] = ["code": code]
            body["hint"] = hint
            return RecipeWire.refusal(status: status, data: jsonReply(status, body).0)
        }
        #expect(refusal(404, "PGRST202") == .unavailable)
        #expect(refusal(403, "42501", "target_unavailable") == .targetUnavailable)
        #expect(refusal(403, "42501", "rate_limited") == .rateLimited)
        #expect(refusal(403, "42501", "forbidden") == .forbidden)
        #expect(refusal(400, "23514", "too_many") == .tooMany)
    }

    @Test func aPersonalPlanLinksOnTheDeviceAndNamesTheMeal() async throws {
        let list = plan(shared: false)
        let recipe = try #require(RecipeLibrary.add(carbonara(), in: context))
        try await device.start()
        let made = try await planner(list).plan(recipe, date: "2026-12-26", slot: .dinner, servings: 4)
        #expect(!made.asks && made.item.name == "Carbonara")
        #expect(made.item.meal?.link == lower(made.link) && list.localProjectLinks.map(\.id) == [made.link])
        #expect(server.writes.isEmpty)
    }

    /// A shared plan's members see no name until the author shares.
    @Test func aSharedPlanKeepsARecipePrivateUntilItsAuthorSays() async throws {
        let list = plan(shared: true)
        let recipe = try #require(RecipeLibrary.add(carbonara(), in: context))
        try await device.start()
        let link = UUID()
        var share = "none"
        server.intercept = { request in
            switch request.url!.path {
            case RecipeWire.savePath: return jsonReply(200, ["status": "saved", "revision": 1])
            case ProjectWire.addPath: return jsonReply(200, ["linkId": lower(link), "added": true])
            case ProjectWire.linksPath:
                return jsonReply(200, ["canEdit": true, "links": [["id": lower(link), "role": "menu", "state": "open", "kind": "recipe",
                                                                 "targetId": lower(recipe.id), "name": "Carbonara"]]])
            case RecipeWire.linkedPath:
                return jsonReply(200, ["recipes": [["linkId": lower(link), "recipeId": lower(recipe.id), "name": "Carbonara",
                                                 "revision": 1, "mine": true, "share": share]]])
            case RecipeWire.sharePath:
                share = "recipe"
                return jsonReply(200, ["share": share])
            default: return nil
            }
        }
        let made = try await planner(list).plan(recipe, date: "2026-12-26", slot: .dinner, servings: nil)
        #expect(made.asks && made.item.name == MealPlanner.privateName && made.item.meal?.link == lower(link))
        #expect(list.localProjectLinks.isEmpty)
        let meal = try #require(planner(list).meals.first)
        #expect(planner(list).title(meal) == "Carbonara", "the author still sees its name")
        try await planner(list).share(.recipe, recipe: recipe, link: link)
        #expect(made.item.name == "Carbonara" && body(RecipeWire.sharePath)?["p_share"] as? String == "recipe")
    }

    @Test func someoneElsesPrivateRecipeHasNoName() async throws {
        let list = plan(shared: true)
        let item = ListItem(name: MealPlanner.privateName)
        item.setMeal(PlannedMeal(date: "2026-12-26", slot: .dinner, link: lower(UUID())))
        list.addItem(item)
        try await device.start()
        let meal = try #require(planner(list).meals.first)
        guard case .unavailable = planner(list).source(meal.meal) else { Issue.record("a private link leads nowhere"); return }
        #expect(planner(list).title(meal) == "Private recipe")
    }

    /// §16.1: once shared, the links get new ids, and the meals and what was put on the shopping list follow.
    @Test func sharingAPlanMovesItsMealsToTheNewLinkIDs() async throws {
        let list = plan(shared: false)
        let shopping = ClearList(name: "Shop", emoji: "🛒")
        shopping.backupAccountScope = scope
        context.insert(shopping)
        let recipe = try #require(RecipeLibrary.add(carbonara(), in: context))
        try await device.start()
        let made = try await planner(list).plan(recipe, date: "2026-12-26", slot: .dinner, servings: 4)
        let shoppingLink = try await store.link(shoppingList: shopping, to: list)
        let item = ListItem(name: "eggs")
        item.setMealShopping(MealShoppingRecord(key: "k", name: "eggs", amount: nil, unit: nil, link: lower(shoppingLink)))
        shopping.addItem(item)

        let newRecipe = UUID(), newShopping = UUID()
        server.intercept = { request in
            switch request.url!.path {
            case RecipeWire.savePath: return jsonReply(200, ["status": "saved", "revision": 1])
            case ProjectWire.addPath:
                let isRecipe = String(decoding: request.httpBody ?? Data(), as: UTF8.self).contains("p_recipe")
                return jsonReply(200, ["linkId": lower(isRecipe ? newRecipe : newShopping)])
            case ProjectWire.linksPath: return jsonReply(200, ["canEdit": true, "links": []])
            default: return nil
            }
        }
        share(list)
        await store.uploadPending(list)

        #expect(list.localProjectLinks.isEmpty && recipe.sharedRevision == 1)
        #expect(made.item.meal?.link == lower(newRecipe))
        #expect(item.mealShopping?.link == lower(newShopping))
    }

    /// Stop Sharing keeps the recipe links this person can open under their own ids; not someone else's recipe.
    @Test func stoppingSharingKeepsTheRecipeLinksUnderTheirIDs() async throws {
        let list = plan(shared: true)
        try await device.start()
        let mine = UUID(), mineRecipe = UUID(), theirs = UUID()
        server.intercept = { request in
            switch request.url!.path {
            case ProjectWire.linksPath:
                return jsonReply(200, ["canEdit": true, "links": [mine, theirs].map { link in
                    ["id": lower(link), "role": "menu", "state": "open", "kind": "recipe",
                     "targetId": lower(link == mine ? mineRecipe : UUID()), "name": "Pie"] }])
            case RecipeWire.linkedPath:
                return jsonReply(200, ["recipes": [["linkId": lower(theirs), "recipeId": lower(UUID()), "name": "Pie",
                                                 "revision": 1, "mine": false]]])
            default: return nil
            }
        }
        await store.recipes.refresh(list.id)
        #expect(await store.readBeforeUnsharing(list))
        store.keepOnDevice(list)
        #expect(list.localProjectLinks == [LocalProjectLink(id: mine, role: .menu, kind: .recipe, target: mineRecipe)])
    }

    @Test func theShoppingListIsASuggestionAndKeepsAPersonsOwnItems() throws {
        let container = try inMemory(ClearList.self, ListItem.self, CustomEmojiMapping.self)
        let context = ModelContext(container)
        let shopping = ClearList(name: "Shop", emoji: "🛒")
        context.insert(shopping)
        let own = ListItem(name: "eggs", quantity: 12)
        shopping.addItem(own)
        let link = UUID()
        let meals = [MealShopping.Meal(id: "m", date: "2026-12-26", slot: .dinner, document: carbonara(), servings: 4)]
        let lists = MealShoppingList(context: context, engine: device.engine)
        let first = try #require(lists.proposal(meals, on: shopping, link: link))
        #expect(shopping.items.count == 1, "nothing is written by proposing")
        #expect(first.entries.first { $0.name == "eggs" }?.kind == .keepEdited)
        lists.apply(first.entries, to: shopping, link: link)
        #expect(shopping.items.count == 3 && own.quantity == 12)
        let pasta = try #require(shopping.items.first { $0.name == "spaghetti" })
        #expect(pasta.quantity == 400 && pasta.unit == "g" && pasta.mealShopping?.link == lower(link))

        let again = try #require(lists.proposal(meals, on: shopping, link: link))
        #expect(again.entries.allSatisfy { $0.kind == .onList || $0.kind == .keepEdited })
        let fewer = try #require(lists.proposal([MealShopping.Meal(id: "m", date: "2026-12-26", slot: .dinner,
                                                                   document: carbonara(), servings: 2)], on: shopping, link: link))
        #expect(fewer.entries.first { $0.name == "spaghetti" }?.kind == .change)
    }
}
