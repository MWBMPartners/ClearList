//
//  ViewsRecipePage.swift
//  Clearlist
//
//  A recipe (ClearList V2 Phase 6, BRIEF §2.7): the person's own, from their library, or someone's shared on a plan, to
//  read only. Servings scale what is shown and nothing stored; an amount that can't be read keeps its own words. Dietary
//  and allergen information is only what the source or the author said, and its absence is "unknown", never "safe".
//  Words are OWNER REVIEW.
//
//  Identifiers: `recipe-page`, `recipe-title`, `recipe-servings`, `recipe-ingredient-<n>`, `recipe-add-ingredients`,
//  `recipe-edit`, `recipe-favourite`, `recipe-more`, `recipe-add-to-plan`, `recipe-cook-set-time`, `recipe-delete`,
//  `recipe-start-cooking`, `recipe-dietary`, `recipe-source`, `recipe-conflict-mine`, `recipe-conflict-theirs`,
//  `recipe-show-picture`.
//

import SwiftData
import SwiftUI

/// A recipe's picture. Loading it tells whoever hosts it who opened the recipe and when, so someone else's waits for a tap.
@MainActor @Observable final class RecipePicture {
    enum State { case waiting, loading, shown(CGImage), failed }

    private(set) var state = State.waiting
    let url: String
    let ownRecipe: Bool
    private let fetch: @Sendable (String) async -> CGImage?

    init(url: String, ownRecipe: Bool, fetch: @escaping @Sendable (String) async -> CGImage? = { await LinkImageLoader.image(for: $0) }) {
        (self.url, self.ownRecipe, self.fetch) = (url, ownRecipe, fetch)
    }

    func appeared() async { if ownRecipe { await load() } }

    func load() async {
        guard case .waiting = state else { return }
        state = .loading
        state = await fetch(url).map(State.shown) ?? .failed
    }
}

struct RecipePictureView: View {
    @State private var picture: RecipePicture
    private let height: CGFloat
    /// Square, beside a title. One that can't be loaded leaves nothing there.
    private let isSmall: Bool

    init(url: String, ownRecipe: Bool, height: CGFloat = 180, isSmall: Bool = false) {
        _picture = State(initialValue: RecipePicture(url: url, ownRecipe: ownRecipe))
        (self.height, self.isSmall) = (height, isSmall)
    }

    var body: some View {
        let theme = Theme.current
        Group {
            switch picture.state {
            case .shown(let image):
                theme.field
                    .overlay { Image(decorative: image, scale: 1).resizable().scaledToFill() }
                    .frame(width: isSmall ? height : nil, height: height)
                    .clipShape(RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous))
                    .accessibilityHidden(true)
            case .waiting where !picture.ownRecipe:
                // OWNER REVIEW
                Button { Task { await picture.load() } } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Label("Show Picture", systemImage: "photo")
                        if let host = ItemFacts.host(picture.url) {
                            Text("Loads from \(host)").appFont(size: 13).foregroundStyle(theme.textSecondary)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .foregroundStyle(theme.accent)
                .accessibilityIdentifier("recipe-show-picture")
            case .failed where isSmall:
                EmptyView()
            case .failed:
                // OWNER REVIEW
                Text("The picture couldn't be loaded.").appFont(size: 13).foregroundStyle(theme.textSecondary)
            default:
                theme.field
                    .frame(width: isSmall ? height : nil, height: height)
                    .clipShape(RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous))
                    .accessibilityHidden(true)
            }
        }
        .task { await picture.appeared() }
    }
}

struct RecipePage: View {
    enum Subject {
        case mine(Recipe)
        /// Someone's recipe on a shared plan.
        case shared(recipeID: UUID, name: String)
    }

    let subject: Subject
    /// The meal's servings, when opened from a plan.
    var initialServings: Int? = nil

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared

