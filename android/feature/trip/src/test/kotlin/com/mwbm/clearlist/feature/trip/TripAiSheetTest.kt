package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.featureslogic.TripAiAdminRules
import com.mwbm.clearlist.core.featureslogic.TripAiPreferenceDraft
import com.mwbm.clearlist.core.featureslogic.TripAiRegenerate
import com.mwbm.clearlist.core.featureslogic.TripAiScopeKind
import com.mwbm.clearlist.core.featureslogic.TripAiScopePlanner
import com.mwbm.clearlist.core.featureslogic.TripAiScopeProblem
import com.mwbm.clearlist.core.featureslogic.TripAiScopeResult
import com.mwbm.clearlist.core.featureslogic.TripAiSheetEntry
import com.mwbm.clearlist.core.featureslogic.TripAiSheetRules
import com.mwbm.clearlist.core.featureslogic.TripAiSheetStep
import com.mwbm.clearlist.core.featureslogic.TripAiSnapshot
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.TripAiConsent
import com.mwbm.clearlist.core.network.TripAiConsentMode
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiQuestions
import com.mwbm.clearlist.core.network.TripAiRun
import com.mwbm.clearlist.core.network.TripAiScope
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiTaxonomy
import com.mwbm.clearlist.core.network.TripAiText
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/**
 * The Suggest Itinerary sheet and the trip-admin rows (AI trips A3; iOS `TripAISheetTests`, ClearlistTests/TripAISheetTests.swift, under
 * the same names): the steps and what they send (over [FakeTripAi], which answers as the server does and logs every action with the
 * snapshot it was given), the scope rules, the question form's bounds, the wait for unsent changes, another admin's run, regenerating,
 * the admin actions by role, the activity entries and when the sparkle shows.
 */
class TripAiSheetTest {
    private val base: Instant = TripAiGallery.SERVER_TIME
    private val tripId = UUID.fromString("00000000-0000-4000-a000-000000000001")
    private val londonId = UUID.fromString("00000000-0000-4000-a000-000000000002")
    private val parisId = UUID.fromString("00000000-0000-4000-a000-000000000003")
    private val meId = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    private val samId = UUID.fromString("00000000-0000-4000-8000-0000000000bb")
    private val joId = UUID.fromString("00000000-0000-4000-8000-0000000000cc")
    private val runId = UUID.fromString("00000000-0000-4000-d000-000000000001")

    private fun lower(id: UUID): String = TripAiStamp.lower(id)

    private fun node(
        id: UUID,
        parent: UUID?,
        name: String,
        from: String? = null,
        to: String? = null,
    ) = TripAiSnapshot.Node(id, parent, name, if (from == null) null else "Europe/London", from, to ?: from, null)

    /** The trip with two stops: London 1-3 March and Paris 4-5 March 2027. */
    private val twoStops =
        listOf(
            node(tripId, null, "Spring"),
            node(londonId, tripId, "London", "2027-03-01", "2027-03-03"),
            node(parisId, tripId, "Paris", "2027-03-04", "2027-03-05"),
        )

    private fun planner(nodes: List<TripAiSnapshot.Node>) = TripAiScopePlanner(tripId, TripAiSnapshot.Snapshot(nodes, emptyList()))

    private fun run(
        status: String,
        mine: Boolean = true,
        stage: String? = null,
        by: UUID = meId,
        error: String? = null,
        consentUntil: Instant? = null,
        scope: TripAiScope? = null,
    ) = TripAiRun(
        id = runId,
        status = status,
        stage = stage,
        mine = mine,
        requestedBy = by,
        scope = scope,
        error = error,
        consentExpiresAt = if (mine) consentUntil else null,
        createdAt = base,
        updatedAt = base,
    )

    private fun draft(
        name: String,
        stop: UUID = londonId,
        day: String? = "2027-03-01",
        status: String = "suggested",
        at: Long = 0,
    ) = TripAiSuggestion(
        id = UUID.randomUUID(),
        listId = stop,
        name = name,
        dayDate = day,
        status = status,
        createdAt = base.plusSeconds(at),
    )

