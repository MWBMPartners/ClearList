//
//  ViewsRecipeEditor.swift
//  Clearlist
//
//  A new or changed recipe (ClearList V2 Phase 6), laid out as its page is: each section is added to, taken from and put
//  in order where it stands (the owner, 25 December 2026). Whatever filled it (typing, a link, pasted text, a photo),
//  nothing is saved until the person taps Save. Words are OWNER REVIEW.
//
//  Identifiers: `recipe-form-title`, `recipe-form-servings`, `recipe-form-prep`, `recipe-form-cook`,
//  `recipe-form-ingredient-<n>`, `recipe-form-add-ingredient`, `recipe-form-step-<n>`, `recipe-form-step-timer-<n>`,
//  `recipe-form-step-minutes-<n>`, `recipe-form-add-step`, `recipe-form-remove-ingredient-<n>`, `recipe-form-remove-step-<n>`,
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
    /// The step whose timer and other details are open.
    @State private var opened: UUID?
    @State private var ingredientMover = RowMover()
    @State private var stepMover = RowMover()
    /// The row being typed in.
    @FocusState private var typing: UUID?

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
            PageScroll {
                if let errorText { PageNote(errorText, isWarning: true) }
                PageCard {
                    TextField("Recipe title", text: $form.title, axis: .vertical)
                        .appFont(size: theme.style == .compact ? 18 : 21, weight: theme.style == .ledger ? .regular : .bold)
                        .padding(.vertical, 12)
                        .frame(minHeight: 52)
                        .accessibilityIdentifier("recipe-form-title")
                }
                ingredients
                steps(theme)
                PageSection("Details", note: "Tags can be a cuisine or a kind of meal. Only you see your tags and notes. "
                    + "People on a shared plan see dietary and allergen notes only if you choose to share them.") {
                    number("Serves", $form.servings, "recipe-form-servings")
                    number("Minutes to prepare", $form.prepMinutes, "recipe-form-prep")
                    number("Minutes to cook", $form.cookMinutes, "recipe-form-cook")
                    words("Tags, separated by commas", $form.tags, "recipe-form-tags")
                    words("Your notes", $form.notes, "recipe-form-notes")
                    words("Dietary and allergen notes, one a line", $form.dietary, "recipe-form-dietary")
                }
            }
            .navigationTitle(recipe == nil ? "New Recipe" : "Edit Recipe")
            .inlineTitle()
            .sheetButtons("Save", disabled: form.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                          cancelID: "recipe-form-cancel", confirmID: "recipe-form-save", cancel: { dismiss() }) { save() }
        }
        .tint(theme.accent)
        .appStyled()
        .interactiveDismissDisabled()
    }

    private func words(_ prompt: String, _ text: Binding<String>, _ identifier: String) -> some View {
        TextField(prompt, text: text, axis: .vertical)
            .appFont(size: Theme.current.bodySize)
            .padding(.vertical, 12)
            .frame(minHeight: 48)
            .accessibilityIdentifier(identifier)
    }

    private func number(_ label: String, _ text: Binding<String>, _ identifier: String, prompt: String = "Optional") -> some View {
        PageField(label) {
            TextField(prompt, text: text)
                .numberKeyboard()
                .multilineTextAlignment(.trailing)
                .appNumberFont(size: Theme.current.bodySize)
                .frame(minWidth: 80, minHeight: 44)
                .fixedSize(horizontal: true, vertical: false)
                .accessibilityLabel(label)
                .accessibilityIdentifier(identifier)
        }
    }

    // MARK: Rows added, taken away and moved where they stand

    private func remove(_ label: String, _ identifier: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: "minus.circle.fill").appFont(size: 20)
                .symbolRenderingMode(.palette).foregroundStyle(.white, .red)
                .frame(minWidth: 30, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Remove \(label)")
        .accessibilityIdentifier(identifier)
    }

    private var ingredients: some View {
        PageSection("Ingredients") {
            ForEach($form.ingredients) { $line in
                let index = form.ingredients.firstIndex { $0.id == line.id } ?? 0
                HStack(spacing: 4) {
                    remove("ingredient \(index + 1)", "recipe-form-remove-ingredient-\(index + 1)") {
                        withAnimation { form.ingredients.removeAll { $0.id == line.id } }
                    }
                    TextField("e.g. 200 g flour", text: $line.text, axis: .vertical)
                        .appFont(size: Theme.current.bodySize)
                        .focused($typing, equals: line.id)
                        .accessibilityLabel("Ingredient \(index + 1)")
                        .accessibilityIdentifier("recipe-form-ingredient-\(index + 1)")
                    RowGrip(label: "ingredient \(index + 1)", id: line.id, mover: ingredientMover, ids: { form.ingredients.map(\.id) }) {
                        form.ingredients.swapAt($0, $1)
                        return true
                    }
                }
                .frame(minHeight: 48)
                .movable(line.id, by: ingredientMover)
            }
            PageAction("Add Ingredient", symbol: "plus") {
                let line = RecipeForm.Line()
                form.ingredients.append(line)
                typing = line.id
            }
            .accessibilityIdentifier("recipe-form-add-ingredient")
        }
    }

    private func steps(_ theme: Theme) -> some View {
        PageSection("Method") {
            ForEach($form.steps) { $step in
                let index = form.steps.firstIndex { $0.id == step.id } ?? 0
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 4) {
                        remove("step \(index + 1)", "recipe-form-remove-step-\(index + 1)") {
                            withAnimation { form.setSteps(StepOrder.removing(form.stepRows, index)) }
                            moveNotice = nil
                        }
                        TextField("Step \(index + 1)", text: $step.text, axis: .vertical)
                            .appFont(size: theme.bodySize)
                            .focused($typing, equals: step.id)
                            .accessibilityIdentifier("recipe-form-step-\(index + 1)")
                        timerButton(step, index, theme)
                        RowGrip(label: "step \(index + 1)", id: step.id, mover: stepMover, ids: { form.steps.map(\.id) }, move: moveStep)
                    }
                    if let moveNotice, moveNotice.step == step.id {
                        PageNote(moveNotice.text, isWarning: true).accessibilityIdentifier("recipe-form-step-move-notice")
                    }
                    if opened == step.id { details($step, index, theme) }
                }
                .padding(.vertical, 2)
                .frame(minHeight: 48)
                .movable(step.id, by: stepMover)
            }
            PageAction("Add Step", symbol: "plus") {
                let step = RecipeForm.Step()
                form.steps.append(step)
                typing = step.id
            }
            .accessibilityIdentifier("recipe-form-add-step")
        }
    }

    /// "10 min", from the step's own time or else its words; "+ Timer" without either. Opens the step's details.
    private func timerButton(_ step: RecipeForm.Step, _ index: Int, _ theme: Theme) -> some View {
        let minutes = Int(step.minutes) ?? CookPayload.timers(step.text).first
        return Button { withAnimation { opened = opened == step.id ? nil : step.id } } label: {
            Group {
                if let minutes { PageTag(RecipeLineText.time(minutes)) } else {
                    Text("+ Timer").appFont(size: 13, weight: .semibold).foregroundStyle(theme.textSecondary).fixedSize()
                }
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(minutes.map { "Timer for step \(index + 1), \(CookingText.duration(Int64($0) * 60))" } ?? "Add a timer to step \(index + 1)")
        .accessibilityValue(opened == step.id ? "Open" : "Closed")
        .accessibilityIdentifier("recipe-form-step-timer-\(index + 1)")
    }

    private func details(_ step: Binding<RecipeForm.Step>, _ index: Int, _ theme: Theme) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            number("Timer, minutes", step.minutes, "recipe-form-step-minutes-\(index + 1)",
                   prompt: CookPayload.timers(step.wrappedValue.text).first.map(String.init) ?? "None")
            PageField("Someone needed") {
                Picker("Someone needed", selection: step.handsOn) {
                    Text("Not said").tag(Bool?.none)
                    Text("Yes").tag(Bool?.some(true))
                    Text("No, it waits").tag(Bool?.some(false))
                }
                .labelsHidden()
            }
            words("Equipment, e.g. oven", step.equipment, "recipe-form-step-equipment-\(index + 1)")
                .accessibilityLabel("Equipment for step \(index + 1)")
            if index > 0 { order(step.wrappedValue.id, index, theme) }
        }
        .padding(.leading, 34)
        .padding(.bottom, 8)
    }

    /// Refused when it would put a step above one it starts after: what was chosen is never changed to make room.
    private func moveStep(from: Int, to: Int) -> Bool {
        let rows = form.stepRows
        if let blocked = StepOrder.blocked(rows, from: from, to: to) {
            let text = StepOrderText.blocked(later: blocked.later + 1, earlier: blocked.earlier + 1)
            if moveNotice?.text != text { AccessibilityNotification.Announcement(text).post() }
            moveNotice = (rows[from].id, text)
            return false
        }
        guard let moved = StepOrder.moved(rows, from: from, to: to) else { return false }
        form.setSteps(moved)
        moveNotice = nil
        return true
    }

    private func order(_ id: UUID, _ index: Int, _ theme: Theme) -> some View {
        let rows = form.stepRows
        let waits = Set(StepOrder.waits(rows, index))
        let numbers = rows.indices.filter { waits.contains(rows[$0].id) }.map { $0 + 1 }
        let extra = Set(StepOrder.suggestion(rows, index))
        let done = StepOrder.before(rows, index)
        let open = choosing == id
        return VStack(alignment: .leading, spacing: 4) {
            PageLine()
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
            .buttonStyle(.plain)
            .accessibilityValue(open ? "Open" : "Closed")
            .accessibilityIdentifier("recipe-form-step-after-\(index + 1)")
            if open {
                ForEach(0..<index, id: \.self) { other in
                    let ticked = waits.contains(rows[other].id)
                    let through = !ticked && done.contains(rows[other].id)
                    Button { form.setSteps(StepOrder.toggled(form.stepRows, index, rows[other].id)); moveNotice = nil } label: {
                        HStack(spacing: 12) {
                            PageTick(isOn: ticked)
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
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(ticked ? .isSelected : [])
                    .accessibilityIdentifier("recipe-form-step-after-\(index + 1)-\(other + 1)")
                }
                if form.steps[index].after != nil {
                    Button(StepOrderText.usual(after: index)) {
                        form.setSteps(StepOrder.settingSideBySide(form.stepRows, index, false))
                        moveNotice = nil
                    }
                    .buttonStyle(.plain)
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
                .buttonStyle(.plain)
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
