package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * The Suggest Itinerary sheet's words, identifiers, intervals and bounds against the Swift they come from (AI trips A3:
 * ViewsTripAISheet.swift, ServicesTripAISheetModel.swift, UtilitiesTripAISheet.swift, UtilitiesTripAIText.swift), so a change on iOS
 * fails here until Android follows: each `strings.xml` copy of a `TripAIText` word (and the constant in `:core:network` it duplicates),
 * every accessibility identifier (each is in the Swift and a testTag here), the polling intervals, the form's bounds, and the rules
 * the sheet keeps by construction (plain text, 48 dp targets).
 */
class TripAiSheetSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }
    private val words: String by lazy { IosSources.swift("UtilitiesTripAIText.swift") }
    private val view: String by lazy { IosSources.swift("ViewsTripAISheet.swift") }
    private val model: String by lazy { IosSources.swift("ServicesTripAISheetModel.swift") }
    private val rules: String by lazy { IosSources.swift("UtilitiesTripAISheet.swift") }

    private fun kotlin(file: String): String = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/$file").readText()

    /** `strings.xml` name, the Swift constant and the Kotlin constant (`:core:network`) it copies. */
    private val table =
        listOf(
            Triple("ai_sheet_generate", "generate", TripAiText.GENERATE),
            Triple("ai_sheet_title", "sheetTitle", TripAiText.SHEET_TITLE),
            Triple("ai_sheet_next", "next", TripAiText.NEXT),
            Triple("ai_sheet_done", "done", TripAiText.DONE),
            Triple("ai_sheet_start", "startGenerating", TripAiText.START_GENERATING),
            Triple("ai_sheet_scope_title", "scopeTitle", TripAiText.SCOPE_TITLE),
            Triple("ai_sheet_scope_whole_trip", "scopeWholeTrip", TripAiText.SCOPE_WHOLE_TRIP),
            Triple("ai_sheet_scope_this_stop", "scopeThisStop", TripAiText.SCOPE_THIS_STOP),
            Triple("ai_sheet_scope_this_day", "scopeThisDay", TripAiText.SCOPE_THIS_DAY),
            Triple("ai_sheet_scope_selected_days", "scopeSelectedDays", TripAiText.SCOPE_SELECTED_DAYS),
            Triple("ai_sheet_scope_day_prompt", "scopeDayPrompt", TripAiText.SCOPE_DAY_PROMPT),
            Triple("ai_sheet_scope_days_header", "scopeDaysHeader", TripAiText.SCOPE_DAYS_HEADER),
            Triple("ai_sheet_scope_too_many_days", "scopeTooManyDays", TripAiText.SCOPE_TOO_MANY_DAYS),
            Triple("ai_sheet_waiting_to_sync", "waitingToSync", TripAiText.WAITING_TO_SYNC),
            Triple("ai_sheet_syncing_note", "syncingNote", TripAiText.SYNCING_NOTE),
            Triple("ai_sheet_fix_stops_title", "fixStopsTitle", TripAiText.FIX_STOPS_TITLE),
            Triple("ai_sheet_fix_stops_detail", "fixStopsDetail", TripAiText.FIX_STOPS_DETAIL),
            Triple("ai_sheet_fix_stop", "fixStop", TripAiText.FIX_STOP),
            Triple("ai_sheet_consent_title", "consentTitle", TripAiText.CONSENT_TITLE),
            Triple("ai_sheet_consent_body", "consentBody", TripAiText.CONSENT_BODY),
            Triple("ai_sheet_consent_shared_note", "consentSharedNote", TripAiText.CONSENT_SHARED_NOTE),
            Triple("ai_sheet_consent_retention", "consentRetention", TripAiText.CONSENT_RETENTION),
            Triple("ai_sheet_view_data", "viewDataShared", TripAiText.VIEW_DATA_SHARED),
            Triple("ai_sheet_allow_once", "allowOnce", TripAiText.ALLOW_ONCE),
            Triple("ai_sheet_always_allow", "alwaysAllow", TripAiText.ALWAYS_ALLOW),
            Triple("ai_sheet_preview_title", "consentPreviewTitle", TripAiText.CONSENT_PREVIEW_TITLE),
            Triple("ai_sheet_preview_note", "consentPreviewNote", TripAiText.CONSENT_PREVIEW_NOTE),
            Triple("ai_sheet_preview_trip", "consentPreviewTrip", TripAiText.CONSENT_PREVIEW_TRIP),
            Triple("ai_sheet_preview_stop", "consentPreviewStop", TripAiText.CONSENT_PREVIEW_STOP),
            Triple("ai_sheet_preview_plan", "consentPreviewPlan", TripAiText.CONSENT_PREVIEW_PLAN),
            Triple("ai_sheet_preview_empty", "consentPreviewEmpty", TripAiText.CONSENT_PREVIEW_EMPTY),
            Triple("ai_sheet_q_interests", "questionsInterests", TripAiText.QUESTIONS_INTERESTS),
            Triple("ai_sheet_q_transport", "questionsTransport", TripAiText.QUESTIONS_TRANSPORT),
            Triple("ai_sheet_q_pace", "questionsPace", TripAiText.QUESTIONS_PACE),
            Triple("ai_sheet_q_budget", "questionsBudget", TripAiText.QUESTIONS_BUDGET),
            Triple("ai_sheet_q_hours", "questionsHours", TripAiText.QUESTIONS_HOURS),
            Triple("ai_sheet_q_hours_start", "questionsHoursStart", TripAiText.QUESTIONS_HOURS_START),
            Triple("ai_sheet_q_hours_end", "questionsHoursEnd", TripAiText.QUESTIONS_HOURS_END),
            Triple("ai_sheet_q_walking", "questionsWalking", TripAiText.QUESTIONS_WALKING),
            Triple("ai_sheet_q_walk_none", "questionsWalkNone", TripAiText.QUESTIONS_WALK_NONE),
            Triple("ai_sheet_q_avoid", "questionsAvoid", TripAiText.QUESTIONS_AVOID),
            Triple("ai_sheet_q_needs", "questionsNeeds", TripAiText.QUESTIONS_NEEDS),
            Triple("ai_sheet_q_need_interest", "questionsNeedInterest", TripAiText.QUESTIONS_NEED_INTEREST),
            Triple("ai_sheet_needs_children", "needsChildren", TripAiText.NEEDS_CHILDREN),
            Triple("ai_sheet_needs_step_free", "needsStepFree", TripAiText.NEEDS_STEP_FREE),
            Triple("ai_sheet_needs_meals", "needsMeals", TripAiText.NEEDS_MEALS),
            Triple("ai_sheet_replace", "replaceUnaccepted", TripAiText.REPLACE_UNACCEPTED),
            Triple("ai_sheet_replace_note", "replaceWouldReplace", TripAiText.REPLACE_WOULD_REPLACE),
            Triple("ai_sheet_cancel_generation", "cancelGeneration", TripAiText.CANCEL_GENERATION),
            Triple("ai_sheet_progress_note", "progressNote", TripAiText.PROGRESS_NOTE),
            Triple("ai_sheet_try_again", "tryAgainButton", TripAiText.TRY_AGAIN_BUTTON),
            Triple("ai_sheet_ready_note", "readyNote", TripAiText.READY_NOTE),
        )

    /** Words only Android has (a Back in the data preview's bar, what TalkBack says of a stage). */
    private val androidOnly = setOf("ai_sheet_back", "ai_sheet_stage_done", "ai_sheet_stage_current", "ai_sheet_stage_waiting")

    @Test
    fun `every word the sheet shows is the one iOS shows`() {
        for ((name, swift, constant) in table) {
            val literal = Regex("""static let $swift = "((?:[^"\\])*)"""").find(words)?.groupValues?.get(1)
            assertEquals("TripAIText.$swift in the Swift", constant, literal)
            assertEquals(name, constant, strings[name])
        }
        // No string of this family is left over.
        assertEquals(table.map { it.first }.toSet() + androidOnly, strings.keys.filter { it.startsWith("ai_sheet_") }.toSet())
    }

    @Test
    fun `every identifier of the sheet is a test tag here`() {
        // `trip-ai-scope-\(kind.rawValue)` is `trip-ai-scope-${kind.raw}`, and `\(id)`, `\(day)` and `\(stage)` are `$id`, `$day`, `$stage`.
        val swift =
            Regex(""""(trip-ai-[a-z-]+(?:\\\((?:kind\.rawValue|id|day|stage)\)[a-z-]*)*)"""")
                .findAll(view)
                .map {
                    it.groupValues[1]
                        .replace("\\(kind.rawValue)", "\${kind.raw}")
                        .replace("\\(id)", "\$id")
                        .replace("\\(day)", "\$day")
                        .replace("\\(stage)", "\$stage")
                }.toSet()
        assertTrue("found ${swift.size} identifiers: $swift", swift.size >= 20)
        // The sparkle (`trip-ai-generate`) is on the trip's toolbar, the rest in the sheet.
        val source = kotlin("TripAiSheet.kt") + kotlin("TripScreen.kt")
        for (id in swift) assertTrue("$id is a testTag", "\"$id\"" in source)
    }

    @Test
    fun `the sheet reads the state at iOS's intervals`() {
        assertTrue("static let progressInterval: Duration = .seconds(4)" in model)
        assertEquals(4.seconds, TripAiSheetModel.PROGRESS_INTERVAL)
        // The scope step looks at the trip's sync state every two seconds.
        assertTrue("try? await Task.sleep(for: .seconds(2))\n                model.refreshSync()" in view)
        assertEquals(2.seconds, TripAiSheetModel.SYNC_INTERVAL)
    }

    @Test
    fun `the progress stages and the form's bounds are iOS's`() {
        assertTrue("""["model", "places", "schedule", "publish"]""" in view)
        for (stage in listOf("model", "places", "schedule", "publish")) assertTrue(stage in kotlin("TripAiSheet.kt"))
        assertTrue("static let startHours = 6...20" in rules)
        assertTrue("static let walkSteps = Array(stride(from: 0, through: 240, by: 15))" in rules)
        assertTrue("static func endHours(after start: Int) -> ClosedRange<Int> { (start + 2)...23 }" in rules)
        assertTrue("avoid.count < 5" in rules)
        assertTrue("in: 0...240, step: 15" in view)
        // The Kotlin form: the same numbers.
        val logic =
            File("../../core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/TripAiSheet.kt").readText()
        assertTrue("START_HOURS: IntRange = 6..20" in logic && "(0..240 step 15)" in logic && "(start + 2)..23" in logic)
        assertTrue("MAX_AVOID: Int = 5" in logic)
    }

    @Test
    fun `names of stops places and plans are drawn as plain text`() {
        val code = kotlin("TripAiSheet.kt") + kotlin("TripAiSheetModel.kt")
        for (shown in listOf("BasicText(name,", "BasicText(row.title,", "BasicText(draft.name,")) assertTrue(shown, shown in code)
        for (markup in listOf(
            "AnnotatedString",
            "LinkAnnotation",
            "ClickableText",
            "Linkify",
            "fromHtml",
            "HtmlCompat",
            "AutoLink",
            "Markdown",
        )) {
            assertFalse("$markup in the sheet's code", markup in code)
        }
    }

    @Test
    fun `every control is a 48 dp target`() {
        val code = kotlin("TripAiSheet.kt")
        assertTrue(".heightIn(min = MinTouch)" in code && "size(MinTouch)" in code)
        // iOS: `frame(minHeight: 44)` on every row and button.
        assertTrue("minHeight: 44" in view)
    }

    @Test
    fun `closing the sheet cancels a questionnaire and leaves a run going`() {
        // iOS: Cancel abandons (during the consent or the questions) and Done only dismisses; nothing else cancels.
        assertTrue("await model.abandon()\n            dismiss()" in view)
        assertTrue("guard step == .questions || step == .consent, consentGiven, let id = runID else { return }" in model)
        val code = kotlin("TripAiSheetModel.kt")
        assertTrue("(step != TripAiSheetStep.QUESTIONS && step != TripAiSheetStep.CONSENT) || !consentGiven || id == null" in code)
    }
}