    private fun aiState(
        mode: TripAiMode = TripAiMode.LOCAL,
        always: Boolean = false,
        run: TripAiRun? = null,
        drafts: List<TripAiSuggestion> = emptyList(),
        available: Boolean = true,
        canManage: Boolean = true,
        owner: UUID = meId,
        admins: List<UUID> = emptyList(),
    ) = TripAiState(
        tripId = tripId,
        mode = mode,
        available = available,
        isOwner = owner == meId,
        canManage = canManage,
        ownerId = owner,
        adminIds = admins,
        memberCount = 4,
        consent = TripAiConsent(always, if (always) base else null),
        run = run,
        suggestions = drafts,
        serverTime = base,
    )

    private fun source(
        state: TripAiState,
        local: Boolean = state.mode == TripAiMode.LOCAL,
    ) = FakeTripAi(state).also { it.local = local }

    private fun model(
        source: FakeTripAi,
        nodes: List<TripAiSnapshot.Node> = twoStops,
        unsent: () -> Boolean = { false },
        names: Map<UUID, String> = emptyMap(),
        openedAt: UUID? = null,
    ) = TripAiSheetModel(
        tripId,
        openedAt,
        source,
        { TripAiSnapshot.Snapshot(nodes, emptyList()) },
        unsent,
        { names[it] },
        { base },
    )

    @Test
    fun `consent comes before questions`() =
        runTest {
            val source = source(aiState())
            val model = model(source)
            assertTrue(model.step == TripAiSheetStep.SCOPE && model.needsConsent)

            // The scope's Next only reaches the consent: nothing is sent yet, so no trip data has left.
            model.next()
            assertEquals(TripAiSheetStep.CONSENT, model.step)
            assertTrue(source.performed.isEmpty())

            // A consent is recorded first (with no trip data), then the questions go with the local trip.
            model.allow(TripAiConsentMode.ONCE)
            assertEquals(2, source.performed.size)
            assertEquals(TripAiAction.Consent(TripAiConsentMode.ONCE), source.performed[0])
            assertTrue(source.performed[1] is TripAiAction.Questions)
            // Only the questions took the snapshot (the store calls the closure for a local trip's takesSnapshot actions).
            assertFalse(TripAiAction.Consent(TripAiConsentMode.ONCE).takesSnapshot)
            assertEquals(1, source.snapshots.size)
            assertNotNull(source.snapshots[0])
            assertTrue(model.step == TripAiSheetStep.QUESTIONS && model.consentGiven)
            assertEquals(listOf("culture", "food", "history", "nature"), model.questions?.interests)
            // Generating cannot be asked from the scope or the consent.
            val early = model(source(aiState()).also { it.performed.clear() })
            early.generate()
            assertEquals(TripAiSheetStep.SCOPE, early.step)
        }

    @Test
    fun `allow once asks again for the next run`() =
        runTest {
            val now = base
            // No run, a finished run and an expired questionnaire: each needs a consent again.
            assertTrue(TripAiSheetStep.needsConsentStep(null, now))
            assertTrue(TripAiSheetStep.needsConsentStep(aiState(run = run("ready")), now))
            assertTrue(TripAiSheetStep.needsConsentStep(aiState(run = run("questions", consentUntil = base.minusSeconds(1))), now))
            // Someone else's questionnaire is no consent of this person's.
            assertTrue(TripAiSheetStep.needsConsentStep(aiState(run = run("questions", mine = false, by = samId)), now))
            // Only a questionnaire of their own with its consent in force skips it.
            assertFalse(TripAiSheetStep.needsConsentStep(aiState(run = run("questions", consentUntil = base.plusSeconds(60))), now))

            // After a run that was allowed once and finished, the next sheet shows the consent again.
            val source = source(aiState(run = run("ready")))
            val model = model(source)
            model.next()
            assertTrue(model.step == TripAiSheetStep.CONSENT && source.performed.isEmpty())
        }

    @Test
    fun `always allow skips consent until revoked`() =
        runTest {
            val source = source(aiState(always = true))
            val model = model(source)
            assertFalse(model.needsConsent)
            // Next goes straight to the questions: the consent is recorded quietly, as "always".
            model.next()
            assertEquals(TripAiSheetStep.QUESTIONS, model.step)
            assertEquals(TripAiAction.Consent(TripAiConsentMode.ALWAYS), source.performed[0])
            assertTrue(source.performed[1] is TripAiAction.Questions)

            // Revoking brings the consent step back.
            source.held.value = mapOf(tripId to aiState(always = true))
            val again = model(source)
            source.perform(TripAiAction.RevokeConsent, tripId) { null }
            source.held.value =
                mapOf(
                    tripId to
                        source.held.value
                            .getValue(tripId)
                            .copy(run = null),
                )
            assertTrue(again.needsConsent)
            again.next()
            assertEquals(TripAiSheetStep.CONSENT, again.step)
        }