    @State private var wanted: Int?
    @State private var read: RecipeWire.Read?
    @State private var errorText: String?
    @State private var conflict = false
    @State private var showEdit = false
    @State private var showAdd = false
    @State private var showPlan = false
    @State private var confirmDelete = false
    @State private var cooking: CookingRequest?
    @State private var estimate: Kitchen.Estimate?
    @State private var reuse: [Kitchen.Reuse] = []
    @State private var reused: Recipe?
    @ScaledMetric private var amountWidth = 76.0
    @Environment(\.dynamicTypeSize) private var typeSize

    private var store: RecipeShareStore { engine.projectLinks.recipes }

    private var recipe: Recipe? {
        guard case .mine(let recipe) = subject, !recipe.isDeleted, recipe.modelContext != nil else { return nil }
        return recipe
    }

    private var document: RecipeDocument? { recipe?.document ?? read?.document }

    private var title: String {
        if let recipe { return recipe.name }
        if case .shared(_, let name) = subject { return read?.document?.title ?? name }
        return "Recipe"
    }

    var body: some View {
        let theme = Theme.current
        Group {
            if case .mine = subject, recipe == nil {
                ContentUnavailableView("Recipe Not Available", systemImage: "book.closed", description: Text("It was deleted."))
            } else if let document {
                content(document, theme)
            } else if let errorText {
                ContentUnavailableView("Recipe Not Available", systemImage: "book.closed", description: Text(errorText))
            } else if recipe != nil {
                ContentUnavailableView("Recipe Too Large", systemImage: "book.closed",
                                       description: Text("This recipe is too long to open here."))
            } else {
                ProgressView().accessibilityLabel("Opening the recipe").frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .styledCanvas()
        .navigationTitle(title)
        .toolbar(removing: .title)
        .inlineTitle()
        .toolbar { toolbar(theme) }
        .environment(\.pageHex, RecipeHue.hex(title))
        .cookingCover($cooking)
        .task { await load() }
        .task(id: document) { readKitchen() }
        .insideList(item: $reused) { RecipePage(subject: .mine($0)) }
    }

    private func readKitchen() {
        guard let document else { return }
        let facts = KitchenFacts(context: modelContext)
        let names = document.ingredients.filter { !$0.optional }.map(\.name)
        estimate = facts.estimate(names)
        let candidates = KitchenFacts.savedDishes(in: modelContext, planned: KitchenFacts.plannedRecipes(in: modelContext))
        reuse = facts.reuse(document.ingredients.map(\.name), candidates: candidates,
                            excluding: recipe.map { [$0.id.uuidString.lowercased()] } ?? [])
    }

    private func load() async {
        if wanted == nil { wanted = initialServings }
        switch subject {
        case .shared(let id, _):
            do {
                let result = try await store.read(id)
                read = result
                if result.document == nil { errorText = "Its author hasn't added the details." }
            } catch { errorText = error.localizedDescription }
        case .mine:
            await publish()
        }
    }

    /// A recipe on a shared plan is kept up to date there.
    private func publish() async {
        guard let recipe, recipe.sharedRevision != nil, SupabaseManager.shared.isAuthenticated else { return }
        do {
            conflict = try await !store.publish(recipe)
            try? modelContext.save()
        } catch {
            // Offline: it goes the next time the recipe is opened or saved.
        }
    }

    // MARK: Content

    private func content(_ document: RecipeDocument, _ theme: Theme) -> some View {
        let servings = wanted ?? document.servings
        return PageScroll {
            if let errorText { PageNote(errorText, isWarning: true) }
            if conflict { conflictCard(theme) }
            header(document)
            ingredients(document, servings, theme)
            method(document, theme)
            if let notes = recipe?.notes, !notes.isEmpty {
                PageSection("Your notes") { words(notes, theme) }
            }
            dietary(document, theme)
            KitchenReuseSection(reuse: reuse) { id in
                reused = UUID(uuidString: id).flatMap { Recipe.find($0, in: modelContext) }
            }
            smallPrint(document, theme)
        }
        .accessibilityIdentifier("recipe-page")
        .pageFoot(isShown: !document.steps.isEmpty) {
            PageButton(title: CookingText.start, isPrimary: true) { cooking = request(document) }
                .accessibilityIdentifier("recipe-start-cooking")
        }
        .sheet(isPresented: $showEdit) {
            if let recipe { RecipeEditorSheet(recipe: recipe, base: document) { _ in Task { await publish() } } }
        }
        .sheet(isPresented: $showAdd) {
            ShoppingSheet(document: document, recipeName: title, servings: servings)
        }
        .sheet(isPresented: $showPlan) {
            if let recipe { AddMealSheet(recipe: recipe, servings: servings) }
        }
        .confirmationDialog("Delete \u{201C}\(title)\u{201D}?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete Recipe", role: .destructive) { delete() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Meals that use it keep their names.")
        }
    }

    private func request(_ document: RecipeDocument, atSetTime: Bool = false) -> CookingRequest {
        CookingRequest(dishes: [CookingDish(document: document, servings: wanted)], atSetTime: atSetTime)
    }

    private func words(_ text: String, _ theme: Theme) -> some View {
        Text(text).appFont(size: 15).foregroundStyle(theme.text)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
    }

    @ToolbarContentBuilder
    private func toolbar(_ theme: Theme) -> some ToolbarContent {
        if let recipe {
            let tint = PageColors(RecipeHue.hex(title)).accent
            ToolbarItem(placement: .primaryAction) {
                Button { showEdit = true } label: { BarIcon("Edit Recipe", systemImage: "pencil") }
                    .tint(tint)
                    .disabled(document?.isReadOnly ?? true)
                    .accessibilityLabel("Edit Recipe")
                    .accessibilityIdentifier("recipe-edit")
            }
            ToolbarItem(placement: .primaryAction) {
                Button {
                    recipe.isFavourite.toggle()
                    try? modelContext.save()
                } label: { BarIcon("Favourite", systemImage: recipe.isFavourite ? "heart.fill" : "heart") }
                .tint(tint)
                .accessibilityLabel("Favourite")
                .accessibilityAddTraits(recipe.isFavourite ? .isSelected : [])
                .accessibilityIdentifier("recipe-favourite")
            }
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button { showPlan = true } label: { Label("Add to Meal Plan…", systemImage: "calendar.badge.plus") }
                        .accessibilityIdentifier("recipe-add-to-plan")
                    if let document, !document.steps.isEmpty {
                        Button { cooking = request(document, atSetTime: true) } label: { Label("Cook for a Set Time…", systemImage: "clock") }
                            .accessibilityIdentifier("recipe-cook-set-time")
                    }
                    Button(role: .destructive) { confirmDelete = true } label: { Label("Delete Recipe…", systemImage: "trash") }
                        .accessibilityIdentifier("recipe-delete")
                } label: { BarIcon("More options", systemImage: "ellipsis") }
                .tint(tint)
                .accessibilityLabel("More options")
                .accessibilityIdentifier("recipe-more")
            }
        }
    }

