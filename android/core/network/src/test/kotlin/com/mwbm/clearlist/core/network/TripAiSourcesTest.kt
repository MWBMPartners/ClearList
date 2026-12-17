package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.network.TripAiFixtures.draftId
import com.mwbm.clearlist.testing.iossources.IosSources
import java.lang.reflect.Modifier
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The AI trip words, keys and numbers against the Swift they come from (AI trips A1: UtilitiesTripAIText.swift,
 * ServicesTripAIWire.swift, ServicesTripAIClient.swift, ServicesTripAIStore.swift), so a change on iOS fails here until Android
 * follows: every word of `TripAIText` (each constant, each word by id, each refusal), the 13 and 27 keys of the contract, the
 * taxonomy, the preference bounds, the paths, the timeouts and the polling intervals.
 */
class TripAiSourcesTest {
    private val text: String by lazy { IosSources.swift("UtilitiesTripAIText.swift") }
    private val wire: String by lazy { IosSources.swift("ServicesTripAIWire.swift") }
    private val client: String by lazy { IosSources.swift("ServicesTripAIClient.swift") }
    private val store: String by lazy { IosSources.swift("ServicesTripAIStore.swift") }

    private fun swiftLiteral(literal: String): String {
        assertTrue('\\' !in literal, "a Swift escape in $literal: pin it by hand")
        return literal
    }

    private fun snake(camel: String): String = camel.replace(Regex("([A-Z])")) { "_${it.value}" }.uppercase()

    /** The body of `static func <name>` up to the next 4-space-indented declaration. */
    private fun body(
        source: String,
        name: String,
    ): String {
        val start = source.indexOf("static func $name(")
        assertTrue(start >= 0, "no static func $name")
        val next = Regex("\n    (static|// MARK)").find(source, start + 10)?.range?.first ?: source.length
        return source.substring(start, next)
    }