    @Test
    fun `scope bodies for trip stop day and selected days`() {
        val plan = planner(twoStops)

        fun scope(
            kind: TripAiScopeKind,
            stop: UUID? = null,
            day: String? = null,
            selected: Set<String> = emptySet(),
        ): TripAiScope = (plan.resolve(kind, stop, day, selected) as TripAiScopeResult.Success).scope
        val whole = scope(TripAiScopeKind.WHOLE_TRIP)
        assertEquals(setOf(londonId, parisId), whole.listIds.toSet())
        assertEquals(listOf("2027-03-01", "2027-03-02", "2027-03-03", "2027-03-04", "2027-03-05"), whole.days)
        val stop = scope(TripAiScopeKind.THIS_STOP, stop = parisId)
        assertTrue(stop.listIds == listOf(parisId) && stop.days == listOf("2027-03-04", "2027-03-05"))
        val single = scope(TripAiScopeKind.THIS_DAY, day = "2027-03-02")
        assertTrue(single.listIds == listOf(londonId) && single.days == listOf("2027-03-02"))
        val picked = scope(TripAiScopeKind.SELECTED_DAYS, selected = setOf("2027-03-05", "2027-03-03"))
        assertEquals(setOf(londonId, parisId), picked.listIds.toSet())
        assertEquals(listOf("2027-03-03", "2027-03-05"), picked.days)
        // The wire form is lowercase ids and each day once.
        assertEquals(JsonArray(listOf(JsonPrimitive("2027-03-03"), JsonPrimitive("2027-03-05"))), picked.body["days"])

        // A stop with sub-stops plans through them; "This Stop" only offers on a stop.
        val soho = UUID.randomUUID()
        val kensington = UUID.randomUUID()
        val nested =
            planner(
                twoStops +
                    listOf(
                        node(soho, londonId, "Soho", "2027-03-01", "2027-03-01"),
                        node(kensington, londonId, "Kensington", "2027-03-02", "2027-03-03"),
                    ),
            )
        val london = (nested.resolve(TripAiScopeKind.THIS_STOP, londonId, null, emptySet()) as TripAiScopeResult.Success).scope
        assertEquals(setOf(soho, kensington), london.listIds.toSet())
        assertTrue(TripAiScopeKind.THIS_STOP !in plan.kinds(null) && TripAiScopeKind.THIS_STOP in plan.kinds(londonId))
    }

    @Test
    fun `more than seven days can't be chosen`() =
        runTest {
            val longTrip = listOf(node(tripId, null, "Long"), node(londonId, tripId, "London", "2027-03-01", "2027-03-08"))
            val long = planner(longTrip)
            assertTrue(long.tripDays.size == 8 && !long.wholeTripFits)
            assertEquals(
                TripAiScopeResult.Failure(TripAiScopeProblem.TooManyDays(8)),
                long.resolve(TripAiScopeKind.WHOLE_TRIP, null, null, emptySet()),
            )
            assertEquals(
                TripAiScopeResult.Failure(TripAiScopeProblem.TooManyDays(8)),
                long.resolve(TripAiScopeKind.THIS_STOP, londonId, null, emptySet()),
            )
            var chosen = emptySet<String>()
            for (day in long.tripDays) if (long.canSelect(day, chosen)) chosen = chosen + day
            assertTrue(chosen.size == 7 && !long.canSelect(long.tripDays[7], chosen) && long.canSelect(long.tripDays[0], chosen))
            assertTrue(long.resolve(TripAiScopeKind.SELECTED_DAYS, null, null, chosen).isSuccess)
            assertEquals(
                TripAiScopeResult.Failure(TripAiScopeProblem.TooManyDays(8)),
                long.resolve(TripAiScopeKind.SELECTED_DAYS, null, null, long.tripDays.toSet()),
            )
            assertEquals(
                TripAiScopeResult.Failure(TripAiScopeProblem.NothingChosen),
                long.resolve(TripAiScopeKind.SELECTED_DAYS, null, null, emptySet()),
            )
            // The model opens on Selected Days when the whole trip is too long, and never holds an eighth day.
            val model = model(source(aiState()), longTrip)
            assertEquals(TripAiScopeKind.SELECTED_DAYS, model.kind)
            for (day in model.planner.tripDays) model.toggle(day)
            assertTrue(model.selectedDays.size == 7 && model.scope != null)
        }

