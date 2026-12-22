package com.mwbm.clearlist.core.featureslogic

/**
 * From recipes to a cooking schedule (ClearList V2 Phase 6): one or more dishes' steps as [CookPlan] steps, or the
 * questions that must be answered first. A time or whether a step needs a cook is never guessed. A port of iOS
 * `RecipeCooking` (UtilitiesRecipeCooking.swift); the shared vectors are iOS's ClearlistTests/RecipeDocumentVectors.json.
 */
public object RecipeCooking {
    /** [key] tells apart two dishes, or one made twice; no "/". */
    public data class Dish(
        public val key: String,
        public val document: RecipeDocument,
    )

    public enum class Kind(
        public val id: String,
    ) {
        /** The recipe has nothing to do. */
        NO_STEPS("noSteps"),
        MINUTES("minutes"),
        HANDS_ON("handsOn"),
    }

    /** [suggestions]: for [Kind.MINUTES], the times the step's words mention, to confirm or change. */
    public data class Question(
        public val dish: String,
        public val step: String?,
        public val kind: Kind,
        public val suggestions: List<RecipeReading.Duration> = emptyList(),
    )

    /** [steps] is empty while there are questions: half a schedule would mislead. Ids are "dish/step". */
    public data class Outcome(
        public val steps: List<CookPlan.Step>,
        public val questions: List<Question>,
    )

    /**
     * A step that doesn't say what it waits for follows the one written before it: the recipe's own order, so nothing in a
     * dish is ever scheduled side by side unless someone said so. Dishes are independent. The answers are saved into the
     * documents; equipment a step doesn't name is none.
     */
    public fun steps(dishes: List<Dish>): Outcome {
        val steps = mutableListOf<CookPlan.Step>()
        val questions = mutableListOf<Question>()
        for (dish in dishes) {
            val doc = dish.document
            if (doc.steps.isEmpty()) questions.add(Question(dish.key, null, Kind.NO_STEPS))
            doc.steps.forEachIndexed { index, step ->
                val minutes = step.minutes
                val handsOn = step.handsOn
                if (minutes == null) {
                    questions.add(Question(dish.key, step.id, Kind.MINUTES, RecipeReading.durations(step.text)))
                }
                if (handsOn == null) questions.add(Question(dish.key, step.id, Kind.HANDS_ON))
                if (minutes != null && handsOn != null) {
                    steps.add(
                        CookPlan.Step(
                            id = "${dish.key}/${step.id}",
                            minutes = minutes,
                            handsOn = handsOn,
                            after = doc.waits(index).map { "${dish.key}/$it" },
                            equipment = step.equipment,
                            dish = doc.title,
                        ),
                    )
                }
            }
        }
        return Outcome(if (questions.isEmpty()) steps else emptyList(), questions)
    }
}