    private func conflictCard(_ theme: Theme) -> some View {
        PageCard {
            words("This recipe changed on another device. Which should people on your plans see?", theme)
            PageAction("Keep This One", symbol: "iphone") { resolve(keepMine: true) }.accessibilityIdentifier("recipe-conflict-mine")
            PageAction("Use the Other One", symbol: "arrow.triangle.2.circlepath") { resolve(keepMine: false) }
                .accessibilityIdentifier("recipe-conflict-theirs")
        }
    }

    private func resolve(keepMine: Bool) {
        guard let recipe else { return }
        errorText = nil
        Task {
            do {
                try await store.resolve(recipe, keepMine: keepMine)
                try? modelContext.save()
                conflict = false
            } catch { errorText = error.localizedDescription }
        }
    }

    private func delete() {
        guard let recipe else { return }
        errorText = nil
        Task {
            do {
                try await store.deleteShared(recipe)
                modelContext.delete(recipe)
                try? modelContext.save()
                dismiss()
            } catch {
                errorText = "Not deleted. It's shared on a plan, so ClearList needs a connection to take it off. \(error.localizedDescription)"
            }
        }
    }

    /// The link to where a recipe came from, named by the address's own host: never by the name its author gave the site.
    /// Nil, and no link, for an address that hides where it goes.
    static func sourceLink(_ source: RecipeDocument.Source) -> (url: URL, host: String)? {
        guard let address = source.url, let host = ItemFacts.host(address), let url = URL(string: address) else { return nil }
        return (url, host)
    }

