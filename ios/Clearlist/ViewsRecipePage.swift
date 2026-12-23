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
//  `recipe-add-to-plan`, `recipe-favourite`, `recipe-more`, `recipe-edit`, `recipe-delete`, `recipe-dietary`,
//  `recipe-conflict-mine`, `recipe-conflict-theirs`, `recipe-show-picture`.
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

    init(url: String, ownRecipe: Bool, height: CGFloat = 180) {
        _picture = State(initialValue: RecipePicture(url: url, ownRecipe: ownRecipe))
        self.height = height
    }

    var body: some View {
        let theme = Theme.current
        Group {
            switch picture.state {
            case .shown(let image):
                theme.field
                    .overlay { Image(decorative: image, scale: 1).resizable().scaledToFill() }
                    .frame(height: height)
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
            case .failed:
                // OWNER REVIEW
                Text("The picture couldn't be loaded.").appFont(size: 13).foregroundStyle(theme.textSecondary)
            default:
                theme.field
                    .frame(height: height)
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
        .navigationTitle("Recipe")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar { toolbar(theme) }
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
        return List {
            if let errorText {
                Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
            }
            if conflict { conflictSection(theme) }
            headerSection(document, theme)
            servingsSection(document, servings, theme)
            if recipe != nil {
                Section {
                    Button { showAdd = true } label: { Label("Add Ingredients to a List", systemImage: "cart.badge.plus") }
                        .frame(minHeight: 44)
                        .disabled(document.ingredients.isEmpty)
                        .accessibilityIdentifier("recipe-add-ingredients")
                    Button { showPlan = true } label: { Label("Add to Meal Plan", systemImage: "calendar.badge.plus") }
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("recipe-add-to-plan")
                }
                .foregroundStyle(theme.accent)
                .styledRow()
            }
            cookingSection(document)
            ingredientSection(document, servings, theme)
            stepSection(document, theme)
            KitchenEstimateSection(estimate: estimate)
            KitchenReuseSection(reuse: reuse) { id in
                reused = UUID(uuidString: id).flatMap { Recipe.find($0, in: modelContext) }
            }
            if let recipe, !recipe.tags.isEmpty || !(recipe.notes ?? "").isEmpty {
                Section {
                    if !recipe.tags.isEmpty { Text(recipe.tags.joined(separator: " · ")).appFont(size: 15) }
                    if let notes = recipe.notes, !notes.isEmpty { Text(notes).appFont(size: 15) }
                } header: {
                    StyleSectionTitle(title: "Your tags and notes")
                }
                .styledRow()
            }
            dietarySection(document, theme)
        }
        .styledList()
        .frame(maxWidth: 720)
        .frame(maxWidth: .infinity)
        .accessibilityIdentifier("recipe-page")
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

    /// A recipe with no steps has nothing to follow.
    @ViewBuilder private func cookingSection(_ document: RecipeDocument) -> some View {
        if !document.steps.isEmpty {
            Section {
                Button { cooking = CookingRequest(dishes: [CookingDish(document: document, servings: wanted)]) } label: {
                    Label(CookingText.start, systemImage: "frying.pan")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .foregroundStyle(Theme.current.accent)
                .accessibilityIdentifier("recipe-start-cooking")
            }
            .styledRow()
        }
    }

    @ToolbarContentBuilder
    private func toolbar(_ theme: Theme) -> some ToolbarContent {
        if let recipe {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    recipe.isFavourite.toggle()
                    try? modelContext.save()
                } label: {
                    Image(systemName: recipe.isFavourite ? "heart.fill" : "heart").frame(minWidth: 44, minHeight: 44)
                }
                .tint(theme.accent)
                .accessibilityLabel("Favourite")
                .accessibilityAddTraits(recipe.isFavourite ? .isSelected : [])
                .accessibilityIdentifier("recipe-favourite")
            }
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button { showEdit = true } label: { Label("Edit Recipe…", systemImage: "pencil") }
                        .disabled(document?.isReadOnly ?? true)
                        .accessibilityIdentifier("recipe-edit")
                    Button(role: .destructive) { confirmDelete = true } label: { Label("Delete Recipe…", systemImage: "trash") }
                        .accessibilityIdentifier("recipe-delete")
                } label: {
                    Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44)
                }
                .tint(theme.accent)
                .accessibilityLabel("More options")
                .accessibilityIdentifier("recipe-more")
            }
        }
    }

    private func conflictSection(_ theme: Theme) -> some View {
        Section {
            Text("This recipe changed on another device. Which should people on your plans see?")
                .appFont(size: 15).foregroundStyle(theme.text)
            Button("Keep This One") { resolve(keepMine: true) }
                .frame(minHeight: 44).accessibilityIdentifier("recipe-conflict-mine")
            Button("Use the Other One") { resolve(keepMine: false) }
                .frame(minHeight: 44).accessibilityIdentifier("recipe-conflict-theirs")
        }
        .foregroundStyle(theme.accent)
        .styledRow()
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

    private func headerSection(_ document: RecipeDocument, _ theme: Theme) -> some View {
        Section {
            if let image = document.imageURL, URL(string: image)?.scheme == "https" {
                RecipePictureView(url: image, ownRecipe: recipe != nil || read?.mine == true).id(image)
            }
            Text(title).appFont(size: 24, weight: .bold).foregroundStyle(theme.text)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("recipe-title")
            let by = [document.source.author, document.source.publisher].compactMap { $0 }
            if !by.isEmpty { Text("By \(by.joined(separator: ", "))").appFont(size: 14).foregroundStyle(theme.textSecondary) }
            if let link = Self.sourceLink(document.source) {
                Link(destination: link.url) { Label(link.host, systemImage: "link") }
                    .foregroundStyle(theme.accent)
                    .frame(minHeight: 44)
                    .accessibilityLabel("Original recipe on \(link.host)")
                    .accessibilityIdentifier("recipe-source")
            }
        }
        .styledRow()
    }

    private func servingsSection(_ document: RecipeDocument, _ servings: Int?, _ theme: Theme) -> some View {
        Section {
            if let base = document.servings, let servings {
                Stepper(value: Binding(get: { servings }, set: { wanted = $0 }), in: 1...Int(RecipeMath.maxServings)) {
                    Text("Servings: \(servings)").appFont(size: 17)
                }
                .styledStepper()
                .frame(minHeight: 44)
                .accessibilityIdentifier("recipe-servings")
                if servings != base {
                    Text("Scaled from \(base). Cooking times and tin sizes don't change.")
                        .appFont(size: 13).foregroundStyle(theme.textSecondary)
                }
            } else {
                Text(document.servingsText.map { "Makes: \($0)" } ?? "Servings not stated")
                    .appFont(size: 15).foregroundStyle(theme.textSecondary).frame(minHeight: 44)
            }
            if let time = document.prepMinutes.map(RecipeReading.timeText) ?? document.prepText {
                LabeledContent("Preparation", value: time).appFont(size: 15)
            }
            if let time = document.cookMinutes.map(RecipeReading.timeText) ?? document.cookText {
                LabeledContent("Cooking", value: time).appFont(size: 15)
            }
        }
        .styledRow()
    }

    private func ingredientSection(_ document: RecipeDocument, _ servings: Int?, _ theme: Theme) -> some View {
        Section {
            if document.ingredients.isEmpty {
                Text("No ingredients listed").foregroundStyle(theme.textSecondary).frame(minHeight: 44)
            }
            ForEach(Array(document.ingredients.enumerated()), id: \.element.id) { index, ingredient in
                let line = RecipeLineText.line(ingredient, servings: document.servings, wanted: servings)
                VStack(alignment: .leading, spacing: 2) {
                    if let section = ingredient.section, index == 0 || document.ingredients[index - 1].section != section {
                        Text(section).appFont(size: 13, weight: .semibold).foregroundStyle(theme.textSecondary)
                            .accessibilityAddTraits(.isHeader)
                    }
                    Text(line.text).appFont(size: 16).foregroundStyle(theme.text)
                        .accessibilityIdentifier("recipe-ingredient-\(index + 1)")
                    if let original = line.asWritten {
                        Text("As written: \(original)").appFont(size: 12).foregroundStyle(theme.textSecondary)
                    } else if servings != document.servings, ingredient.amount == nil {
                        Text("Amount unclear, so not scaled").appFont(size: 12).foregroundStyle(theme.textSecondary)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            }
        } header: {
            StyleSectionTitle(title: "Ingredients")
        }
        .styledRow()
    }

    private func stepSection(_ document: RecipeDocument, _ theme: Theme) -> some View {
        Section {
            if document.steps.isEmpty {
                Text("No method listed").foregroundStyle(theme.textSecondary).frame(minHeight: 44)
            }
            ForEach(Array(document.steps.enumerated()), id: \.element.id) { index, step in
                let detail = [step.minutes.map(RecipeReading.timeText), step.equipment.isEmpty ? nil : step.equipment.joined(separator: ", ")]
                    .compactMap { $0 }.joined(separator: " · ")
                VStack(alignment: .leading, spacing: 4) {
                    if let section = step.section, index == 0 || document.steps[index - 1].section != section {
                        Text(section).appFont(size: 13, weight: .semibold).foregroundStyle(theme.textSecondary)
                            .accessibilityAddTraits(.isHeader)
                    }
                    Text("\(index + 1). \(step.text)").appFont(size: 16).foregroundStyle(theme.text)
                    if !detail.isEmpty { Text(detail).appFont(size: 12).foregroundStyle(theme.textSecondary) }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .accessibilityElement(children: .combine)
            }
        } header: {
            StyleSectionTitle(title: "Method")
        }
        .styledRow()
    }

    private func dietarySection(_ document: RecipeDocument, _ theme: Theme) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 6) {
                ForEach(Array(document.dietary.enumerated()), id: \.offset) { _, note in
                    let who = note.fromSource ? "The recipe says" : recipe != nil ? "Your note" : "The author's note"
                    Text("\(who): \(note.text)").appFont(size: 15).foregroundStyle(theme.text)
                }
                if read?.dietaryWithheld == true {
                    Text("Its author has notes they haven't shared.").appFont(size: 15).foregroundStyle(Color.warningText)
                }
                if document.dietary.isEmpty {
                    Text("Unknown. There's no dietary or allergen information for this recipe.")
                        .appFont(size: 15).foregroundStyle(theme.text)
                }
                Text("ClearList doesn't check for allergens. Check the labels yourself.")
                    .appFont(size: 13).foregroundStyle(theme.textSecondary)
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("recipe-dietary")
        } header: {
            StyleSectionTitle(title: "Dietary and allergens")
        }
        .styledRow()
    }
}
