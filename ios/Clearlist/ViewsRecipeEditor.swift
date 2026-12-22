//
//  ViewsRecipeEditor.swift
//  Clearlist
//
//  A new or changed recipe (ClearList V2 Phase 6). Whatever filled it (typing, a link, pasted text, a photo), nothing is
//  saved until the person taps Save. Words are OWNER REVIEW.
//
//  Identifiers: `recipe-form-title`, `recipe-form-servings`, `recipe-form-prep`, `recipe-form-cook`,
//  `recipe-form-ingredient-<n>`, `recipe-form-add-ingredient`, `recipe-form-step-<n>`, `recipe-form-add-step`,
//  `recipe-form-tags`, `recipe-form-dietary`, `recipe-form-notes`, `recipe-form-save`, `recipe-form-cancel`.
//

import SwiftData
import SwiftUI

struct RecipeEditorSheet: View {
    /// The recipe being edited; nil makes one.
    let recipe: Recipe?
    let base: RecipeDocument
    var onSave: (Recipe) -> Void = { _ in }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss

    @State private var form: RecipeForm
    @State private var errorText: String?

    init(recipe: Recipe? = nil, base: RecipeDocument = RecipeDocument(), form: RecipeForm? = nil,
         onSave: @escaping (Recipe) -> Void = { _ in }) {
        self.recipe = recipe
        self.base = base
        self.onSave = onSave
        var start = form ?? RecipeForm(base, tags: recipe?.tags ?? [], notes: recipe?.notes ?? "")
        if recipe == nil && form == nil && base.ingredients.isEmpty {
            start.ingredients = [.init()]
            start.steps = [.init()]
        }
        _form = State(initialValue: start)
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            List {
                if let errorText {
                    Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
                }
                Section {
                    TextField("Recipe title", text: $form.title, axis: .vertical)
                        .appFont(size: 17).frame(minHeight: 44)
                        .accessibilityIdentifier("recipe-form-title")
                    number("Servings", $form.servings, "recipe-form-servings")
                    number("Preparation, minutes", $form.prepMinutes, "recipe-form-prep")
                    number("Cooking, minutes", $form.cookMinutes, "recipe-form-cook")
                }
                .styledRow()
                ingredients(theme)
                steps(theme)
                Section {
                    TextField("Tags, separated by commas", text: $form.tags, axis: .vertical)
                        .frame(minHeight: 44).accessibilityIdentifier("recipe-form-tags")
                    TextField("Your notes", text: $form.notes, axis: .vertical)
                        .frame(minHeight: 44).accessibilityIdentifier("recipe-form-notes")
                } footer: {
                    Text("Tags can be a cuisine or a kind of meal. Only you see your tags and notes.").sectionNote()
                }
                .styledRow()
                Section {
                    TextField("Dietary and allergen notes, one a line", text: $form.dietary, axis: .vertical)
                        .frame(minHeight: 44).accessibilityIdentifier("recipe-form-dietary")
                } footer: {
                    Text("People on a shared plan see these only if you choose to share them.").sectionNote()
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle(recipe == nil ? "New Recipe" : "Edit Recipe")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("recipe-form-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") { save() }
                        .disabled(form.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("recipe-form-save")
                }
            }
        }
        .tint(theme.accent)
        .appStyled()
        .interactiveDismissDisabled()
    }