    /// A step's timer: the recipe's time, else the first its words give.
    static func timer(_ step: RecipeDocument.Step) -> Int? { step.minutes ?? CookPayload.timers(step.text).first }

    private var picture: (url: String, isMine: Bool)? {
        guard let image = document?.imageURL, URL(string: image)?.scheme == "https" else { return nil }
        return (image, recipe != nil || read?.mine == true)
    }

    private func header(_ document: RecipeDocument) -> some View {
        let timers = document.steps.compactMap(Self.timer).count
        let detail = [RecipeLineText.time(document)] + (recipe?.tags ?? []) + [timers == 0 ? nil : timers == 1 ? "1 timer ready" : "\(timers) timers ready"]
        return PageTitle(title: title, detail: detail.compactMap { $0 }.joined(separator: " · ")) {
            if let picture, picture.isMine { RecipePictureView(url: picture.url, ownRecipe: true, height: 72, isSmall: true).id(picture.url) }
        }
        .accessibilityIdentifier("recipe-title")
    }

    /// The heading above the first of a group of lines ("For the sauce").
    @ViewBuilder private func group(_ name: String?, after previous: String?, _ theme: Theme) -> some View {
        if let name, name != previous {
            Text(name).appFont(size: 13, weight: .semibold).foregroundStyle(theme.textSecondary).accessibilityAddTraits(.isHeader)
        }
    }

    private func ingredients(_ document: RecipeDocument, _ servings: Int?, _ theme: Theme) -> some View {
        let isScaled = servings != document.servings
        let hasAmounts = document.ingredients.contains { RecipeLineText.columns($0, servings: document.servings, wanted: servings).amount != nil }
        return PageSection(title: "Ingredients",
                           note: isScaled ? document.servings.map { "Scaled from \($0). Cooking times and tin sizes don't change." } : nil) {
            if document.servings != nil, let servings {
                PageStepper(text: "Serves \(servings)", identifier: "recipe-servings",
                            value: Binding(get: { servings }, set: { wanted = $0 }), range: 1...Int(RecipeMath.maxServings))
            } else {
                Text(document.servingsText.map { "Makes \($0)" } ?? "Servings not stated").appFont(size: 13).foregroundStyle(theme.textSecondary)
            }
        } content: {
            if document.ingredients.isEmpty { PageNote("No ingredients listed").frame(minHeight: 44) }
            ForEach(Array(document.ingredients.enumerated()), id: \.element.id) { index, ingredient in
                VStack(alignment: .leading, spacing: 4) {
                    group(ingredient.section, after: index == 0 ? nil : document.ingredients[index - 1].section, theme)
                    line(ingredient, document, servings, hasAmounts: hasAmounts, theme)
                        .accessibilityIdentifier("recipe-ingredient-\(index + 1)")
                }
                .padding(.vertical, 10)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            }
            if recipe != nil, !document.ingredients.isEmpty {
                PageAction("Add to Grocery List", symbol: "cart") { showAdd = true }.accessibilityIdentifier("recipe-add-ingredients")
            }
        }
    }

