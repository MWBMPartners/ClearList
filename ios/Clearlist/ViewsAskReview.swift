//
//  ViewsAskReview.swift
//  Clearlist
//
//  What Ask's recipe, meal and dinner cards open (ClearList V2 G4, G5): the recipe editor, a planned meal to check, or
//  Review Project. Nothing is saved until the person taps Save there. Words are OWNER REVIEW.
//
//  Identifiers: `meal-review-plan`, `meal-review-title`, `meal-review-save`, `meal-review-cancel`.
//

import SwiftData
import SwiftUI

struct AskReviewSheet: View {
    let review: AskSession.Review
    let session: AskSession

    @Query private var lists: [ClearList]

    var body: some View {
        switch review.kind {
        case .recipe(let document):
            RecipeEditorSheet(base: document,
                              form: RecipeForm(document, notes: "Suggested by Ask ClearList. Check it before cooking.")) { recipe in
                session.reviewSaved(review, message: "Saved \(recipe.name) to your recipes", listID: nil)
            }
        case .meal(let proposal):
            MealReviewSheet(proposal: proposal) { plan in
                session.reviewSaved(review, message: "Added to \(plan.name)", listID: plan.id)
            }
        case .dinner(let draft, let projectID):
            DinnerReviewSheet(project: lists.first { $0.id == projectID && !$0.isDeleted }, suggestion: draft) { project in
                session.reviewSaved(review, message: "Saved \(project.name)", listID: project.id)
            }
        }
    }
}

/// A suggested meal, to check and put on a week's plan.
struct MealReviewSheet: View {
    let proposal: AskSession.MealProposal
    let onSaved: (ClearList) -> Void

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query(sort: \ClearList.updatedAt, order: .reverse) private var lists: [ClearList]

    @State private var planID: UUID?
    @State private var title = ""
    @State private var date = Date()
    @State private var slot = MealShopping.Slot.dinner
    @State private var usesRecipe = true
    @State private var hasLoaded = false
    @State private var isSaving = false
    @State private var errorText: String?

    private var plans: [ClearList] {
        lists.filter { $0.isProject && $0.projectKind == .mealPlan && !$0.isArchived && !$0.isSharedViewer && $0.isVisibleToCurrentAccount
            && ListViewSafety.isAvailable($0, in: modelContext) }
    }
    private var recipe: Recipe? {
        proposal.recipeID.flatMap { Recipe.find($0, in: modelContext) }.flatMap { $0.isVisibleToCurrentAccount ? $0 : nil }
    }

    var body: some View {
        NavigationStack {
            List {
                if let errorText {
                    Section { Text(errorText).appFont(size: 14).foregroundStyle(Color.warningText) }.styledRow()
                }
                Section {
                    Picker("Meal plan", selection: $planID) {
                        ForEach(plans) { Text($0.name).tag(UUID?.some($0.id)) }
                        Text("A new meal plan").tag(UUID?.none)
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("meal-review-plan")
                    if let recipe, usesRecipe {
                        LabeledContent("Recipe", value: recipe.name).frame(minHeight: 44)
                        Button("Not This Recipe") { usesRecipe = false }.frame(minHeight: 44)
                    } else {
                        TextField("Meal", text: $title, axis: .vertical)
                            .frame(minHeight: 44).accessibilityIdentifier("meal-review-title")
                    }
                    DatePicker("Day", selection: $date, displayedComponents: .date)
                        .environment(\.calendar, AskDays.calendar).environment(\.timeZone, AskDays.zone)
                        .frame(minHeight: 44)
                    Picker("Meal of the day", selection: $slot) {
                        ForEach(MealShopping.Slot.allCases, id: \.self) { Text(String(describing: $0).capitalized).tag($0) }
                    }
                    .frame(minHeight: 44)
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Review Meal")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("meal-review-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") { save() }
                        .disabled(isSaving || (!(usesRecipe && recipe != nil) && title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty))
                        .accessibilityIdentifier("meal-review-save")
                }
            }
        }
        .appStyled()
        .onAppear {
            guard !hasLoaded else { return }
            hasLoaded = true
            planID = plans.first?.id
            title = proposal.title
            date = AskDays.date(day: proposal.day) ?? Date()
            slot = MealShopping.Slot.allCases.first { String(describing: $0) == proposal.slot } ?? .dinner
        }
    }

    private func save() {
        isSaving = true
        errorText = nil
        let chosen = plans.first { $0.id == planID }
        let plan = chosen ?? ProjectEdits.create(name: "Meal plan", type: .mealPlan, date: nil, budget: nil, in: modelContext)
        let planner = MealPlanner(plan: plan, context: modelContext)
        let day = AskDays.wireDay(date)
        Task {
            defer { isSaving = false }
            var added = false
            if usesRecipe, let recipe {
                do {
                    _ = try await planner.plan(recipe, date: day, slot: slot, servings: nil)
                    added = true
                } catch {
                    errorText = error.localizedDescription
                }
            } else {
                added = planner.add(PlannedMeal(date: day, slot: slot, servings: nil, link: nil), named: title) != nil
                if !added { errorText = "That couldn't be added to this plan." }
            }
            guard added else {
                if chosen == nil { modelContext.delete(plan); try? modelContext.save() }
                return
            }
            try? modelContext.save()
            onSaved(plan)
            dismiss()
        }
    }
}
