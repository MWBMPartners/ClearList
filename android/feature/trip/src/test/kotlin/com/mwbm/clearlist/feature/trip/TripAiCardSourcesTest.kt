package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The AI suggestions' words and identifiers on the trip screens against the Swift they come from (AI trips A2:
 * ViewsTripAIDraftCard.swift, UtilitiesTripAIText.swift), so a change on iOS fails here until Android follows: each `strings.xml` copy
 * of a `TripAIText` word (and the constant in `:core:network` it duplicates), each accessibility identifier (every one is in the Swift
 * and in a testTag here), and the rules the card keeps by construction: plain text, 48 dp targets, and a placement that never reads the
 * list's scroll state. The words of `:core:network` are pinned against the Swift by its own `TripAiSourcesTest`.
 */
class TripAiCardSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }
    private val words: String by lazy { IosSources.swift("UtilitiesTripAIText.swift") }
    private val card: String by lazy { IosSources.swift("ViewsTripAIDraftCard.swift") }

    private fun kotlin(file: String): String = File("src/main/kotlin/com/mwbm/clearlist/feature/trip/$file").readText()

    private val aiSources = listOf("TripAi.kt", "TripAiCard.kt", "TripAiDraftRow.kt", "TripAiEditSheet.kt")

    /** `strings.xml` name → the Swift constant and the Kotlin constant (`:core:network`) it copies. */
    private val table =
        listOf(
            Triple("trip_ai_suggestion", "aiSuggestion", TripAiText.AI_SUGGESTION),
            Triple("trip_ai_not_confirmed", "notConfirmed", TripAiText.NOT_CONFIRMED),
            Triple("trip_ai_opening_hours", "openingHoursNotChecked", TripAiText.OPENING_HOURS_NOT_CHECKED),
            Triple("trip_ai_needs_checking", "needsChecking", TripAiText.NEEDS_CHECKING),
            Triple("trip_ai_idea", "ideaLabel", TripAiText.IDEA_LABEL),
            Triple("trip_ai_accept", "accept", TripAiText.ACCEPT),
            Triple("trip_ai_edit", "edit", TripAiText.EDIT),
            Triple("trip_ai_discard", "discard", TripAiText.DISCARD),
            Triple("trip_ai_ask_vote", "askGroupToVote", TripAiText.ASK_GROUP_TO_VOTE),
            Triple("trip_ai_close_voting", "closeVoting", TripAiText.CLOSE_VOTING),
            Triple("trip_ai_interested", "interested", TripAiText.INTERESTED),
            Triple("trip_ai_not_for_me", "notForMe", TripAiText.NOT_FOR_ME),
            Triple("trip_ai_accept_day", "acceptDay", TripAiText.ACCEPT_DAY),
            Triple("trip_ai_discard_remaining", "discardRemaining", TripAiText.DISCARD_REMAINING),
            Triple("trip_ai_undo_discard", "undoDiscard", TripAiText.UNDO_DISCARD),
            Triple("trip_ai_accept_anyway", "acceptAnyway", TripAiText.ACCEPT_ANYWAY),
            Triple("trip_ai_checks_title", "checksNeededTitle", TripAiText.CHECKS_NEEDED_TITLE),
            Triple("trip_ai_checks_body", "checksNeededBody", TripAiText.CHECKS_NEEDED_BODY),
            Triple("trip_ai_suggestions", "aiSuggestions", TripAiText.AI_SUGGESTIONS),
            Triple("trip_ai_your_vote", "yourVote", TripAiText.YOUR_VOTE),
            Triple("trip_ai_couldnt_decide", "couldntDecide", TripAiText.COULDNT_DECIDE),
            Triple("trip_ai_ok", "ok", TripAiText.OK),
            Triple("trip_ai_cancel", "cancel", TripAiText.CANCEL),
            Triple("trip_ai_edit_title", "editTitle", TripAiText.EDIT_TITLE),
            Triple("trip_ai_save", "save", TripAiText.SAVE),
            Triple("trip_ai_field_name", "fieldName", TripAiText.FIELD_NAME),
            Triple("trip_ai_field_stop", "fieldStop", TripAiText.FIELD_STOP),
            Triple("trip_ai_field_day", "fieldDay", TripAiText.FIELD_DAY),
            Triple("trip_ai_no_day", "noDay", TripAiText.NO_DAY),
            Triple("trip_ai_field_timed", "fieldTimed", TripAiText.FIELD_TIMED),
            Triple("trip_ai_field_starts", "fieldStarts", TripAiText.FIELD_STARTS),
            Triple("trip_ai_field_ends", "fieldEnds", TripAiText.FIELD_ENDS),
            Triple("trip_ai_field_travel", "fieldTravel", TripAiText.FIELD_TRAVEL),
            Triple("trip_ai_edit_note", "editNote", TripAiText.EDIT_NOTE),
            Triple("trip_ai_problem_name", "problemName", TripAiText.PROBLEM_NAME),
            Triple("trip_ai_problem_ends", "problemEnds", TripAiText.PROBLEM_ENDS),
            Triple("trip_ai_problem_long", "problemLong", TripAiText.PROBLEM_LONG),
            Triple("trip_ai_problem_day", "problemDay", TripAiText.PROBLEM_DAY),
        )

    @Test
    fun `every word the screens show is the one iOS shows`() {
        for ((name, swift, constant) in table) {
            val literal = Regex("""static let $swift = "((?:[^"\\])*)"""").find(words)?.groupValues?.get(1)
            assertEquals("TripAIText.$swift in the Swift", constant, literal)
            assertEquals(name, constant, strings[name])
        }
        // The travel modes, by id (iOS `travelMode`).
        for ((id, name) in listOf(
            "walk" to "trip_ai_travel_walk",
            "drive" to "trip_ai_travel_drive",
            "transit" to "trip_ai_travel_transit",
        )) {
            assertEquals(name, TripAiText.travelMode(id), strings[name])
        }
        // Every word of the card that iOS has as a constant is here: no string of this family is left over.
        val named = table.map { it.first }.toSet() + setOf("trip_ai_travel_walk", "trip_ai_travel_drive", "trip_ai_travel_transit")
        assertEquals(named, strings.keys.filter { it.startsWith("trip_ai_") }.toSet())
        // `notConfirmed` is spoken inside the card's label by TripAiText.cardLabel; the string is kept for the pin and the screens' words.
        assertTrue("trip_ai_not_confirmed" in strings)
    }

    @Test
    fun `every identifier of the card is a test tag here`() {
        // `trip-ai-card-\(uuid)` is `trip-ai-card-$uuid`; the vote's `\(value.rawValue)` is `${value.raw}`.
        val swift =
            Regex(""""(trip-ai-[a-z-]+(?:\\\((?:uuid|value\.rawValue)\)[a-z-]*)*)"""")
                .findAll(card)
                .map { it.groupValues[1].replace("\\(uuid)", "\$uuid").replace("\\(value.rawValue)", "\${value.raw}") }
                .toSet()
        assertTrue("found ${swift.size} identifiers: $swift", swift.size >= 12)
        val source = (aiSources + "TripAiCard.kt").joinToString("\n") { kotlin(it) }
        for (id in swift) assertTrue("$id is a testTag", "\"$id\"" in source)
        // The edit sheet's, which iOS names on the fields.
        for (id in listOf("trip-ai-edit-name", "trip-ai-edit-day", "trip-ai-edit-timed", "trip-ai-edit-problem", "trip-ai-edit-save")) {
            assertTrue("iOS names $id", "\"$id\"" in card)
            assertTrue("$id is a testTag", "\"$id\"" in source)
        }
    }

    @Test
    fun `names places and reasons are drawn as plain text`() {
        val code = aiSources.joinToString("\n") { kotlin(it) }
        // The card draws the server's strings through BasicText(String): nothing parses markup or makes a link of them.
        for (shown in listOf("BasicText(draft.name,", "BasicText(draft.reason,")) assertTrue(shown, shown in kotlin("TripAiCard.kt"))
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
            assertFalse("$markup in the AI card's code", markup in code)
        }
    }

    @Test
    fun `every control is a 48 dp target`() {
        val button = kotlin("TripAiCard.kt")
        assertTrue(".heightIn(min = MinTouch)" in button && ".widthIn(min = MinTouch)" in button)
        // iOS: `frame(minHeight: 44)` on every action.
        assertTrue("minHeight: 44" in card)
    }

    @Test
    fun `the drafts' placement never reads the list's scroll state`() {
        // The agenda's All view went into a layout loop on iOS when a card changed height under a pinned header: state written by the
        // scroll and read by a body that worked out the drafts' placement. Here the placement is worked out in a remember keyed on the
        // drafts and plans, and nothing that draws or places a draft reads the list's state.
        val agenda = kotlin("StopAgendaScreen.kt")
        assertTrue(
            "agendaRows runs inside a remember",
            Regex("""remember\([^)]*\) \{\s*agendaRows\(""").containsMatchIn(agenda),
        )
        val rows = agenda.substringAfter("private fun agendaRows(").substringBefore("\n/**")
        for (scroll in listOf("listState", "firstVisibleItemIndex", "LazyListState", "dayInView", "ideasAtTop")) {
            assertFalse("agendaRows reads $scroll", scroll in rows)
        }
        for (file in aiSources) {
            val code = kotlin(file)
            for (scroll in listOf("rememberLazyListState", "LazyListState", "firstVisibleItemIndex", "snapshotFlow", "dayInView")) {
                assertFalse("$file reads $scroll", scroll in code)
            }
        }
        val day = kotlin("TripDayScreen.kt")
        assertTrue("the day page works its rows out in a remember", "remember(plans, drafts, day) { TripAiPlacement.rows(" in day)
        // Nothing in the stop agenda's draft code takes the list's state into the placement: only the plans, drafts and view.
        assertTrue("remember(state.ai.state, node.id) { state.ai.drafts(node.id) }" in agenda)
    }
}
