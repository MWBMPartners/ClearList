//
//  UtilitiesRecipeCooking.swift
//  Clearlist
//
//  From recipes to a cooking schedule (ClearList V2 Phase 6): one or more dishes' steps as `CookPlan` steps, or the
//  questions that must be answered first. A time or whether a step needs a cook is never guessed. Android:
//  `core/features-logic` `RecipeCooking`; the shared vectors are ClearlistTests/RecipeDocumentVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated enum RecipeCooking {
    nonisolated struct Dish: Hashable, Sendable {
        /// Tells apart two dishes, or one made twice; no "/".
        let key: String
        let document: RecipeDocument
    }

    nonisolated enum Kind: String, Sendable {
        /// The recipe has nothing to do.
        case noSteps
        case minutes, handsOn
    }

    nonisolated struct Question: Hashable, Sendable {
        let dish: String
        let step: String?
        let kind: Kind
        /// For `minutes`: the times the step's words mention, to confirm or change.
        var suggestions: [RecipeReading.Duration] = []
    }

    nonisolated struct Outcome: Hashable, Sendable {
        /// Empty while there are questions: half a schedule would mislead. Ids are "dish/step".
        let steps: [CookPlan.Step]
        let questions: [Question]
    }

    /// A step that doesn't say what it waits for follows the one written before it: the recipe's own order, so nothing
    /// in a dish is ever scheduled side by side unless someone said so. Dishes are independent. The answers are saved
    /// into the documents; equipment a step doesn't name is none.
    static func steps(_ dishes: [Dish]) -> Outcome {
        var steps: [CookPlan.Step] = []
        var questions: [Question] = []
        for dish in dishes {
            let doc = dish.document
            if doc.steps.isEmpty { questions.append(Question(dish: dish.key, step: nil, kind: .noSteps)) }
            for (index, step) in doc.steps.enumerated() {
                if step.minutes == nil {
                    questions.append(Question(dish: dish.key, step: step.id, kind: .minutes,
                                              suggestions: RecipeReading.durations(step.text)))
                }
                if step.handsOn == nil { questions.append(Question(dish: dish.key, step: step.id, kind: .handsOn)) }
                if let minutes = step.minutes, let handsOn = step.handsOn {
                    steps.append(CookPlan.Step(id: "\(dish.key)/\(step.id)", dish: doc.title, minutes: minutes,
                                               handsOn: handsOn, after: doc.waits(index).map { "\(dish.key)/\($0)" },
                                               equipment: step.equipment))
                }
            }
        }
        return Outcome(steps: questions.isEmpty ? steps : [], questions: questions)
    }
}