    private val cases = Regex("""case ((?:"[^"]*"(?:,\s*)?)+):\s*return\s+"((?:[^"\\])*)"""")

    private fun ids(list: String): List<String> = Regex("\"([^\"]*)\"").findAll(list).map { it.groupValues[1] }.toList()

    // The words

    @Test
    fun `every constant word is the one iOS shows`() {
        val constants = Regex("""^    static let (\w+) = "((?:[^"\\])*)"$""", RegexOption.MULTILINE).findAll(text).toList()
        assertTrue(constants.size > 60, "found ${constants.size} constants")
        val fields = TripAiText::class.java.declaredFields.filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
        for (match in constants) {
            val (name, literal) = match.destructured
            swiftLiteral(literal)
            val field = fields.firstOrNull { it.name == snake(name) }
            assertTrue(field != null, "TripAiText has no ${snake(name)} for $name")
            assertEquals(literal, field.get(null), name)
        }
        assertEquals(constants.size, fields.size, "Kotlin has a word iOS doesn't")
    }

    private fun pin(
        function: String,
        words: (String) -> String,
        default: String? = null,
    ) {
        val source = body(text, function)
        val pairs = cases.findAll(source).toList()
        assertTrue(pairs.isNotEmpty(), function)
        for (match in pairs) for (id in ids(match.groupValues[1])) assertEquals(match.groupValues[2], words(id), "$function($id)")
        if (default != null) {
            assertTrue("default: return \"$default\"" in source || "default: return id" in source, "$function default")
            assertEquals(default, words("zzz-unknown"), "$function(unknown)")
        }
    }

    @Test
    fun `words by id are the ones iOS shows`() {
        pin("interest", TripAiText::interest)
        pin("avoid", TripAiText::avoid)
        pin("transport", TripAiText::transport)
        pin("pace", TripAiText::pace)
        pin("budget", TripAiText::budget)
        pin("conflictReason", TripAiText::conflictReason, "can't be accepted")
        pin("travelMode", TripAiText::travelMode)
        assertEquals("Zzz", TripAiText.travelMode("zzz"))
        pin("runError", TripAiText::runError, "Something went wrong. Try again.")
        pin("stage", TripAiText::stage, "Getting started")
        // An id nobody knows is shown as words, as Swift's `capitalized` does.
        assertEquals("Long Walks", TripAiText.interest("long_walks"))
        assertEquals("Zzz", TripAiText.pace("zzz"))
        assertEquals("Getting started", TripAiText.stage(null))
        assertEquals("Something went wrong. Try again.", TripAiText.runError(null))
    }

    @Test
    fun `sentences with names and numbers are the ones iOS shows`() {
        assertTrue("\"\\(name) is generating suggestions\"" in text)
        assertEquals("Sam is generating suggestions", TripAiText.someoneIsGenerating("Sam"))
        assertTrue("\"\\(interested) interested · \\(notInterested) not for me · \\(notVoted) haven't voted\"" in text)
        assertEquals("2 interested · 1 not for me · 3 haven't voted", TripAiText.tallies(2, 1, 3))
        assertTrue("\"Accepted by \\(name)\"" in text)
        assertEquals("Accepted by Sam", TripAiText.accepted("Sam"))
        assertTrue("\"Discarded: \\(name)\"" in text)
        assertEquals("Discarded: Louvre", TripAiText.discardedName("Louvre"))
        assertTrue("\"\\(aiSuggestion), \\(name), \\(time ?? ideaLabel), \\(notConfirmed)\"" in text)
        assertEquals("AI suggestion, Louvre, Idea, not confirmed", TripAiText.cardLabel("Louvre", null))
        assertEquals("AI suggestion, Louvre, 09:00, not confirmed", TripAiText.cardLabel("Louvre", "09:00"))
        assertTrue("\"About \\(minutes) min \\(word)\"" in text && "\"\\(base), estimated at \\($0)\"" in text)
        assertEquals("About 12 min walk", TripAiText.travelEstimate(12, "walk", null))
        assertEquals("About 12 min by transit, estimated at 09:00", TripAiText.travelEstimate(12, "transit", "09:00"))
        assertEquals("About 5 min drive", TripAiText.travelEstimate(5, "drive", null))
        assertEquals("About 5 min ferry", TripAiText.travelEstimate(5, "ferry", null))
        assertTrue("\"\\(actor) \\(madeAdminPhrase(member))\"" in text && "\"\\(actor) \\(removedAdminPhrase(member))\"" in text)
        assertTrue("\"made \\(member) a trip admin\"" in text && "\"removed \\(member) as a trip admin\"" in text)
        assertEquals("made Sam a trip admin", TripAiText.madeAdminPhrase("Sam"))
        assertEquals("removed Sam as a trip admin", TripAiText.removedAdminPhrase("Sam"))
        assertTrue("\"Make \\(name) a Trip Admin?\"" in text && "\"Remove \\(name) as Trip Admin?\"" in text)
        assertEquals("Make Jo a Trip Admin?", TripAiText.makeAdminTitle("Jo"))
        assertEquals("Remove Jo as Trip Admin?", TripAiText.removeAdminTitle("Jo"))
        assertTrue("\"This trip has \\(days) days. Choose up to 7, or pick days.\"" in text)
        assertEquals("This trip has 9 days. Choose up to 7, or pick days.", TripAiText.scopeWholeTripTooLong(9))
        assertTrue("\"\\(minutes) min\"" in text)
        assertEquals("45 min", TripAiText.walkMinutes(45))
        assertTrue("count == 1 ? \"1 suggestion is ready\" : \"\\(count) suggestions are ready\"" in text)
        assertEquals("1 suggestion is ready", TripAiText.suggestionsReady(1))
        assertEquals("0 suggestions are ready", TripAiText.suggestionsReady(0))
        assertEquals("5 suggestions are ready", TripAiText.suggestionsReady(5))
        // `hour(_:locale:)` is the hour and minute skeleton in UTC: the reader's short time of that whole hour.
        assertTrue(".hour().minute()" in body(text, "hour"))

        fun plain(text: String) = text.replace('\u202f', ' ').replace('\u00a0', ' ')
        assertEquals("9:00 AM", plain(TripAiText.hour(9, Locale.US)))
        assertEquals("8:00 PM", plain(TripAiText.hour(20, Locale.US)))
        assertEquals("09:00", TripAiText.hour(9, Locale.UK))
        assertEquals("23:00", TripAiText.hour(23, Locale.UK))
        assertEquals("Jo made Sam a trip admin", TripAiText.madeAdmin("Jo", "Sam"))
        assertEquals("Jo removed Sam as a trip admin", TripAiText.removedAdmin("Jo", "Sam"))
    }

    @Test
    fun `every refusal says what iOS says`() {
        val messages =
            listOf(
                TripAiError.Unavailable to "Itinerary suggestions aren't available yet.",
                TripAiError.Forbidden to "You're not on this trip any more.",
                TripAiError.NotMember to "You're not on this trip any more.",
                TripAiError.AccountUnavailable to "This account can't use itinerary suggestions right now.",
                TripAiError.AdminsOnly to "Only trip admins can do this.",
                TripAiError.RevisionChanged to "Someone changed this suggestion. Check the latest version.",
                TripAiError.NotSuggested to "This suggestion has already been decided.",
                TripAiError.PollClosed to "Voting on this suggestion is closed.",
                TripAiError.LocalDraft to "Only shared trips can vote on suggestions.",
                TripAiError.NotRestorable to "This suggestion can't be restored any more.",
                TripAiError.Owner to "The trip owner is always an admin.",
                TripAiError.TooMany to "This trip has too many suggestions; discard some first.",
                TripAiError.ConsentRequired to "Permission to share this trip has ended. Start again to continue.",
                TripAiError.RunActive(null) to "Someone else is already generating suggestions for this trip.",
                TripAiError.Conflict(emptyList()) to "These suggestions can't be accepted.",
                TripAiError.Conflict(listOf(TripAiConflict(draftId, "overlap"))) to "Some suggestions can't be accepted.",
                TripAiError.TripChanged to "The trip changed. Try again.",
                TripAiError.ScopeInvalid(null) to "Check the stops and days you chose.",
                TripAiError.TripIncomplete(emptyList()) to "Check the stops and days you chose.",
                TripAiError.ChecksRequired(emptyList()) to "Some details aren't checked yet.",
                TripAiError.RateLimited(null) to "You've reached the limit for now. Try again later.",
                TripAiError.GenerationUnavailable(null) to "Itinerary suggestions aren't available right now.",
                TripAiError.BudgetExhausted(null) to "Itinerary suggestions are busy today. Try again tomorrow.",
                TripAiError.Unauthorized to "Sign in to use itinerary suggestions.",
                TripAiError.Offline to "You're offline. Suggestions need a connection.",
                TripAiError.InvalidRequest to "Something went wrong. Try again.",
                TripAiError.Server(500) to "Something went wrong. Try again.",
                TripAiError.MalformedReply to "Something went wrong. Try again.",
                TripAiError.Unknown(418, null) to "Something went wrong. Try again.",
            )
        val source = body(text, "message")
        for ((error, words) in messages) {
            assertEquals(words, error.message, error.toString())
            val swift = "\"$words\""
            assertTrue(swift in source || swift in text, "iOS has no \"$words\"")
        }
    }

    // The contract's keys, numbers and paths

    private fun swiftList(
        source: String,
        declaration: String,
    ): List<String> {
        val start = source.indexOf(declaration)
        assertTrue(start >= 0, declaration)
        val open = source.indexOf('[', start)
        val close = source.indexOf(']', open)
        return ids(source.substring(open, close))
    }

    @Test
    fun `the contract's keys and taxonomy are iOS's`() {
        assertEquals(swiftList(wire, "static let keys = [\n        \"id\""), TripAiSuggestion.KEYS)
        assertEquals(swiftList(wire, "static let keys = [\n        \"tripId\""), TripAiState.KEYS)
        assertEquals(swiftList(wire, "static let interests ="), TripAiTaxonomy.interests)
        assertEquals(swiftList(wire, "static let avoids ="), TripAiTaxonomy.avoids)
        assertEquals(swiftList(wire, "static let transports ="), TripAiTaxonomy.transports)
        assertEquals(swiftList(wire, "static let paces ="), TripAiTaxonomy.paces)
        assertEquals(swiftList(wire, "static let budgets ="), TripAiTaxonomy.budgets)
        assertEquals(swiftList(wire, "static let travelModes ="), TripAiTaxonomy.travelModes)
        for ((swift, kotlin) in listOf(
            "maxScopeStops" to TripAiTaxonomy.MAX_SCOPE_STOPS,
            "maxScopeDays" to TripAiTaxonomy.MAX_SCOPE_DAYS,
            "maxAcceptBatch" to TripAiTaxonomy.MAX_ACCEPT_BATCH,
            "maxDiscardBatch" to TripAiTaxonomy.MAX_DISCARD_BATCH,
            "maxReplaceIDs" to TripAiTaxonomy.MAX_REPLACE_IDS,
        )) {
            assertTrue("static let $swift = $kotlin\n" in wire, swift)
        }
    }

    @Test
    fun `the preference bounds are iOS's`() {
        for (bound in listOf(
            "distinct(interests, within: TripAITaxonomy.interests, 1...7)",
            "distinct(transport, within: TripAITaxonomy.transports, 1...4)",
            "(6...20).contains(startHour) && (startHour + 2...23).contains(endHour)",
            "(0...240).contains(maxWalkMinutes) && maxWalkMinutes % 15 == 0",
            "distinct(avoid, within: TripAITaxonomy.avoids, 0...5)",
        )) {
            assertTrue(bound in wire, bound)
        }
        val ok = TripAiPreferences(listOf("food"), listOf("walk"), "relaxed", "low", 6, 8, 0, emptyList())
        assertTrue(ok.isValid && !ok.copy(startHour = 5).isValid && !ok.copy(startHour = 21).isValid && !ok.copy(endHour = 7).isValid)
        assertTrue(ok.copy(startHour = 20, endHour = 23).isValid && !ok.copy(endHour = 24).isValid)
        assertTrue(ok.copy(maxWalkMinutes = 240).isValid && !ok.copy(maxWalkMinutes = 255).isValid)
        assertTrue(ok.copy(interests = TripAiTaxonomy.interests).isValid && !ok.copy(interests = TripAiTaxonomy.interests + "x").isValid)
        assertTrue(ok.copy(avoid = TripAiTaxonomy.avoids).isValid && !ok.copy(avoid = TripAiTaxonomy.avoids + "crowds").isValid)
    }

    @Test
    fun `paths timeouts and polling are iOS's`() {
        for ((swift, kotlin) in listOf(
            "statePath" to TripAiWire.STATE_PATH,
            "votePath" to TripAiWire.VOTE_PATH,
            "pollPath" to TripAiWire.POLL_PATH,
            "discardPath" to TripAiWire.DISCARD_PATH,
            "restorePath" to TripAiWire.RESTORE_PATH,
            "revokePath" to TripAiWire.REVOKE_PATH,
            "adminPath" to TripAiWire.ADMIN_PATH,
            "edgePath" to TripAiWire.EDGE_PATH,
            "zeroID" to TripAiWire.ZERO_ID,
        )) {
            assertTrue("static let $swift = \"$kotlin\"" in wire, swift)
        }
        assertTrue("rpcTimeout: TimeInterval = 30" in client && "edgeTimeout: TimeInterval = 45" in client)
        assertEquals(30, TripAiClient.RPC_TIMEOUT.inWholeSeconds)
        assertEquals(45, TripAiClient.EDGE_TIMEOUT.inWholeSeconds)
        assertTrue("static let active: Duration = .seconds(30)" in store && "static let idle: Duration = .seconds(120)" in store)
        // The Edge function's and the RPCs' refusals are read by `code` and `hint`, never `error`.
        for (code in listOf(
            "invalid_body",
            "body_too_large",
            "consent_required",
            "run_active",
            "conflict",
            "trip_changed",
            "scope_invalid",
            "trip_incomplete",
            "checks_required",
            "rate_limited",
            "generation_unavailable",
            "budget_exhausted",
        )) {
            assertTrue("case \"$code\"" in wire, code)
        }
    }
}
