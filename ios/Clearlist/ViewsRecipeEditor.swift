//
//  ViewsRecipeEditor.swift
//  Clearlist
//
//  A new or changed recipe (ClearList V2 Phase 6). Whatever filled it (typing, a link, pasted text, a photo), nothing is
//  saved until the person taps Save. Words are OWNER REVIEW.
//
//  Identifiers: `recipe-form-title`, `recipe-form-servings`, `recipe-form-prep`, `recipe-form-cook`,
//  `recipe-form-ingredient-<n>`, `recipe-form-add-ingredient`, `recipe-form-step-<n>`, `recipe-form-add-step`,
//  `recipe-form-step-same-<n>`, `recipe-form-step-after-<n>`, `recipe-form-step-after-<n>-<m>`,
//  `recipe-form-step-suggestion-<n>`, `recipe-form-step-move-notice`, `recipe-form-tags`, `recipe-form-dietary`, `recipe-form-notes`, `recipe-form-save`, `recipe-form-cancel`.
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
    /// The step whose "Can start after…" is open.
    @State private var choosing: UUID?
    /// Why a step couldn't be moved, and which.
    @State private var moveNotice: (step: UUID, text: String)?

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
                                move: { moveStep(from: index, to: $0) },
                                remove: { form.setSteps(StepOrder.removing(form.stepRows, index)); moveNotice = nil })
                    }
                    .frame(minHeight: 44)
                    if let moveNotice, moveNotice.step == step.id {
                        Text(moveNotice.text).appFont(size: 13).foregroundStyle(Color.warningText)
                            .accessibilityIdentifier("recipe-form-step-move-notice")
                    }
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
                    if index > 0 { order(step.id, index, theme) }
                }
                .appFont(size: 16)
            }
            .onMove { from, to in
                guard let first = from.first else { return }
                moveStep(from: first, to: to > first ? to - 1 : to)
            }
            Button { form.steps.append(.init()) } label: { Label("Add Step", systemImage: "plus") }
                .frame(minHeight: 44)
                .accessibilityIdentifier("recipe-form-add-step")
        } header: {
            StyleSectionTitle(title: "Method")
        }
        .styledRow()
    }

    /// Refused when it would put a step above one it starts after: what was chosen is never changed to make room.
    private func moveStep(from: Int, to: Int) {
        let rows = form.stepRows
        if let blocked = StepOrder.blocked(rows, from: from, to: to) {
            let text = StepOrderText.blocked(later: blocked.later + 1, earlier: blocked.earlier + 1)
            moveNotice = (rows[from].id, text)
            AccessibilityNotification.Announcement(text).post()
        } else if let moved = StepOrder.moved(rows, from: from, to: to) {
            form.setSteps(moved)
            moveNotice = nil
        }
    }

    private func order(_ id: UUID, _ index: Int, _ theme: Theme) -> some View {
        let rows = form.stepRows
        let waits = Set(StepOrder.waits(rows, index))
        let numbers = rows.indices.filter { waits.contains(rows[$0].id) }.map { $0 + 1 }
        let extra = Set(StepOrder.suggestion(rows, index))
        let done = StepOrder.before(rows, index)
        let open = choosing == id
        return VStack(alignment: .leading, spacing: 4) {
            Toggle(StepOrderText.sideBySide(with: index), isOn: Binding(
                get: { StepOrder.isSideBySide(form.stepRows, index) },
                set: { form.setSteps(StepOrder.settingSideBySide(form.stepRows, index, $0)); moveNotice = nil }))
                .frame(minHeight: 44)
                .accessibilityIdentifier("recipe-form-step-same-\(index + 1)")
            Button { choosing = open ? nil : id } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Can start after…").foregroundStyle(theme.accent)
                        Text(StepOrderText.starts(after: numbers)).appFont(size: 13).foregroundStyle(theme.textSecondary)
                    }
                    Spacer(minLength: 8)
                    Image(systemName: open ? "chevron.up" : "chevron.down").foregroundStyle(theme.textTertiary).accessibilityHidden(true)
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityValue(open ? "Open" : "Closed")
            .accessibilityIdentifier("recipe-form-step-after-\(index + 1)")
            if open {
                ForEach(0..<index, id: \.self) { other in
                    let ticked = waits.contains(rows[other].id)
                    let through = !ticked && done.contains(rows[other].id)
                    Button { form.setSteps(StepOrder.toggled(form.stepRows, index, rows[other].id)); moveNotice = nil } label: {
                        HStack(alignment: .firstTextBaseline, spacing: 12) {
                            Image(systemName: ticked ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(ticked ? theme.accent : theme.textTertiary)
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(stepName(other)).foregroundStyle(theme.text).lineLimit(3)
                                if through {
                                    Text("Already done first, through another step").appFont(size: 12).foregroundStyle(theme.textSecondary)
                                }
                            }
                            Spacer(minLength: 0)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.borderless)
                    .accessibilityAddTraits(ticked ? .isSelected : [])
                    .accessibilityIdentifier("recipe-form-step-after-\(index + 1)-\(other + 1)")
                }
                if form.steps[index].after != nil {
                    Button(StepOrderText.usual(after: index)) {
                        form.setSteps(StepOrder.settingSideBySide(form.stepRows, index, false))
                        moveNotice = nil
                    }
                    .buttonStyle(.borderless)
                    .foregroundStyle(theme.accent)
                    .frame(minHeight: 44)
                }
            }
            if !extra.isEmpty {
                // A suggestion, said as one: nothing changes unless it is tapped.
                Button { form.setSteps(StepOrder.accepting(form.stepRows, index)); moveNotice = nil } label: {
                    Label("Suggested: \(StepOrderText.suggest(rows.indices.filter { extra.contains(rows[$0].id) }.map { $0 + 1 }))",
                          systemImage: "lightbulb")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .foregroundStyle(theme.accent)
                .accessibilityIdentifier("recipe-form-step-suggestion-\(index + 1)")
            }
        }
    }

    /// "2. Boil the water".
    private func stepName(_ index: Int) -> String {
        let text = form.steps[index].text.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? "Step \(index + 1)" : "\(index + 1). \(text)"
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