    @Test
    fun `preference controls stay inside the server's bounds`() {
        var answers = TripAiPreferenceDraft()
        assertFalse("an interest is needed", answers.canGenerate)
        answers = answers.toggleInterest("food")
        assertTrue(answers.canGenerate)
        for (start in -3..30) {
            answers = answers.withStartHour(start)
            assertTrue(answers.startHour in 6..20)
            assertTrue(answers.endHour in answers.endHours && answers.endHour <= 23 && answers.endHour >= answers.startHour + 2)
            for (end in listOf(-5, 0, 12, 22, 23, 40)) {
                answers = answers.withEndHour(end)
                assertTrue(answers.endHour in answers.endHours && answers.preferences.isValid)
            }
        }
        answers = answers.withStartHour(20)
        assertTrue(answers.endHour >= 22 && answers.preferences.isValid)
        for (minutes in listOf(-30, 0, 7, 14, 15, 100, 239, 240, 500)) {
            answers = answers.withMaxWalk(minutes)
            assertTrue(answers.maxWalkMinutes % 15 == 0 && answers.maxWalkMinutes in 0..240 && answers.preferences.isValid)
        }
        answers = answers.withMaxWalk(100)
        assertEquals(90, answers.maxWalkMinutes)
        assertTrue(TripAiPreferenceDraft.WALK_STEPS.size == 17 && TripAiPreferenceDraft.WALK_STEPS.last() == 240)
        // At least one way to get around, at most five things to avoid, only what the taxonomy names.
        answers = answers.toggleTransport("walk")
        assertEquals(setOf("walk"), answers.transport)
        for (id in TripAiTaxonomy.avoids + "made_up") answers = answers.toggleAvoid(id)
        assertTrue(answers.avoid.size == 5 && answers.preferences.isValid)
        answers = answers.toggleInterest("made_up")
        assertEquals(setOf("food"), answers.interests)
        for (id in TripAiTaxonomy.interests) answers = answers.toggleInterest(id)
        assertTrue(answers.preferences.interests.isNotEmpty() && answers.preferences.isValid)
        // Every answer the server's questions no longer offer is dropped.
        answers = answers.restrictedTo(TripAiQuestions(listOf("food"), emptyList()))
        assertTrue(setOf("food").containsAll(answers.interests) && answers.avoid.isEmpty())
        // The body carries the nine keys.
        assertEquals(
            setOf("interests", "transport", "pace", "budget", "startHour", "endHour", "maxWalkMinutes", "avoid", "needs"),
            answers.preferences.body.keys,
        )
    }

    @Test
    fun `generation waits for unsent trip changes`() =
        runTest {
            val source = source(aiState(mode = TripAiMode.SHARED))
            var unsent = true
            val model = model(source, unsent = { unsent })
            assertTrue(model.waitingToSync && !model.canContinue)
            model.next()
            assertTrue(model.step == TripAiSheetStep.SCOPE && source.performed.isEmpty())
            assertEquals("Waiting for your changes to sync", TripAiText.WAITING_TO_SYNC)
            // Once the changes are sent, the same sheet goes on.
            unsent = false
            model.refreshSync()
            assertTrue(!model.waitingToSync && model.canContinue)
            model.next()
            assertEquals(TripAiSheetStep.CONSENT, model.step)
        }