    private func number(_ label: String, _ text: Binding<String>, _ identifier: String) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack {
                Text(label).fixedSize()
                Spacer(minLength: 8)
                numberField(label, text, identifier).multilineTextAlignment(.trailing).frame(minWidth: 80)
            }
            VStack(alignment: .leading) {
                Text(label)
                numberField(label, text, identifier)
            }
        }
        .appFont(size: 16)
        .frame(minHeight: 44)
    }

    private func numberField(_ label: String, _ text: Binding<String>, _ identifier: String) -> some View {
        TextField("Optional", text: text)
            #if canImport(UIKit)
            .keyboardType(.numberPad)
            #endif
            .accessibilityLabel(label)
            .accessibilityIdentifier(identifier)
    }

    private func ingredients(_ theme: Theme) -> some View {
        Section {
            ForEach($form.ingredients) { $line in
                let index = form.ingredients.firstIndex { $0.id == line.id } ?? 0
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    TextField("e.g. 200 g flour", text: $line.text, axis: .vertical)
                        .accessibilityLabel("Ingredient \(index + 1)")
                        .accessibilityIdentifier("recipe-form-ingredient-\(index + 1)")
                    rowMenu("Ingredient \(index + 1)", index: index, count: form.ingredients.count,
                            move: { form.ingredients.swapAt(index, $0) }, remove: { form.ingredients.remove(at: index) })
                }
                .frame(minHeight: 44)
            }
            Button { form.ingredients.append(.init()) } label: { Label("Add Ingredient", systemImage: "plus") }
                .frame(minHeight: 44)
                .accessibilityIdentifier("recipe-form-add-ingredient")
        } header: {
            StyleSectionTitle(title: "Ingredients")
        }
        .styledRow()
    }

    private func steps(_ theme: Theme) -> some View {
        Section {
            ForEach($form.steps) { $step in
                let index = form.steps.firstIndex { $0.id == step.id } ?? 0
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        TextField("Step \(index + 1)", text: $step.text, axis: .vertical)
                            .accessibilityIdentifier("recipe-form-step-\(index + 1)")
                        rowMenu("Step \(index + 1)", index: index, count: form.steps.count,
                                move: { form.steps.swapAt(index, $0) }, remove: { form.steps.remove(at: index) })
                    }
                    .frame(minHeight: 44)
                    number("Minutes", $step.minutes, "recipe-form-step-minutes-\(index + 1)")
                    Picker("Someone needed", selection: $step.handsOn) {
                        Text("Not said").tag(Bool?.none)
                        Text("Yes").tag(Bool?.some(true))
                        Text("No, it waits").tag(Bool?.some(false))
                    }
                    .frame(minHeight: 44)
                    TextField("Equipment, e.g. oven", text: $step.equipment)
                        .frame(minHeight: 44)
                        .accessibilityLabel("Equipment for step \(index + 1)")
                }
                .appFont(size: 16)
            }
            Button { form.steps.append(.init()) } label: { Label("Add Step", systemImage: "plus") }
                .frame(minHeight: 44)
                .accessibilityIdentifier("recipe-form-add-step")
        } header: {
            StyleSectionTitle(title: "Method")
        }
        .styledRow()
    }

    private func rowMenu(_ label: String, index: Int, count: Int, move: @escaping (Int) -> Void, remove: @escaping () -> Void) -> some View {
        Menu {
            if index > 0 { Button { move(index - 1) } label: { Label("Move Up", systemImage: "arrow.up") } }
            if index < count - 1 { Button { move(index + 1) } label: { Label("Move Down", systemImage: "arrow.down") } }
            Button(role: .destructive) { remove() } label: { Label("Remove", systemImage: "minus.circle") }
        } label: {
            Image(systemName: "ellipsis").foregroundStyle(Theme.current.textTertiary).frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .accessibilityLabel("More for \(label)")
    }

    private func save() {
        errorText = form.problem
        guard errorText == nil else { return }
        guard let document = form.document(over: base) else {
            errorText = "That's too long to save. Shorten it and try again."
            return
        }
        let saved: Recipe
        if let recipe {
            guard !recipe.isDeleted, recipe.apply(document) else { dismiss(); return }
            saved = recipe
        } else {
            guard let made = RecipeLibrary.add(document, in: modelContext) else {
                errorText = "That's too long to save. Shorten it and try again."
                return
            }
            saved = made
        }
        saved.tags = RecipeForm.words(form.tags)
        let notes = form.notes.trimmingCharacters(in: .whitespacesAndNewlines)
        saved.notes = notes.isEmpty ? nil : notes
        try? modelContext.save()
        dismiss()
        onSave(saved)
    }
}
