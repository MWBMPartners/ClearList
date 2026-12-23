//
//  ViewsDinnerReview.swift
//  Clearlist
//
//  "Review project" for a dinner party (ClearList V2 G5): menu, shopping, preparation times, budget and who does what
//  on one screen, all editable, saved together by `DinnerPlanWriter`. Filled by hand, from the project as it is, and
//  from Ask's suggestion, which saves nothing until Save. Words are OWNER REVIEW.
//
//  Identifiers: `dinner-review`, `dinner-title`, `dinner-guests`, `dinner-budget`, `dinner-money`, `dinner-add-dish`,
//  `dinner-add-recipe`, `dinner-add-shopping`, `dinner-add-job`, `dinner-save`, `dinner-cancel`, `dinner-problem`.
//

import SwiftData
import SwiftUI

struct DinnerReviewSheet: View {
    /// The dinner party being reviewed; nil makes one.
    let project: ClearList?
    /// What Ask suggested, laid over what is there.
    var suggestion: DinnerDraft? = nil
    var onSaved: (ClearList) -> Void = { _ in }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query(sort: \HouseholdMember.name) private var household: [HouseholdMember]
    @Query(sort: \Recipe.name) private var recipes: [Recipe]

    @State private var original = DinnerDraft(currency: CurrencyFormat.currencyCode)
    @State private var draft = DinnerDraft(currency: CurrencyFormat.currencyCode)
    /// The money fields as typed, by row id; "budget" is the budget's.
    @State private var amounts: [String: String] = [:]
    @State private var hasLoaded = false
    @State private var isSaving = false
    @State private var errorText: String?
    /// Shown after a save others see, before the sheet goes.
    @State private var saved: DinnerPlanWriter.Saved?

    private var writer: DinnerPlanWriter { DinnerPlanWriter(context: modelContext) }

    private var people: [AssignablePerson] {
        let list = project ?? ClearList(name: "")
        return ListAssignments.people(for: list, members: project.map { engine.members(of: $0.id) } ?? [], household: household,
                                      myUserID: SupabaseManager.shared.currentUserId, myName: SupabaseManager.shared.cachedDisplayName)
    }

    private var library: [Recipe] { recipes.filter(\.isVisibleToCurrentAccount) }

