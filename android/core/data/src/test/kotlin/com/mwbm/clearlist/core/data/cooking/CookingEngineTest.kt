package com.mwbm.clearlist.core.data.cooking

import com.mwbm.clearlist.core.featureslogic.CookAlert
import com.mwbm.clearlist.core.featureslogic.CookClock
import com.mwbm.clearlist.core.featureslogic.CookDraft
import com.mwbm.clearlist.core.featureslogic.CookEvent
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookRefusal
import com.mwbm.clearlist.core.featureslogic.CookReply
import com.mwbm.clearlist.core.featureslogic.CookingDish
import com.mwbm.clearlist.core.featureslogic.CookingTimes
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.nio.file.Files
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * Cooking and Cooking together (ClearList V2 P6-4, P6-5): iOS CookSessionTests, the session kept on the device, the taps and
 * their queue, and the timers' alarms, with a pretend clock, server and alarm clock. The schedule itself is
 * `CookPlanVectors.json`. Android besides: a restart of the phone, and alarms that are late. No network, no real alarms.
 */

private fun document(
    title: String = "Pasta",
    dietary: Boolean = false,
): RecipeDocument =
    RecipeDocument(
        title = title,
        servings = 2,
        ingredients = listOf(RecipeDocument.Ingredient.reading("200 g spaghetti", id = "i1")),
        steps =
            listOf(
                RecipeDocument.Step(id = "s2", text = "Simmer the sauce.", minutes = 10, handsOn = true, equipment = listOf("hob")),
                RecipeDocument.Step(id = "s3", text = "Leave it to rest.", minutes = 5, handsOn = false),
            ),
        dietary =
            if (dietary) {
                listOf(
                    RecipeDocument.DietaryNote("PRIVATE-ALLERGY-NOTE", fromSource = false),
                    RecipeDocument.DietaryNote("SOURCE-ALLERGEN", fromSource = true),
                )
            } else {
                emptyList()
            },
    )

private const val FIRST = "a/s2"
private const val SECOND = "a/s3"
private const val ALERT = CookAlert.PREFIX + FIRST

/** A phone's clocks, moved by hand. */
private class Phone {
    var clock = CookClock(wall = 1_800_000_000, mono = 500, boot = "a")

    fun pass(seconds: Long) {
        clock = clock.copy(wall = clock.wall + seconds, mono = clock.mono + seconds)
    }

    /** Someone changes the phone's time. */
    fun setTime(by: Long) {
        clock = clock.copy(wall = clock.wall + by)
    }

    fun restart(after: Long) {
        clock = CookClock(clock.wall + after, mono = 3, boot = "b")
    }
}

/** `clearlist_cook_*` in memory, stamping taps as the server does. */
private class FakeServer : CookingTransport {
    var now = 1_800_000_000L
    var plan = ""
    var cooks = emptyList<String>()
    var offProject = emptySet<String>()
    val events = mutableListOf<CookEvent>()
    var startedAt = 0L
    var ended = false
    var live = false
    var failure: CookRefusal? = null

    /** The call is stored, then its answer is lost. */
    var loseReply = false
    val sent = mutableListOf<List<JsonObject>>()

    private fun refuse() {
        failure?.let { throw CookingRefused(it) }
    }

    private fun reply(after: Int) =
        CookReply(
            sessionId = "session".takeIf { live },
            now = now,
            startedAt = startedAt,
            expiresAt = startedAt + 43_200,
            endedAt = now.takeIf { ended },
            plan = plan.takeIf { after == 0 },
            cooks = cooks.map { CookReply.Cook(it, it !in offProject) },
            events = events.filter { it.seq > after },
        )

    override suspend fun start(
        project: String,
        plan: String,
        cooks: List<String>,
    ): CookReply {
        refuse()
        if (!live) {
            this.plan = plan
            this.cooks = cooks
            startedAt = now
            live = true
        }
        return reply(0)
    }