    @Test
    fun `another admin's run shows progress not generate`() =
        runTest {
            val other = run("generating", mine = false, stage = "places", by = samId)
            val source = source(aiState(mode = TripAiMode.SHARED, run = other))
            val model = model(source, names = mapOf(samId to "Sam"))
            assertEquals(TripAiSheetEntry.SomeoneElse(samId, other), TripAiSheetEntry.of(aiState(run = other)))
            assertTrue(model.step == TripAiSheetStep.PROGRESS && model.runner == samId)
            assertEquals("Sam is generating suggestions", model.otherRunText)
            assertNull(TripAiSheetStep.openQuestionnaire(aiState(run = other), base))
            // No way to start another: the steps that send do nothing.
            model.next()
            model.generate()
            assertTrue(model.step == TripAiSheetStep.PROGRESS && source.performed.isEmpty())
            // Any admin can stop it, and the sheet is free again.
            model.cancelGeneration()
            assertEquals(listOf<TripAiAction>(TripAiAction.Cancel(runId)), source.performed)
            assertTrue(model.step == TripAiSheetStep.SCOPE && model.runner == null)
            // Without a name the words stay kind.
            assertEquals("Someone else is generating suggestions", TripAiText.SOMEONE_ELSE_IS_GENERATING)
            // Their own run on another device shows as progress too, with the caller's stage.
            val mine = run("generating", stage = "model")
            assertEquals(TripAiSheetEntry.Mine(mine), TripAiSheetEntry.of(aiState(run = mine)))
        }

    @Test
    fun `regenerate lists the drafts it would replace`() =
        runTest {
            val a = draft("A", at = 1)
            val b = draft("B", day = null, at = 2)
            val state =
                aiState(
                    drafts =
                        listOf(
                            draft("Elsewhere", stop = parisId, day = "2027-03-04"),
                            a,
                            b,
                            draft("Other day", day = "2027-03-03"),
                            draft("Accepted", status = "accepted"),
                            draft("Discarded", status = "discarded"),
                        ),
                )
            val scope = TripAiScope(listOf(londonId), listOf("2027-03-01", "2027-03-02"))
            assertEquals(listOf("A", "B"), TripAiRegenerate.replaceable(state, scope).map { it.name })
            // At most 50, oldest first.
            val many = aiState(drafts = (0 until 60).map { draft("D$it", at = it.toLong()) })
            assertEquals(50, TripAiRegenerate.replaceable(many, scope).size)
            assertEquals("D0", TripAiRegenerate.replaceable(many, scope).first().name)
            assertTrue(TripAiRegenerate.replaceable(null, scope).isEmpty())

            // Through the sheet: the toggle sends exactly those ids, and leaving it off sends none.
            val source = source(state)
            val model = model(source, openedAt = londonId)
            model.kind = TripAiScopeKind.THIS_STOP
            assertEquals(
                TripAiRegenerate.replaceable(state, model.scope!!).map { it.id }.toSet(),
                model.replacements.map { it.id }.toSet(),
            )
            model.next()
            model.allow(TripAiConsentMode.ONCE)
            assertEquals(TripAiSheetStep.QUESTIONS, model.step)
            model.answers = model.answers.toggleInterest("food")
            model.replace = true
            model.generate()
            val sent =
                source.performed
                    .filterIsInstance<TripAiAction.Generate>()
                    .single()
                    .replaceIds
            assertTrue(sent.toSet() == model.replacements.map { it.id }.toSet() && sent.isNotEmpty())
            assertEquals(TripAiSheetStep.PROGRESS, model.step)
        }