    private func line(_ ingredient: RecipeDocument.Ingredient, _ document: RecipeDocument, _ servings: Int?, hasAmounts: Bool,
                      _ theme: Theme) -> some View {
        let columns = RecipeLineText.columns(ingredient, servings: document.servings, wanted: servings)
        let unclear = servings != document.servings && ingredient.amount == nil ? "Amount unclear, so not scaled" : nil
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 12))
        return layout {
            if hasAmounts, columns.amount != nil || !typeSize.isAccessibilitySize {
                Text(columns.amount ?? "").appNumberFont(size: theme.bodySize)
                    .foregroundStyle(PageColors(RecipeHue.hex(title)).accent)
                    .frame(width: typeSize.isAccessibilitySize ? nil : amountWidth, alignment: .leading)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(columns.words).appFont(size: theme.bodySize).foregroundStyle(theme.text)
                if let unclear { Text(unclear).appFont(size: theme.noteSize).foregroundStyle(theme.textSecondary) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(RecipeLineText.line(ingredient, servings: document.servings, wanted: servings).text)
        .accessibilityValue(unclear ?? "")
    }

    private func method(_ document: RecipeDocument, _ theme: Theme) -> some View {
        PageSection("Method") {
            if document.steps.isEmpty { PageNote("No method listed").frame(minHeight: 44) }
            ForEach(Array(document.steps.enumerated()), id: \.element.id) { index, step in
                VStack(alignment: .leading, spacing: 4) {
                    group(step.section, after: index == 0 ? nil : document.steps[index - 1].section, theme)
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Text("\(index + 1)").appNumberFont(size: theme.bodySize, weight: .semibold)
                            .foregroundStyle(PageColors(RecipeHue.hex(title)).accent)
                            .frame(minWidth: 20, alignment: .leading)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(step.text).appFont(size: theme.bodySize).foregroundStyle(theme.text)
                            if !step.equipment.isEmpty {
                                Text(step.equipment.joined(separator: ", ")).appFont(size: theme.noteSize).foregroundStyle(theme.textSecondary)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        if let minutes = Self.timer(step) { PageTag(RecipeLineText.time(minutes)) }
                    }
                }
                .padding(.vertical, 11)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .accessibilityElement(children: .combine)
            }
        }
    }

    /// What was stated about diet. Nothing stated is said in the small print: it is unknown, never safe.
    @ViewBuilder private func dietary(_ document: RecipeDocument, _ theme: Theme) -> some View {
        if !document.dietary.isEmpty || read?.dietaryWithheld == true {
            PageSection("Dietary and allergens", note: "ClearList doesn't check for allergens. Check the labels yourself.") {
                ForEach(Array(document.dietary.enumerated()), id: \.offset) { _, note in
                    let who = note.fromSource ? "The recipe says" : recipe != nil ? "Your note" : "The author's note"
                    words("\(who): \(note.text)", theme)
                }
                if read?.dietaryWithheld == true { words("Its author has notes they haven't shared.", theme) }
            }
            .accessibilityIdentifier("recipe-dietary")
        }
    }

    private func smallPrint(_ document: RecipeDocument, _ theme: Theme) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if let picture, !picture.isMine { RecipePictureView(url: picture.url, ownRecipe: false).id(picture.url) }
            KitchenEstimateLine(estimate: estimate)
            if document.dietary.isEmpty, read?.dietaryWithheld != true {
                PageNote("Allergens not stated. Check the labels yourself.").accessibilityIdentifier("recipe-dietary")
            }
            if let prep = document.prepMinutes, let cook = document.cookMinutes {
                PageNote("\(RecipeLineText.time(prep)) to prepare, \(RecipeLineText.time(cook)) to cook")
            }
            let by = [document.source.author, document.source.publisher].compactMap { $0 }
            if !by.isEmpty { PageNote("By \(by.joined(separator: ", "))") }
            if let link = Self.sourceLink(document.source) {
                Link(destination: link.url) {
                    Label(link.host, systemImage: "link").appFont(size: 15).frame(minHeight: 44).contentShape(Rectangle())
                }
                .foregroundStyle(PageColors(RecipeHue.hex(title)).accent)
                .accessibilityLabel("Original recipe on \(link.host)")
                .accessibilityIdentifier("recipe-source")
            }
        }
    }
}