    override suspend fun sync(
        project: String,
        session: String?,
        after: Int,
        events: JsonArray,
    ): CookReply {
        sent.add(events.map { it.jsonObject })
        refuse()
        for (tap in events.map { it.jsonObject }) {
            val id = tap.getValue("id").jsonPrimitive.content
            if (this.events.any { it.id == id }) continue
            val step = tap.getValue("step").jsonPrimitive.content
            val last = this.events.filter { it.step == step }.maxOfOrNull { it.at } ?: 0
            val at = maxOf(now - tap.getValue("ago").jsonPrimitive.long, startedAt, last + 1)
            this.events.add(CookEvent(id, tap.getValue("kind").jsonPrimitive.content, step, at, "me", this.events.size + 1))
        }
        if (loseReply) {
            loseReply = false
            throw CookingRefused(CookRefusal.OFFLINE)
        }
        return reply(after)
    }

    override suspend fun end(
        project: String,
        session: String,
    ) {
        refuse()
        ended = true
    }
}

/** The alarms set, by id, and the alerts posted outright. */
private class FakeAlerts : CookingAlerts {
    val armed = linkedMapOf<String, Long>()
    val posted = mutableListOf<String>()
    val said = mutableListOf<Pair<String, String>>()

    override fun arm(
        id: String,
        seconds: Long,
    ) {
        armed[id] = seconds
    }

    override fun cancel(id: String) {
        armed.remove(id)
    }

    override fun post(alert: CookAlert) {
        posted.add(alert.id)
        said.add(alert.title to alert.body)
    }
}

class CookingEngineTest {
    private val folder = Files.createTempDirectory("cooking").toFile()

    @AfterTest
    fun tidy() {
        folder.deleteRecursively()
    }

    private val phone = Phone()
    private val server = FakeServer()
    private val alarms = FakeAlerts()
    private var scope = "guest"
    private var v2 = true
    private val engine by lazy { launched() }
    private var relaunched: CookingEngine? = null
    private val current get() = relaunched ?: engine

    private fun launched(): CookingEngine =
        CookingEngine(
            CookingStore(folder),
            { phone.clock },
            alarms,
            server,
            { scope },
            { v2 },
            CoroutineScope(Dispatchers.Unconfined),
        ).also { it.restore() }

    /** The app killed and opened again. */
    private fun relaunch() {
        relaunched = launched()
    }

    private fun status(step: String): CookPlan.StepState? {
        val state = current.state ?: return null
        return state.live(state.plan, current.now).steps.firstOrNull { it.id == step }
    }

    private fun tap(
        kind: CookPlan.EventKind,
        step: String = FIRST,
    ) = current.tap(kind, step)

    private fun payload(dishes: List<CookingDish> = listOf(CookingDish(document()))) =
        CookPayload.make(dishes, serveAt = phone.clock.wall + 3600)

    private fun alone(dishes: List<CookingDish> = listOf(CookingDish(document()))) = current.startAlone(payload(dishes))

    private fun together(cooks: List<String> = listOf("me", "sam")) =
        runBlocking { current.startTogether(payload(), UUID.randomUUID(), "me", cooks, mapOf("sam" to "Sam")) }

    private fun sync() = runBlocking { current.sync().join() }

    // Alone