    @Test
    fun `admin actions by role`() {
        val editor = UUID.randomUUID()
        val viewer = UUID.randomUUID()
        val second = UUID.randomUUID()

        fun state(
            canManage: Boolean,
            owner: UUID = meId,
            available: Boolean = true,
        ) = aiState(mode = TripAiMode.SHARED, available = available, canManage = canManage, owner = owner, admins = listOf(samId, second))

        fun actions(
            member: UUID,
            role: String,
            me: UUID,
            state: TripAiState,
        ) = TripAiAdminRules.actions(lower(member), role, lower(me), state)
        // The owner makes editors and viewers admins, removes admins, and is never changed.
        val owner = state(canManage = true)
        assertEquals(emptyList<TripAiAdminRules.Action>(), actions(meId, "owner", meId, owner))
        assertEquals(listOf(TripAiAdminRules.Action.REMOVE), actions(samId, "editor", meId, owner))
        assertEquals(listOf(TripAiAdminRules.Action.MAKE), actions(editor, "editor", meId, owner))
        assertEquals(listOf(TripAiAdminRules.Action.MAKE), actions(viewer, "viewer", meId, owner))
        // An admin only steps down on their own row (since 20261217120000 only the owner makes and removes admins), and can't touch the owner.
        val admin = state(canManage = true, owner = joId)
        assertEquals(emptyList<TripAiAdminRules.Action>(), actions(joId, "owner", samId, admin))
        assertEquals(listOf(TripAiAdminRules.Action.STEP_DOWN), actions(samId, "editor", samId, admin))
        assertEquals(emptyList<TripAiAdminRules.Action>(), actions(second, "editor", samId, admin))
        assertEquals(emptyList<TripAiAdminRules.Action>(), actions(editor, "editor", samId, admin))
        assertEquals(emptyList<TripAiAdminRules.Action>(), actions(viewer, "viewer", samId, admin))
        // Editors and viewers get nothing, not even on admins.
        val plain = state(canManage = false, owner = joId)
        for (me in listOf(editor, viewer)) {
            assertEquals(emptyList<TripAiAdminRules.Action>(), actions(samId, "editor", me, plain))
            assertEquals(emptyList<TripAiAdminRules.Action>(), actions(editor, "editor", me, plain))
            assertEquals(emptyList<TripAiAdminRules.Action>(), actions(me, "viewer", me, plain))
        }
        // With the switch off, admins can still be removed but nobody is added; nobody is made from a revoked member.
        val off = state(canManage = true, available = false)
        assertTrue(
            actions(samId, "editor", meId, off) == listOf(TripAiAdminRules.Action.REMOVE) && actions(editor, "editor", meId, off).isEmpty(),
        )
        assertEquals(emptyList<TripAiAdminRules.Action>(), actions(editor, "revoked", meId, owner))
        // The badges.
        assertEquals("Owner · Admin", TripAiAdminRules.badge(lower(meId), owner))
        assertEquals("Admin", TripAiAdminRules.badge(lower(samId), owner))
        assertNull(TripAiAdminRules.badge(lower(editor), owner))
        assertEquals("Admin", TripAiAdminRules.badge(lower(samId).uppercase(), owner))
        // Hidden when the feature is absent, or off with nobody an admin yet.
        assertTrue(!TripAiAdminRules.shows(null, owner) && !TripAiAdminRules.shows(false, owner))
        assertFalse(TripAiAdminRules.shows(true, aiState(available = false)))
        assertTrue(TripAiAdminRules.shows(true, off) && TripAiAdminRules.shows(true, owner))
        assertFalse(TripAiAdminRules.shows(true, null))
        // The privacy row is the caller's own "always".
        assertTrue(TripAiAdminRules.showsPrivacyRow(true, aiState(always = true)))
        assertFalse(TripAiAdminRules.showsPrivacyRow(true, aiState(always = false)))
        assertFalse(TripAiAdminRules.showsPrivacyRow(false, aiState(always = true)))
        assertTrue(TripAiText.PLANNING_PRIVACY == "AI Planning Privacy" && TripAiText.REVOKE == "Revoke")
        assertEquals("Make Trip Admin", TripAiAdminRules.title(TripAiAdminRules.Action.MAKE))
        assertEquals("Remove Admin", TripAiAdminRules.title(TripAiAdminRules.Action.REMOVE))
        assertEquals("Step Down as Admin", TripAiAdminRules.title(TripAiAdminRules.Action.STEP_DOWN))
    }

    @Test
    fun `promoting a viewer says they can edit`() {
        val viewer = TripAiAdminRules.confirmation(TripAiAdminRules.Action.MAKE, "Jo", "viewer")
        val editor = TripAiAdminRules.confirmation(TripAiAdminRules.Action.MAKE, "Jo", "editor")
        assertEquals("Make Jo a Trip Admin?", viewer.title)
        assertTrue("They'll also be able to edit plans." in viewer.message)
        assertFalse("edit plans" in editor.message)
        // Both say what an admin can do.
        assertTrue(viewer.message.startsWith(TripAiText.ADMIN_POWERS) && editor.message == TripAiText.ADMIN_POWERS)
        assertEquals("Remove Jo as Trip Admin?", TripAiAdminRules.confirmation(TripAiAdminRules.Action.REMOVE, "Jo", "editor").title)
        assertEquals("Step Down as Admin?", TripAiAdminRules.confirmation(TripAiAdminRules.Action.STEP_DOWN, "Jo", "editor").title)
    }

