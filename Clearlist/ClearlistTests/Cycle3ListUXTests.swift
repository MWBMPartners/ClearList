import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct Cycle3ListUXTests {

    private func makeContext() throws -> (ModelContainer, ModelContext) {
        let container = try ModelContainer(for: ClearList.self, CustomEmojiMapping.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return (container, container.mainContext)
    }

    private func makeTemplate(in context: ModelContext) -> ClearList {
        let template = ClearList(name: "Weekly Basics", emoji: "🧺", listType: .grocery)
        template.isTemplate = true
        context.insert(template)
        for (index, name) in ["Milk", "Eggs"].enumerated() {
            let item = ListItem(name: name, isChecked: index == 0, sortOrder: index)
            item.list = template
            context.insert(item)
        }
        return template
    }

    // MARK: Start from template

    @Test func promptStartsWithTheTemplateNameAndUsesTheTypedOne() throws {
        let (container, context) = try makeContext()
        let template = makeTemplate(in: context)
        var request = TemplateStartRequest(template)
        #expect(request.name == "Weekly Basics" && request.templateName == "Weekly Basics")

        request.name = "  Saturday Shop \n"
        let started = try #require(request.start(in: context))
        #expect(started.name == "Saturday Shop")
        #expect(!started.isTemplate && started.listType == .grocery)
        #expect(started.items.map(\.name).sorted() == ["Eggs", "Milk"])
        #expect(started.items.allSatisfy { !$0.isChecked })
        // The template itself is untouched.
        #expect(template.isTemplate && template.items.count == 2)
        _ = container
    }

    @Test func blankNameKeepsTheTemplateName() throws {
        let (container, context) = try makeContext()
        var request = TemplateStartRequest(makeTemplate(in: context))
        request.name = "   "
        #expect(request.start(in: context)?.name == "Weekly Basics")
        _ = container
    }

    @Test func templateDeletedWhilePromptIsUpStartsNothing() throws {
        let (container, context) = try makeContext()
        let request = TemplateStartRequest(makeTemplate(in: context))
        try context.save()
        context.delete(request.template)
        try context.save()

        #expect(request.start(in: context) == nil)
        #expect(request.templateName == "Weekly Basics")
        let lists = try context.fetch(FetchDescriptor<ClearList>())
        #expect(lists.isEmpty)
        _ = container
    }

    // MARK: Opening the new list

    @Test func justStartedListCanBeOpenedBeforeItIsSaved() throws {
        let (container, context) = try makeContext()
        let template = makeTemplate(in: context)
        try context.save()
        let started = try #require(TemplateStartRequest(template).start(in: context))
        #expect(context.hasChanges)

        #expect(HomeView.requestedList(started.id.uuidString, in: context) === started)
        _ = container
    }

    @Test func openRequestIgnoresArchivedUnknownAndMalformedIDs() throws {
        let (container, context) = try makeContext()
        let archived = ClearList(name: "Old")
        archived.isArchived = true
        context.insert(archived)
        try context.save()

        #expect(HomeView.requestedList(archived.id.uuidString, in: context) == nil)
        #expect(HomeView.requestedList(UUID().uuidString, in: context) == nil)
        #expect(HomeView.requestedList("", in: context) == nil)
        #expect(HomeView.requestedList("not-a-uuid", in: context) == nil)
        _ = container
    }

    // MARK: Recipe ingredient emoji and aisle

    private func ingredient(_ name: String, normalized: String, emoji: String?, aisle: String) -> SharedRecipeIngredient {
        SharedRecipeIngredient(id: UUID().uuidString, name: name, normalizedName: normalized, emoji: emoji,
                               quantity: nil, unit: nil, groceryCategory: aisle, isOptional: false, sortOrder: 0)
    }

    @Test func onlyTheSavedEmojiIsUsedNeverTheRecipes() throws {
        let (container, context) = try makeContext()
        CustomEmojiService.saveMapping(itemName: "Red Onions", emoji: "🟣", in: context)

        let style = ContentView.itemStyle(
            for: ingredient("Red Onions", normalized: "onion", emoji: "🧅", aisle: "produce"), in: context)
        #expect(style.emoji == "🟣" && style.category == .produce)

        let unsaved = ContentView.itemStyle(
            for: ingredient("Shallots", normalized: "shallot", emoji: "🧄", aisle: "produce"), in: context)
        #expect(unsaved.emoji.isEmpty)
        _ = container
    }

    @Test func missingOrUnknownRecipeAislesComeFromTheCatalog() throws {
        let (container, context) = try makeContext()

        // Unknown aisle: the catalog's, matched on the normalised name. No emoji is picked.
        let catalog = ContentView.itemStyle(
            for: ingredient("2 large ripe bananas", normalized: "banana", emoji: nil, aisle: "fruit & veg"), in: context)
        #expect(catalog.emoji.isEmpty && catalog.category == .produce)

        // A known aisle from the recipe wins over the catalog's.
        let recipeAisle = ContentView.itemStyle(
            for: ingredient("Oat milk", normalized: "milk", emoji: nil, aisle: "beverages"), in: context)
        #expect(recipeAisle.emoji.isEmpty && recipeAisle.category == .beverages)

        // Nothing known at all.
        let unknown = ContentView.itemStyle(
            for: ingredient("Zzz", normalized: "zzz", emoji: nil, aisle: ""), in: context)
        #expect(unknown.emoji.isEmpty && unknown.category == .other)
        _ = container
    }
}