    var body: some View {
        NavigationStack {
            List {
                if let errorText {
                    Section { Text(errorText).appFont(size: 14).foregroundStyle(Color.warningText).accessibilityIdentifier("dinner-problem") }
                        .styledRow()
                }
                basics
                menu
                shopping
                preparation
                money
            }
            .styledList()
            .accessibilityIdentifier("dinner-review")
            .navigationTitle("Review Project")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("dinner-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") { save() }
                        .disabled(isSaving || draft.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("dinner-save")
                }
            }
            .alert("Saved", isPresented: .init(get: { saved != nil }, set: { if !$0 { finish() } })) {
                Button("OK") {}
            } message: {
                Text(saved?.notice ?? "")
            }
        }
        .appStyled()
        .interactiveDismissDisabled()
        .onAppear(perform: load)
    }

    // MARK: Sections

    private var basics: some View {
        Section {
            TextField("Name, e.g. Dinner on Saturday", text: $draft.title)
                .frame(minHeight: 44).accessibilityIdentifier("dinner-title")
            Toggle("Set a date", isOn: Binding(get: { draft.day != nil }, set: { on in
                draft.day = on ? TripTime.localDate(Date(), zone: .current) : nil
                draft.time = on ? "19:00" : nil
            }))
            .frame(minHeight: 44)
            if draft.day != nil {
                DatePicker("Date", selection: day, displayedComponents: .date)
                    .environment(\.calendar, AskDays.calendar).environment(\.timeZone, AskDays.zone)
                    .frame(minHeight: 44)
                timeField("Dinner at", $draft.time, start: "19:00")
            }
            Stepper(value: Binding(get: { draft.guests ?? 0 }, set: { draft.guests = $0 == 0 ? nil : $0 }), in: 0...DinnerPlan.maxGuests) {
                Text(draft.guests.map { "For \($0)" } ?? "How many, if you like")
            }
            .styledStepper()
            .frame(minHeight: 44)
            .accessibilityIdentifier("dinner-guests")
        } footer: {
            Text("The number is used to scale recipes you add here. It isn't saved.").sectionNote()
        }
        .styledRow()
    }

    private var menu: some View {
        Section {
            ForEach($draft.dishes) { $dish in
                VStack(alignment: .leading, spacing: 4) {
                    row(dish.saved, "dish", remove: { draft.dishes.removeAll { $0.id == dish.id } }) {
                        TextField("Dish", text: $dish.name, axis: .vertical)
                    }
                    who($dish.who, "Cooked by")
                    ForEach(notes(dish.recipeID), id: \.self) { note in
                        Text("Recipe note: \(note)").appFont(size: 13).foregroundStyle(Theme.current.textSecondary)
                    }
                }
            }
            addButton("Add Dish", "dinner-add-dish") { draft.dishes.append(.init(id: "n\(UUID().uuidString)", name: "")) }
            if !library.isEmpty {
                Menu {
                    ForEach(library) { recipe in Button(recipe.name) { add(recipe) } }
                } label: {
                    Label("Add From Recipes", systemImage: "fork.knife").frame(minHeight: 44)
                }
                .accessibilityIdentifier("dinner-add-recipe")
            }
        } header: {
            StyleSectionTitle(title: "Menu")
        } footer: {
            Text("ClearList doesn't keep anyone's allergies or diet, and can't say a dish is safe. Recipes keep their own notes.").sectionNote()
        }
        .styledRow()
    }

    private var shopping: some View {
        Section {
            ForEach($draft.shopping) { $line in
                VStack(alignment: .leading, spacing: 4) {
                    row(line.saved, "item", remove: { draft.shopping.removeAll { $0.id == line.id } }) {
                        TextField("e.g. 500 g mince", text: $line.name, axis: .vertical)
                    }
                    amountField("Price, if you know it", id: line.id)
                }
            }
            addButton("Add Item", "dinner-add-shopping") { draft.shopping.append(.init(id: "n\(UUID().uuidString)", name: "")) }
        } header: {
            StyleSectionTitle(title: "Shopping")
        }
        .styledRow()
    }

    private var preparation: some View {
        Section {
            ForEach($draft.jobs) { $job in
                VStack(alignment: .leading, spacing: 4) {
                    row(job.saved, "step", remove: { draft.jobs.removeAll { $0.id == job.id } }) {
                        TextField("What to do", text: $job.name, axis: .vertical)
                    }
                    if draft.day != nil {
                        timeField("At a set time", $job.time, start: "17:00")
                        if job.time != nil {
                            Stepper(value: $job.daysBefore, in: 0...DinnerPlan.maxDaysBefore) {
                                Text(job.daysBefore == 0 ? "On the day" : job.daysBefore == 1 ? "The day before" : "\(job.daysBefore) days before")
                            }
                            .styledStepper()
                            .frame(minHeight: 44)
                        }
                    } else if let time = job.time {
                        Text("At \(AskDays.time(time, locale: .current)). Set a date to keep the time.")
                            .appFont(size: 13).foregroundStyle(Theme.current.textSecondary)
                    }
                    who($job.who, "Done by")
                }
            }
            addButton("Add Step", "dinner-add-job") { draft.jobs.append(.init(id: "n\(UUID().uuidString)", name: "")) }
        } header: {
            StyleSectionTitle(title: "Preparation")
        }
        .styledRow()
    }

    private var money: some View {
        let sum = DinnerPlan.money(priced)
        func text(_ minor: Int64) -> String { MinorUnits.text(minor, code: draft.currency) }
        return Section {
            amountField("Budget", id: "budget")
            VStack(alignment: .leading, spacing: 2) {
                Text("Prices entered: \(text(sum.planned))")
                if let left = sum.left {
                    Text(left < 0 ? "Over budget by \(text(-left))" : "Left in the budget: \(text(left))")
                        .foregroundStyle(left < 0 ? Color.warningText : Theme.current.text)
                }
                if sum.unpriced > 0 {
                    Text("\(sum.unpriced) \(sum.unpriced == 1 ? "item has" : "items have") no price.").foregroundStyle(Theme.current.textSecondary)
                }
            }
            .appFont(size: 15)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("dinner-money")
        } header: {
            StyleSectionTitle(title: "Budget")
        }
        .styledRow()
    }

    // MARK: Pieces

    private var day: Binding<Date> {
        Binding(get: { draft.day.flatMap(AskDays.date(day:)) ?? Date() }, set: { draft.day = AskDays.wireDay($0) })
    }

    @ViewBuilder
    private func timeField(_ label: String, _ time: Binding<String?>, start: String) -> some View {
        Toggle(label, isOn: Binding(get: { time.wrappedValue != nil }, set: { time.wrappedValue = $0 ? start : nil }))
            .frame(minHeight: 44)
        if time.wrappedValue != nil {
            DatePicker("Time", selection: Binding(
                get: { time.wrappedValue.flatMap(AskDays.date(time:)) ?? Date() },
                set: { time.wrappedValue = AskDays.wireTime($0) }), displayedComponents: .hourAndMinute)
                .environment(\.calendar, AskDays.calendar).environment(\.timeZone, AskDays.zone)
                .frame(minHeight: 44)
        }
    }

    /// A row's name with Remove. A saved one is removed on its list, not here.
    private func row(_ saved: Bool, _ what: String, remove: @escaping () -> Void, @ViewBuilder field: () -> some View) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 4) {
            field()
            if !saved {
                Button(action: remove) {
                    Image(systemName: "minus.circle").foregroundStyle(Theme.current.textTertiary)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Remove this \(what)")
            }
        }
        .frame(minHeight: 44)
    }

    @ViewBuilder
    private func who(_ who: Binding<String?>, _ label: String) -> some View {
        if !people.isEmpty {
            Picker(label, selection: who) {
                Text("Nobody yet").tag(String?.none)
                ForEach(people) { Text($0.displayName).tag(String?.some($0.id)) }
            }
            .frame(minHeight: 44)
        }
    }

    private func amountField(_ label: String, id: String) -> some View {
        TextField(label, text: Binding(get: { amounts[id] ?? "" }, set: { amounts[id] = $0 }))
            #if canImport(UIKit)
            .keyboardType(.decimalPad)
            #endif
            .frame(minHeight: 44)
            .accessibilityLabel("\(label), \(draft.currency)")
            .accessibilityIdentifier(id == "budget" ? "dinner-budget" : "dinner-price")
    }

    private func addButton(_ title: String, _ identifier: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { Label(title, systemImage: "plus") }
            .frame(minHeight: 44)
            .accessibilityIdentifier(identifier)
    }

    private func notes(_ recipeID: String?) -> [String] {
        guard let id = recipeID.flatMap(UUID.init(uuidString:)), let recipe = library.first(where: { $0.id == id }) else { return [] }
        return recipe.document?.dietary.map(\.text) ?? []
    }

    /// A recipe as a dish, with its ingredients for the number of guests added to the shopping.
    private func add(_ recipe: Recipe) {
        draft.dishes.append(.init(id: "n\(UUID().uuidString)", name: recipe.name, recipeID: recipe.id.uuidString))
        guard let document = recipe.document else { return }
        draft.shopping += document.ingredients.map { ingredient in
            DinnerDraft.Buy(id: "n\(UUID().uuidString)",
                            name: RecipeLineText.line(ingredient, servings: document.servings, wanted: draft.guests).text)
        }
    }

    // MARK: Loading and saving

    private func amount(_ id: String) -> Int64? {
        ProjectEdits.budgetMinor((amounts[id] ?? "").trimmingCharacters(in: .whitespaces), currency: draft.currency)
    }

    /// The draft with what is typed in the money fields.
    private var priced: DinnerDraft {
        var out = draft
        out.budgetMinor = amount("budget")
        for index in out.shopping.indices { out.shopping[index].priceMinor = amount(out.shopping[index].id) }
        return out
    }

    private func load() {
        guard !hasLoaded else { return }
        hasLoaded = true
        original = writer.draft(of: project)
        draft = suggestion.map { DinnerPlan.merge(original, adding: $0) } ?? original
        func typed(_ minor: Int64) -> String { ProjectEdits.budgetText(ProjectBudget(minor: minor, currency: draft.currency)) }
        if let budget = draft.budgetMinor { amounts["budget"] = typed(budget) }
        for line in draft.shopping { if let price = line.priceMinor { amounts[line.id] = typed(price) } }
    }

    private func save() {
        let unread = amounts.contains { id, text in
            !text.trimmingCharacters(in: .whitespaces).isEmpty && amount(id) == nil && (id == "budget" || draft.shopping.contains { $0.id == id })
        }
        if unread {
            errorText = "Enter amounts above zero, or leave them empty."
            return
        }
        let result = priced
        if let problem = DinnerPlan.problems(result).first {
            errorText = switch problem {
            case .noTitle: "Give the dinner a name."
            case .emptiedRow: "A saved row needs its name. To remove one, do it on its list."
            case .timeNeedsDay: "Set a date to keep the preparation times."
            case .tooMany: "That is more than one dinner can hold. Take some out."
            }
            return
        }
        isSaving = true
        errorText = nil
        let people = people
        Task {
            defer { isSaving = false }
            do {
                let done = try await writer.save(result, from: original, project: project, people: people)
                if result.jobs.contains(where: { $0.time != nil }) { _ = await NotificationService.shared.requestAuthorizationIfNeeded() }
                if done.notice == nil {
                    onSaved(done.project)
                    dismiss()
                } else {
                    saved = done
                }
            } catch {
                errorText = error.localizedDescription
            }
        }
    }

    private func finish() {
        guard let done = saved else { return }
        saved = nil
        onSaved(done.project)
        dismiss()
    }
}