    @Test
    fun `admin activity entries read`() {
        fun row(
            action: String,
            target: String?,
        ) = ListActivityRow(UUID.randomUUID().toString(), lower(samId), "Sam", action, null, null, "2026-12-17T10:00:00Z", target)

        val added = notNull(ActivityEntry.from(row("admin_added", "Jo")))
        assertTrue(added.collaboratorName == "Sam" && added.description == "made Jo a trip admin")
        assertEquals("Sam made Jo a trip admin", "${added.collaboratorName} ${added.description}")
        assertEquals("Sam made Jo a trip admin", TripAiText.madeAdmin("Sam", "Jo"))
        val removed = notNull(ActivityEntry.from(row("admin_removed", "Jo")))
        assertEquals("Sam removed Jo as a trip admin", "${removed.collaboratorName} ${removed.description}")
        assertEquals("Sam removed Jo as a trip admin", TripAiText.removedAdmin("Sam", "Jo"))
        // No name for the member: still a sentence.
        val nameless = notNull(ActivityEntry.from(row("admin_added", null)))
        assertEquals("made someone a trip admin", nameless.description)
        // An action this build doesn't know is dropped, as before.
        assertNull(ActivityEntry.from(row("made_up", null)))
    }

    @Test
    fun `signed out or unavailable hides the sparkle`() {
        val ready = aiState()

        fun shows(
            signedIn: Boolean = true,
            available: Boolean? = true,
            state: TripAiState? = ready,
            readOnly: Boolean = false,
        ) = TripAiSheetRules.showsSparkle(signedIn, available, state, readOnly)
        assertTrue(shows())
        assertFalse(shows(signedIn = false))
        assertTrue(!shows(available = null) && !shows(available = false))
        assertFalse(shows(state = null))
        assertFalse("the switch is off for this person", shows(state = aiState(available = false)))
        assertFalse("editors and viewers never see it", shows(state = aiState(canManage = false)))
        assertFalse(shows(readOnly = true))
        assertEquals("Suggest Itinerary", TripAiText.GENERATE)
    }

    @Test
    fun `incomplete trip names the stops to fix`() =
        runTest {
            val undated = UUID.randomUUID()
            val nodes = twoStops + node(undated, tripId, "Lisbon")
            val plan = planner(nodes)
            assertEquals(
                TripAiScopeResult.Failure(TripAiScopeProblem.Incomplete(listOf(undated))),
                plan.resolve(TripAiScopeKind.WHOLE_TRIP, null, null, emptySet()),
            )
            assertEquals(
                TripAiScopeResult.Failure(TripAiScopeProblem.Incomplete(listOf(undated))),
                plan.resolve(TripAiScopeKind.THIS_STOP, undated, null, emptySet()),
            )
            assertEquals("Lisbon", plan.name(undated))
            // A day or a stop that is complete is not held up by it.
            assertTrue(plan.resolve(TripAiScopeKind.THIS_STOP, parisId, null, emptySet()).isSuccess)
            assertTrue(plan.resolve(TripAiScopeKind.THIS_DAY, null, "2027-03-01", emptySet()).isSuccess)
            assertEquals("Some stops need dates or a place", TripAiText.FIX_STOPS_TITLE)

            // In the sheet: the stop is named, and Next stays off.
            val source = source(aiState())
            val model = model(source, nodes)
            assertTrue(model.incompleteStops == listOf(undated) && !model.canContinue)
            model.next()
            assertTrue(model.step == TripAiSheetStep.SCOPE && source.performed.isEmpty())

            // The server can say it too (`trip_incomplete`, after the consent went through): the sheet returns to the scope with the
            // stops named, and a second Next carries on with the same questionnaire, with no new consent.
            val complete = model(source, twoStops)
            source.failAt = { it is TripAiAction.Questions }
            source.failWith =
                com.mwbm.clearlist.core.network.TripAiError
                    .TripIncomplete(listOf(parisId))
            complete.next()
            complete.allow(TripAiConsentMode.ONCE)
            assertTrue(complete.step == TripAiSheetStep.SCOPE && complete.incompleteStops == listOf(parisId) && complete.failure != null)
            assertEquals(1, source.performed.count { it is TripAiAction.Consent })
            source.failWith = null
            complete.next()
            assertTrue(complete.step == TripAiSheetStep.QUESTIONS)
            assertEquals(1, source.performed.count { it is TripAiAction.Consent })
            assertEquals(2, source.performed.count { it is TripAiAction.Questions })
        }

    private fun <T : Any> notNull(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
