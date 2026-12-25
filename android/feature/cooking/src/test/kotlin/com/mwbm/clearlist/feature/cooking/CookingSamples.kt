package com.mwbm.clearlist.feature.cooking

import com.mwbm.clearlist.core.featureslogic.CookAnchor
import com.mwbm.clearlist.core.featureslogic.CookClock
import com.mwbm.clearlist.core.featureslogic.CookDraft
import com.mwbm.clearlist.core.featureslogic.CookEvent
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookSessionState
import com.mwbm.clearlist.core.featureslogic.CookingDish
import com.mwbm.clearlist.core.featureslogic.RecipeDocument

/** Made-up dishes and sessions. Times are in UTC (the tests set the zone), from 18:00. */
internal object CookingSamples {
    const val NOW = 1_800_000_000L - 1_800_000_000L % 86_400 + 18 * 3600

    val pasta =
        CookingDish(
            RecipeDocument(
                title = "Tomato pasta",
                servings = 2,
                ingredients = listOf(RecipeDocument.Ingredient.reading("200 g spaghetti", id = "i1")),
                steps =
                    listOf(
                        RecipeDocument.Step(
                            id = "s2",
                            text = "Simmer the sauce, stirring now and then.",
                            minutes = 10,
                            handsOn = true,
                            equipment = listOf("hob"),
                        ),
                        RecipeDocument.Step(id = "s3", text = "Leave it to rest.", minutes = 5, handsOn = false),
                    ),
            ),
            servings = 4,
        )

    val bread =
        CookingDish(
            RecipeDocument(
                title = "Garlic bread",
                steps =
                    listOf(
                        RecipeDocument.Step(id = "s1", text = "Butter the bread.", minutes = 4, handsOn = true),
                        RecipeDocument.Step(
                            id = "s2",
                            text = "Bake until golden. Use 12 minutes.",
                            equipment = listOf("oven"),
                        ),
                    ),
            ),
        )

    /** Words with their own times, as a saved recipe has them: what step by step cooks from. */
    val soup =
        CookingDish(
            RecipeDocument(
                title = "Tomato soup",
                steps =
                    listOf(
                        "Chop the onion and garlic.",
                        "Simmer the tomatoes for 10 minutes.",
                        "Blend until smooth.",
                        "Simmer for 12 to 15 minutes, stirring.",
                        "Season and serve.",
                    ).mapIndexed { index, text -> RecipeDocument.Step(id = "s${index + 1}", text = text) },
            ),
        )

    fun stepByStep(
        shown: String = "a/s2",
        events: List<CookEvent> = emptyList(),
    ): CookSessionState {
        val payload = CookPayload.stepByStep(listOf(soup))
        return CookSessionState(
            payload = payload,
            startedAt = NOW,
            cooks = listOf("me"),
            me = "me",
            anchor = CookAnchor(NOW, CookClock(NOW, 0, "a")),
            events = events,
            shown = shown,
        )
    }

    fun draft(
        dishes: List<CookingDish> = listOf(pasta),
        cooks: List<String> = listOf("me"),
    ) = CookDraft.of(dishes, emptyMap(), null, NOW, cooks)

    fun alone(dishes: List<CookingDish> = listOf(pasta)): CookSessionState =
        CookSessionState(
            payload = CookPayload.make(dishes, serveAt = NOW + 3600),
            startedAt = NOW,
            cooks = listOf("me"),
            me = "me",
            anchor = CookAnchor(NOW, CookClock(NOW, 0, "a")),
        )

    /** Two cooking: Sam has the second step going. */
    fun together(canTap: Boolean = true): CookSessionState {
        val free =
            pasta.copy(
                document = pasta.document.copy(steps = pasta.document.steps.map { it.copy(after = emptyList(), handsOn = true) }),
            )
        return alone(listOf(free)).copy(
            cooks = listOf("me", "sam"),
            names = mapOf("sam" to "Sam"),
            projectId = "11111111-1111-4111-8111-111111111111",
            sessionId = "session",
            canTap = canTap,
            events = listOf(CookEvent("x", "started", "a/s3", NOW - 60, "sam", 1)),
        )
    }
}