    @Test
    fun aTimerSurvivesTheAppBeingKilledAndCountsOn() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        phone.pass(240)
        relaunch()
        assertEquals(CookPlan.Status.RUNNING, status(FIRST)?.status)
        assertEquals(360, status(FIRST)?.remaining)
        assertEquals(mapOf(ALERT to 360L), alarms.armed)
        phone.pass(400)
        assertEquals(true, status(FIRST)?.overdue)
        // Time passing marks nothing done.
        assertEquals(CookPlan.Status.RUNNING, status(FIRST)?.status)
    }

    @Test
    fun changingThePhonesTimeMovesNoTimer() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        phone.pass(60)
        phone.setTime(by = 7200)
        assertEquals(540, status(FIRST)?.remaining)
        phone.setTime(by = -20_000)
        relaunch()
        assertEquals(540, status(FIRST)?.remaining)
        assertEquals(mapOf(ALERT to 540L), alarms.armed)
    }

    @Test
    fun afterTheSystemRestartsThePhonesTimeIsUsed() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        phone.restart(after = 100)
        // A restart takes every alarm with it.
        alarms.armed.clear()
        relaunch()
        assertEquals(500, status(FIRST)?.remaining)
        assertEquals(mapOf(ALERT to 500L), alarms.armed)
        // Anchored on the new clock: a change of the time after the restart moves nothing.
        phone.setTime(by = 9000)
        assertEquals(500, status(FIRST)?.remaining)
    }

    @Test
    fun aTimerThatRanOutWhileThePhoneWasOffIsSaidOnce() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        phone.restart(after = 700)
        alarms.armed.clear()
        relaunch()
        assertEquals(listOf(ALERT), alarms.posted)
        assertEquals(listOf("Time's up: Simmer the sauce" to "Pasta. Check the food."), alarms.said)
        assertTrue(alarms.armed.isEmpty())
        relaunch()
        assertEquals(listOf(ALERT), alarms.posted)
    }

    @Test
    fun aLateAlarmIsPostedNotCancelledInSilence() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        // The alarm's window: the screen, or the foreground, comes first.
        phone.pass(601)
        current.arm()
        assertEquals(listOf(ALERT), alarms.posted)
        assertTrue(alarms.armed.isEmpty())
        current.arm()
        assertEquals(1, alarms.posted.size)
    }

    @Test
    fun pauseResumeDoneAndNotDone() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        phone.pass(100)
        tap(CookPlan.EventKind.PAUSED)
        phone.pass(1000)
        assertEquals(500, status(FIRST)?.remaining)
        assertTrue(alarms.armed.isEmpty())
        tap(CookPlan.EventKind.RESUMED)
        assertEquals(setOf(ALERT), alarms.armed.keys)
        tap(CookPlan.EventKind.FINISHED)
        assertEquals(CookPlan.Status.DONE, status(FIRST)?.status)
        assertTrue(alarms.armed.isEmpty())
        // In the same second: the reopen still comes after the done.
        tap(CookPlan.EventKind.REOPENED)
        assertEquals(CookPlan.Status.RUNNING, status(FIRST)?.status)
        assertEquals(500, status(FIRST)?.remaining)
        assertEquals(setOf(ALERT), alarms.armed.keys)
        assertTrue(alarms.posted.isEmpty())
    }

    @Test
    fun restartStartsAStepsTimerAgain() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        tap(CookPlan.EventKind.STARTED, SECOND)
        phone.pass(700)
        assertTrue(current.restart(FIRST, 1))
        assertEquals(60, status(FIRST)?.remaining)
        assertEquals(60L, alarms.armed[ALERT])
        // Only this step's earlier taps went.
        assertEquals(listOf(SECOND, FIRST), current.state?.events?.map { it.step })
        current.setTimer(FIRST, 0)
        assertEquals(
            1,
            current.state
                ?.payload
                ?.steps
                ?.first()
                ?.minutes,
        )
    }

    @Test
    fun theStepOnScreenIsKeptWithoutASchedule() {
        current.startAlone(CookPayload.stepByStep(listOf(CookingDish(document()))))
        current.show(SECOND)
        relaunch()
        val state = checkNotNull(current.state)
        val live = state.live(state.plan, current.now)
        assertEquals(SECOND, state.focus(live, null))
        assertEquals(FIRST, state.focus(live, FIRST))
    }

    @Test
    fun aDoubleTapCountsOnce() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        tap(CookPlan.EventKind.STARTED)
        tap(CookPlan.EventKind.FINISHED)
        tap(CookPlan.EventKind.FINISHED)
        assertEquals(2, current.state?.events?.size)
    }

    @Test
    fun theFirstTimerIsWhenToAskAndEndingTakesTheAlarmsAway() {
        alone()
        assertTrue(alarms.armed.isEmpty())
        assertTrue(tap(CookPlan.EventKind.STARTED))
        assertEquals(mapOf(ALERT to 600L), alarms.armed)
        phone.pass(100)
        relaunch()
        assertEquals(mapOf(ALERT to 500L), alarms.armed)
        assertTrue(runBlocking { current.end() })
        assertTrue(alarms.armed.isEmpty())
        assertNull(current.state)
        relaunch()
        assertNull(current.state)
    }

    @Test
    fun turningV2OffSilencesTheAlertsAndKeepsTheSession() {
        alone()
        tap(CookPlan.EventKind.STARTED)
        v2 = false
        current.restore()
        assertTrue(alarms.armed.isEmpty())
        assertNull(current.state)
        current.arm()
        assertTrue(alarms.armed.isEmpty())
        phone.pass(60)
        v2 = true
        current.restore()
        assertEquals(CookPlan.Status.RUNNING, status(FIRST)?.status)
        assertEquals(setOf(ALERT), alarms.armed.keys)
    }

    @Test
    fun alarmsWithNoSessionAreSweptAway() {
        CookingStore(folder).setAlarms("guest", setOf(CookAlert.PREFIX + "a/s1"))
        alarms.armed[CookAlert.PREFIX + "a/s1"] = 5
        current.restore()
        assertTrue(alarms.armed.isEmpty())
        assertTrue(CookingStore(folder).alarms().ids.isEmpty())
    }

    @Test
    fun anOldSessionIsForgotten() {
        alone()
        phone.pass(3600 + 12 * 3600)
        relaunch()
        assertNull(current.state)
    }

    @Test
    fun oneAccountNeverOpensAnothersSession() {
        scope = "account-one"
        relaunch()
        alone()
        tap(CookPlan.EventKind.STARTED)
        scope = "guest"
        relaunch()
        assertNull(current.state)
        assertTrue(alarms.armed.isEmpty())
        // Signing out removed it from the disk.
        scope = "account-one"
        relaunch()
        assertNull(current.state)
    }

    @Test
    fun anAccountChangeDropsTheSessionInTheSameProcess() {
        scope = "account-one"
        current.restore()
        alone()
        tap(CookPlan.EventKind.STARTED)
        scope = "account-two"
        assertFalse(tap(CookPlan.EventKind.PAUSED))
        assertNull(current.state)
        assertTrue(alarms.armed.isEmpty())
    }

    @Test
    fun withoutTimesThereIsNoScheduleButStepsStillTickOff() {
        val doc = document()
        val untimed =
            doc.copy(steps = listOf(doc.steps[0].copy(minutes = null), doc.steps[1].copy(handsOn = null)))
        alone(listOf(CookingDish(untimed)))
        assertEquals(false, current.state?.isScheduled)
        assertEquals(false, current.state?.isTimed(FIRST))
        assertEquals(
            true,
            current.state
                ?.plan
                ?.steps
                ?.isEmpty(),
        )
        assertFalse(tap(CookPlan.EventKind.FINISHED))
        assertEquals(CookPlan.Status.DONE, status(FIRST)?.status)
        assertEquals(CookPlan.Status.READY, status(SECOND)?.status)
        assertTrue(alarms.armed.isEmpty())
    }

    // What may be in a plan

    @Test
    fun noDietaryNoteIsInTheSessionsPlan() {
        val made = CookPayload.make(listOf(CookingDish(document(dietary = true), servings = 4)))
        val text = assertNotNull(made.encoded())
        assertFalse("PRIVATE-ALLERGY-NOTE" in text)
        assertFalse("SOURCE-ALLERGEN" in text)
        assertFalse("dietary" in text)
        // The keys the server allows, and no other.
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals(setOf("version", "serveAt", "equipment", "dishes", "steps"), root.keys)
        assertEquals(
            setOf("key", "title", "servings", "ingredients"),
            root
                .getValue("dishes")
                .jsonArray[0]
                .jsonObject.keys,
        )
        assertEquals(
            setOf("id", "dish", "text", "minutes", "handsOn", "after", "equipment"),
            root
                .getValue("steps")
                .jsonArray[0]
                .jsonObject.keys,
        )
        assertEquals(listOf("400 g spaghetti"), made.dishes[0].ingredients)
        assertEquals(made, CookPayload.decode(text))
    }

    @Test
    fun clocksReadAsTheContractShows() {
        assertEquals("10:05", CookingTimes.clock(605))
        assertEquals("1:02:00", CookingTimes.clock(3720))
        assertEquals(0L to 10L, CookingTimes.hoursAndMinutes(541))
    }

    @Test
    fun equipmentInUseIsSaidBeforeStarting() {
        fun oven(id: String) =
            RecipeDocument.Step(id, "Roast.", minutes = 30, handsOn = false, after = emptyList(), equipment = listOf("oven"))
        alone(listOf(CookingDish(document().copy(steps = listOf(oven("s1"), oven("s2"))))))
        tap(CookPlan.EventKind.STARTED, "a/s1")
        val state = assertNotNull(current.state)
        assertEquals(listOf("oven"), state.clashes("a/s2", state.live(state.plan, current.now)))
        assertEquals(1, CookDraft.sharing(state.payload).size)
    }

    // Together

    @Test
    fun offlineTapsAreShownAtOnceAndSentOnceWithHowLongAgo() {
        together()
        server.failure = CookRefusal.OFFLINE
        tap(CookPlan.EventKind.STARTED)
        assertTrue(current.snapshot.value.isOffline)
        assertEquals(CookPlan.Status.RUNNING, status(FIRST)?.status)
        assertEquals(setOf(ALERT), alarms.armed.keys)
        phone.pass(120)
        server.now += 120
        phone.setTime(by = 5000)
        relaunch()
        assertEquals(1, current.state?.queue?.size)
        server.failure = null
        sync()
        val taps = server.sent.last()
        assertEquals(1, taps.size)
        assertEquals(120, taps[0].getValue("ago").jsonPrimitive.long)
        assertEquals(0, taps[0].getValue("seen").jsonPrimitive.long)
        assertEquals(setOf("id", "kind", "step", "ago", "seen"), taps[0].keys)
        assertEquals(true, current.state?.queue?.isEmpty())
        assertFalse(current.snapshot.value.isOffline)
        assertEquals(480, status(FIRST)?.remaining)
        sync()
        assertTrue(server.sent.last().isEmpty())
    }

    @Test
    fun aLostReplyIsRetriedAndStoredOnce() {
        together()
        server.loseReply = true
        tap(CookPlan.EventKind.STARTED)
        assertEquals(1, current.state?.queue?.size)
        sync()
        assertEquals(1, server.events.size)
        assertEquals(1, current.state?.events?.size)
        assertEquals(true, current.state?.queue?.isEmpty())
    }

    @Test
    fun aRemovedMemberStopsWithAMessageAndSendsNothingMore() {
        together()
        server.failure = CookRefusal.OFFLINE
        tap(CookPlan.EventKind.STARTED)
        server.failure = CookRefusal.FORBIDDEN
        sync()
        assertNull(current.state)
        assertEquals(CookingNotice.REMOVED, current.snapshot.value.notice)
        assertTrue(alarms.armed.isEmpty())
        relaunch()
        assertNull(current.state)
        assertTrue(server.events.isEmpty())
    }

    private fun running(by: String) {
        server.live = true
        server.startedAt = server.now
        server.plan = assertNotNull(payload().copy(serveAt = server.now).encoded())
        server.cooks = listOf(by)
        server.events.add(CookEvent("x", "started", FIRST, server.now, by, 1))
    }

    @Test
    fun aViewerWatchesAndSendsNothing() {
        running(by = "sam")
        assertTrue(runBlocking { current.join(UUID.randomUUID(), "me", mapOf("sam" to "Sam"), canTap = false) })
        assertEquals(CookPlan.Status.RUNNING, status(FIRST)?.status)
        assertEquals("Sam", current.state?.names?.get("sam"))
        assertFalse(tap(CookPlan.EventKind.PAUSED))
        assertEquals(true, current.state?.queue?.isEmpty())
        assertTrue(alarms.armed.isEmpty())
    }

    @Test
    fun becomingAViewerDropsTheQueueAndGoesOnWatching() {
        together()
        server.failure = CookRefusal.READ_ONLY
        val calls = server.sent.size
        tap(CookPlan.EventKind.STARTED)
        assertEquals(false, current.state?.canTap)
        assertEquals(true, current.state?.queue?.isEmpty())
        assertEquals(CookingNotice.VIEWER_NOW, current.snapshot.value.notice)
        // Refused with the tap, then once more to read without it: never a loop.
        assertEquals(calls + 2, server.sent.size)
        sync()
        assertEquals(calls + 3, server.sent.size)
    }

    @Test
    fun joiningARunningSessionUsesItsPlanAndTaps() {
        assertFalse(runBlocking { current.join(UUID.randomUUID(), "me", emptyMap(), canTap = true) })
        assertNull(current.state)
        together()
        server.events.add(CookEvent("x", "started", FIRST, server.now - 30, "sam", 1))
        server.offProject = setOf("sam")
        sync()
        assertEquals("sam", status(FIRST)?.by)
        assertEquals(570, status(FIRST)?.remaining)
        assertEquals(setOf("sam"), current.state?.offProject)
    }

    @Test
    fun someoneElsesTimerIsNotShownOverAStepICanStart() {
        val doc = document()
        val free = doc.copy(steps = listOf(doc.steps[0], doc.steps[1].copy(after = emptyList())))
        runBlocking {
            current.startTogether(payload(listOf(CookingDish(free))), UUID.randomUUID(), "me", listOf("me", "sam"), emptyMap())
        }
        server.events.add(CookEvent("x", "started", SECOND, server.now, "sam", 1))
        sync()
        val state = assertNotNull(current.state)
        assertEquals(FIRST, state.focus(state.live(state.plan, current.now), picked = null))
    }

    @Test
    fun aSessionEndedBySomeoneElseStops() {
        together()
        tap(CookPlan.EventKind.STARTED)
        server.ended = true
        sync()
        assertNull(current.state)
        assertEquals(CookingNotice.ENDED, current.snapshot.value.notice)
        assertTrue(alarms.armed.isEmpty())
    }

    @Test
    fun endingForEveryoneNeedsTheServer() {
        together()
        server.failure = CookRefusal.OFFLINE
        assertFalse(runBlocking { current.end() })
        assertNotNull(current.state)
        assertEquals(CookingNotice.CANT_END, current.snapshot.value.notice)
        server.failure = null
        assertTrue(runBlocking { current.end() })
        assertNull(current.state)
        assertTrue(server.ended)
    }

    // The wire

    @Test
    fun theRequestsAreAsTheContractSays() {
        val body = CookingWire.syncBody("p", null, 0, JsonArray(emptyList()))
        assertEquals(setOf("p_project", "p_session", "p_after", "p_events"), body.keys)
        assertEquals(JsonNull, body["p_session"])
        assertEquals(setOf("p_project", "p_plan", "p_cooks"), CookingWire.startBody("p", "{}", emptyList()).keys)
        assertEquals(setOf("p_project", "p_session"), CookingWire.endBody("p", "s").keys)
    }

    @Test
    fun repliesAndRefusalsAreRead() {
        val reply =
            assertNotNull(
                CookReply.decode(
                    """{"sessionId":"S","projectId":"p","now":10,"startedAt":5,"expiresAt":20,"endedAt":null,"plan":null,""" +
                        """"cooks":[{"id":null,"onProject":false},{"id":"AB","onProject":true}],""" +
                        """"events":[{"seq":1,"id":"E","kind":"started","step":"a:1","at":6,"by":null}]}""",
                ),
            )
        assertEquals(listOf("gone-0", "ab"), reply.cookIds)
        assertNull(reply.events.first().by)
        assertNull(assertNotNull(CookReply.decode("""{"sessionId":null,"projectId":"p","now":10}""")).sessionId)

        fun refusal(
            status: Int,
            body: String,
        ) = CookRefusal.from(status, body)
        assertEquals(CookRefusal.FORBIDDEN, refusal(403, """{"code":"42501","hint":"forbidden"}"""))
        assertEquals(CookRefusal.READ_ONLY, refusal(403, """{"code":"42501","hint":"read_only"}"""))
        assertEquals(CookRefusal.OFFLINE, refusal(403, """{"code":"42501","hint":"rate_limited"}"""))
        assertEquals(CookRefusal.UNAVAILABLE, refusal(404, """{"code":"PGRST202"}"""))
        assertEquals(CookRefusal.NOT_A_COOK, refusal(400, """{"code":"23514","hint":"not_a_cook"}"""))
        assertEquals(CookRefusal.OFFLINE, refusal(500, "oops"))
    }
}
