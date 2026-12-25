package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.catalog.graphemePrefix
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.sync.jsonObjectOf
import com.mwbm.clearlist.core.sync.string
import com.mwbm.clearlist.core.wear.CookingGlance
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.util.UUID

/*
 * Cooking and Cooking together (ClearList V2 P6-4, P6-5; docs/clearlist-v2/ARCHITECTURE.md A6): what a session holds and
 * what follows from it. The plan and the taps are all that is kept; where each step stands is always [CookPlan] replaying
 * them with a time passed in. The wire is docs/API_CONTRACT.md §16.6. A port of iOS UtilitiesCookSession.swift; its words
 * are the screens' strings, except a timer's alert ([CookAlertText]). Nothing here reads a clock or sends anything.
 */

// What is cooked

/** One recipe to cook, at the servings wanted (null: as written). */
public data class CookingDish(
    public val document: RecipeDocument,
    public val servings: Int? = null,
) {
    public companion object {
        /** A saved recipe: its structured form, else what V1 holds as text. Null when neither can be read. */
        public fun of(
            recipe: Recipe,
            servings: Int? = null,
        ): CookingDish? {
            val document =
                recipe.documentJson?.let(RecipeDocument::decode)
                    ?: RecipeDocument.from(
                        RecipeDocument.Plain(
                            title = recipe.name,
                            sourceUrl = recipe.sourceUrl,
                            imageUrl = recipe.imageUrl,
                            servings = recipe.servings,
                            prepTime = recipe.prepTime,
                            cookTime = recipe.cookTime,
                            ingredients = recipe.ingredients,
                            instructions = recipe.instructions,
                        ),
                    )
            return document?.let { CookingDish(it, servings) }
        }
    }
}

/**
 * What to open cooking with, as the recipe page and the plan page ask for it. No dishes: carry on, join the project's
 * session, or choose a recipe. [planId] is the project being cooked for; a shared one is cooked together.
 */
public data class CookingRequest(
    public val dishes: List<CookingDish> = emptyList(),
    public val planId: UUID? = null,
    /** Tells one opening from the next. */
    public val id: UUID = UUID.randomUUID(),
    /** Ask for a serving time first, rather than cooking step by step. */
    public val atSetTime: Boolean = false,
)

/**
 * The plan everyone's phone schedules from (`clearlist_cook_start`'s `p_plan`). These keys and no others: a recipe's
 * dietary notes have nowhere to go. A step's time or `handsOn` is null only when cooking alone without a schedule.
 */
@Serializable
public data class CookPayload(
    public val version: Int = 1,
    public val serveAt: Long,
    public val equipment: Map<String, Int>,
    public val dishes: List<Dish>,
    public val steps: List<Step>,
) {
    @Serializable
    public data class Dish(
        public val key: String,
        public val title: String,
        public val servings: Int? = null,
        public val ingredients: List<String>,
    )

    @Serializable
    public data class Step(
        public val id: String,
        public val dish: String,
        public val text: String,
        public val minutes: Int? = null,
        public val handsOn: Boolean? = null,
        public val after: List<String>,
        public val equipment: List<String>,
    )

    /** Every step has its time and says whether it needs a cook. */
    public val isComplete: Boolean get() = steps.all { it.minutes != null && it.handsOn != null }

    public fun dishTitle(key: String): String = dishes.firstOrNull { it.key == key }?.title.orEmpty()

    /** The text the server stores; null when it is too long. */
    public fun encoded(): String? {
        val text = WIRE.encodeToString(serializer(), this)
        return text.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES }
    }

    public companion object {
        public const val MAX_BYTES: Int = 300_000
        public const val MAX_DISHES: Int = 20

        private val WIRE =
            Json {
                encodeDefaults = true
                explicitNulls = false
                ignoreUnknownKeys = true
            }

        public fun decode(text: String): CookPayload? =
            try {
                WIRE.decodeFromString(serializer(), text)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }

        /** The dishes' recipes as a plan. `serveAt` is set by the caller; `equipment` starts as [suggestedEquipment]. */
        public fun make(
            dishes: List<CookingDish>,
            serveAt: Long = 0,
        ): CookPayload {
            val made = mutableListOf<Dish>()
            val steps = mutableListOf<Step>()
            dishes.take(MAX_DISHES).forEachIndexed { number, dish ->
                val key = key(number)
                val doc = dish.document
                made.add(Dish(key, doc.title, dish.servings ?: doc.servings, doc.ingredients.map { line(it, doc.servings, dish.servings) }))
                doc.steps.forEachIndexed { index, step ->
                    steps.add(
                        Step(
                            id = "$key/${step.id}",
                            dish = key,
                            text = step.text,
                            minutes = step.minutes,
                            handsOn = step.handsOn,
                            after = doc.waits(index).map { "$key/$it" },
                            equipment = step.equipment,
                        ),
                    )
                }
            }
            return CookPayload(serveAt = serveAt, equipment = suggestedEquipment(steps), dishes = made, steps = steps)
        }

        /**
         * Cooking step by step: nothing to fill in first and no schedule. Each step has its recipe's time, else the first
         * its words give, as a timer that waits for a tap.
         */
        public fun stepByStep(dishes: List<CookingDish>): CookPayload {
            val made = make(dishes)
            return made.copy(steps = made.steps.map { it.copy(minutes = it.minutes ?: timers(it.text).firstOrNull(), handsOn = null) })
        }

        /** The times a step's words give, in minutes, longest end of a range, each once. */
        public fun timers(text: String): List<Int> =
            RecipeReading
                .durations(text)
                .map { it.high }
                .filter { it in 1..CookPlan.MAX_MINUTES }
                .distinct()

        public fun key(number: Int): String = ('a' + number % 26).toString()

        /** One of each thing named, four hob rings, and never fewer than one step needs. A suggestion the person can change. */
        public fun suggestedEquipment(steps: List<Step>): Map<String, Int> {
            val result = linkedMapOf<String, Int>()
            for (step in steps) {
                for ((name, count) in step.equipment.groupingBy { it }.eachCount()) {
                    val usual = if (name.lowercase() == "hob") 4 else 1
                    result[name] = maxOf(result[name] ?: usual, count)
                }
            }
            return result
        }

        /** An ingredient line for the servings wanted: as written unless its amount and both servings are known. */
        public fun line(
            ingredient: RecipeDocument.Ingredient,
            from: Int?,
            to: Int?,
        ): String {
            if (from == null || to == null || from == to || ingredient.amount == null) return ingredient.text
            val scaled = RecipeMath.scale(ingredient.read, from.toLong(), to.toLong()) ?: return ingredient.text
            val amount = scaled.amount ?: return ingredient.text

            fun word(unit: RecipeMath.Unit): String =
                when (unit) {
                    RecipeMath.Unit.L -> "L"
                    RecipeMath.Unit.FLOZ -> "fl oz"
                    else -> unit.id
                }
            val shown = RecipeMath.show(amount, scaled.unit)
            var text = if (shown.rounded) "about ${shown.text}" else shown.text
            scaled.pack?.let { text += " × ${RecipeMath.show(RecipeMath.Amount(it.amount), it.unit).text} ${word(it.unit)}" }
            scaled.unit?.let { text += " ${word(it)}" }
            text += " ${ingredient.name}"
            ingredient.note?.let { text += ", $it" }
            if (ingredient.optional) text += " (optional)"
            return RecipeDocument.prefix(text, RecipeDocument.MAX_INGREDIENT_LINE)
        }
    }
}

// Time

/**
 * The device's clocks at one moment, in whole seconds. [mono] goes on through sleep and ignores changes to the phone's
 * time; it starts again when the phone does, which [boot] tells.
 */
@Serializable
public data class CookClock(
    public val wall: Long,
    public val mono: Long,
    public val boot: String,
) {
    /** Seconds from [earlier] to this: by the clock that can't be changed, unless the phone restarted in between. */
    public fun secondsSince(earlier: CookClock): Long =
        if (boot == earlier.boot && mono >= earlier.mono) mono - earlier.mono else wall - earlier.wall
}

/** What the session's time was when [clock] was read: the server's on a shared session, the phone's on one's own. */
@Serializable
public data class CookAnchor(
    public val time: Long,
    public val clock: CookClock,
) {
    public fun now(at: CookClock): Long = time + at.secondsSince(clock)
}

// The session

@Serializable
public data class CookEvent(
    public val id: String,
    public val kind: String,
    public val step: String,
    public val at: Long,
    public val by: String? = null,
    public val seq: Int = 0,
)

/** A tap not yet stored by the server. It is shown at once, at [at]; the server is told how long ago [clock] was. */
@Serializable
public data class CookQueuedTap(
    public val id: String,
    public val kind: String,
    public val step: String,
    public val at: Long,
    public val clock: CookClock,
    /** The last `seq` held at the tap. */
    public val seen: Int,
)

/** The kind's word on the wire. */
public val CookPlan.EventKind.wire: String get() = name.lowercase()

public fun cookEventKind(wire: String): CookPlan.EventKind? = CookPlan.EventKind.entries.firstOrNull { it.wire == wire }

/** Everything kept on disk. The timers follow from it, so they survive the app being closed. */
@Serializable
public data class CookSessionState(
    public val payload: CookPayload,
    public val startedAt: Long,
    /** In the plan's order. A deleted account leaves a placeholder, so nobody's steps move. */
    public val cooks: List<String>,
    public val me: String,
    public val names: Map<String, String> = emptyMap(),
    public val offProject: Set<String> = emptySet(),
    /** A lowercase uuid; null cooking alone. */
    public val projectId: String? = null,
    public val sessionId: String? = null,
    public val canTap: Boolean = true,
    /** The server's taps on a shared session; this device's own on a session alone. */
    public val events: List<CookEvent> = emptyList(),
    public val queue: List<CookQueuedTap> = emptyList(),
    public val lastSeq: Int = 0,
    public val anchor: CookAnchor,
    /** When the server's session ends by itself; null alone. */
    public val expiresAt: Long? = null,
    /** The step on screen, cooking alone without a schedule. */
    public val shown: String? = null,
) {
    public val isShared: Boolean get() = projectId != null

    /** False: a step has no time or the steps can't be put in order, so they are only listed and ticked off. */
    public val isScheduled: Boolean get() = payload.isComplete && CookPlan.validate(input) == null

    /** Cooking alone with no serving time: one step at a time, at the cook's own pace. */
    public val isStepByStep: Boolean get() = !isShared && !isScheduled

    /**
     * What [CookPlan] is given. Without a schedule, the missing answers are stand-ins that are never shown: no timer is
     * offered for such a step ([isTimed]) and nothing is planned.
     */
    public val input: CookPlan.Input
        get() {
            val complete = payload.isComplete
            val steps =
                payload.steps.mapIndexed { index, step ->
                    CookPlan.Step(
                        id = step.id,
                        minutes = step.minutes ?: 1,
                        handsOn = step.handsOn ?: true,
                        after =
                            if (complete) {
                                step.after
                            } else if (index == 0) {
                                emptyList()
                            } else {
                                listOf(payload.steps[index - 1].id)
                            },
                        equipment = if (complete) step.equipment else emptyList(),
                        dish = payload.dishTitle(step.dish),
                    )
                }
            return CookPlan.Input(steps, cooks, payload.serveAt, startedAt, payload.equipment)
        }

    public val plan: CookPlan.Plan
        get() =
            (if (payload.isComplete) CookPlan.plan(input) as? CookPlan.Outcome.Planned else null)?.plan
                ?: CookPlan.Plan(emptyList(), startedAt, startedAt, 0)

    public val allEvents: List<CookPlan.Event>
        get() =
            events.mapNotNull { e -> cookEventKind(e.kind)?.let { CookPlan.Event(it, e.step, e.at, e.by.orEmpty()) } } +
                queue.mapNotNull { t -> cookEventKind(t.kind)?.let { CookPlan.Event(it, t.step, t.at, me) } }

    public fun live(
        plan: CookPlan.Plan,
        now: Long,
    ): CookPlan.Live = CookPlan.live(input, plan, allEvents, now)

    /** Whether a step runs a timer. Without a schedule, only one whose time is known. */
    public fun isTimed(step: String): Boolean = payload.steps.firstOrNull { it.id == step }?.minutes != null

    /** Over: 12 hours after the serving time, as the server ends a shared one. */
    public fun isExpired(now: Long): Boolean = now >= (expiresAt ?: (maxOf(payload.serveAt, startedAt) + 12 * 3600))

    /** A tap's time on this phone: now, and after whatever it has of that step, so the replay keeps the order tapped. */
    public fun stamp(
        step: String,
        now: Long,
    ): Long {
        val last = (events.filter { it.step == step }.map { it.at } + queue.filter { it.step == step }.map { it.at }).maxOrNull()
        return maxOf(now, (last ?: (now - 1)) + 1)
    }

    /** Equipment a step would need while running or paused steps already hold it. */
    public fun clashes(
        starting: String,
        live: CookPlan.Live,
    ): List<String> {
        val wanted = payload.steps.firstOrNull { it.id == starting } ?: return emptyList()
        val busy =
            live.steps
                .filter { it.id != starting && (it.status == CookPlan.Status.RUNNING || it.status == CookPlan.Status.PAUSED) }
                .mapTo(HashSet()) { it.id }
        val held = payload.steps.filter { it.id in busy }.flatMap { it.equipment }
        return wanted.equipment
            .toSet()
            .filter { name -> wanted.equipment.count { it == name } + held.count { it == name } > (payload.equipment[name] ?: 0) }
            .sorted()
    }

    /**
     * How long [step]'s timer is once made [changedBy] minutes longer or shorter. One already started keeps at least a
     * minute to go.
     */
    public fun timer(
        step: CookPlan.StepState,
        changedBy: Int,
    ): Int {
        val minutes = payload.steps.firstOrNull { it.id == step.id }?.minutes ?: 0
        var change = changedBy.toLong()
        if (change < 0 && (step.status == CookPlan.Status.RUNNING || step.status == CookPlan.Status.PAUSED)) {
            change = -minOf(-change, maxOf(0L, (step.remaining ?: 0L) - 60) / 60)
        }
        return (minutes + change).coerceIn(1L, CookPlan.MAX_MINUTES.toLong()).toInt()
    }

    /** The step to show large: the one picked, else what this cook has in hand or should do next, else whatever is open. */
    public fun focus(
        live: CookPlan.Live,
        picked: String?,
    ): String? {
        if (picked != null && payload.steps.any { it.id == picked }) return picked
        if (isStepByStep && shown != null && payload.steps.any { it.id == shown }) return shown
        val mine = live.cooks.firstOrNull { it.id == me }
        (mine?.current ?: mine?.next ?: live.readyWaiting.firstOrNull())?.let { return it }
        // Something to do before someone else's timer.
        return listOf(CookPlan.Status.READY, CookPlan.Status.RUNNING, CookPlan.Status.PAUSED, CookPlan.Status.BLOCKED)
            .firstNotNullOfOrNull { status -> live.steps.firstOrNull { it.status == status } }
            ?.id
    }

    /** The open step to show after [step]: this cook's in planned order, else any. */
    public fun upNext(
        step: String?,
        live: CookPlan.Live,
        plan: CookPlan.Plan,
    ): String? {
        val planned = plan.steps.associateBy { it.id }
        val open =
            live.steps
                .filter { it.id != step && (it.status == CookPlan.Status.READY || it.status == CookPlan.Status.BLOCKED) }
                .sortedBy { planned[it.id]?.start ?: 0L }
                .map { it.id }
        return open.firstOrNull { planned[it]?.cook == me } ?: open.firstOrNull()
    }

    public companion object {
        /** Whether [kind] would change anything, so a second tap on a button is nothing. */
        public fun allows(
            kind: CookPlan.EventKind,
            status: CookPlan.Status,
        ): Boolean =
            when (kind) {
                CookPlan.EventKind.STARTED -> status == CookPlan.Status.READY || status == CookPlan.Status.BLOCKED
                CookPlan.EventKind.PAUSED -> status == CookPlan.Status.RUNNING
                CookPlan.EventKind.RESUMED -> status == CookPlan.Status.PAUSED
                CookPlan.EventKind.FINISHED -> status != CookPlan.Status.DONE
                CookPlan.EventKind.REOPENED -> status == CookPlan.Status.DONE
            }
    }
}

// Notifications

/** A timer's alert. It says which timer it was, as the cook may be on another step by then. */
public data class CookAlert(
    public val id: String,
    public val seconds: Long,
    public val title: String,
    public val body: String,
) {
    public companion object {
        public const val PREFIX: String = "clearlist.cook."
        public const val MAX: Int = 20

        /** [step]'s alert, [seconds] from now; null for a step the session doesn't have. */
        public fun of(
            state: CookSessionState,
            step: String,
            seconds: Long,
        ): CookAlert? {
            val held = state.payload.steps.firstOrNull { it.id == step } ?: return null
            return CookAlert(
                id = PREFIX + held.id,
                seconds = seconds,
                title = "Time's up: ${CookAlertText.label(held.text, held.minutes)}",
                body = CookAlertText.body(state.payload.dishTitle(held.dish)),
            )
        }

        /** The alerts that should be pending: one for each running timer with time left. None for someone only watching. */
        public fun wanted(
            state: CookSessionState?,
            now: Long,
        ): List<CookAlert> {
            if (state == null || !state.canTap || state.isExpired(now)) return emptyList()
            return state
                .live(state.plan, now)
                .steps
                .filter { it.status == CookPlan.Status.RUNNING && state.isTimed(it.id) && (it.remaining ?: 0) > 0 }
                .mapNotNull { of(state, it.id, it.remaining ?: 0) }
                .sortedWith(compareBy<CookAlert> { it.seconds }.thenBy { it.id })
                .take(MAX)
        }
    }
}

/** An alert's words, as iOS writes them (`CookingText.alertBody` and `label`, UtilitiesCookSession.swift). */
public object CookAlertText {
    public const val MAX_LABEL: Int = 60

    private val JOINING =
        setOf("for", "about", "around", "another", "a", "further", "at", "least", "up", "to", "roughly", "approximately", "over", "and")
    private val LEADING = setOf("after", "in", "within", "every")

    public fun body(dish: String): String = if (dish.isEmpty()) "Check the food." else "$dish. Check the food."

    /**
     * What a timer is for, short enough for an alert: the step's words up to the time they give, without it ("Simmer the
     * sauce" from "Simmer the sauce for 10 minutes, then stir"). The sentence whose time is [minutes], else the first.
     */
    public fun label(
        text: String,
        minutes: Int?,
    ): String {
        val sentences = text.split('.', '!', '?', '\n').map(SwiftText::trimmedOfSpaces).filter { it.isNotEmpty() }

        fun time(sentence: String) = RecipeReading.durations(sentence).firstOrNull { it.high == minutes }
        val timed = sentences.firstOrNull { time(it) != null }
        var label = timed ?: sentences.firstOrNull() ?: SwiftText.trimmed(text)
        val found = timed?.let(::time)?.let { label.indexOf(it.text) } ?: -1
        if (found >= 0) {
            val words =
                label
                    .substring(0, found)
                    .split(' ')
                    .filter { it.isNotEmpty() }
                    .dropLastWhile { SwiftText.lowercased(it) in JOINING }
            // "After 5 minutes, add the garlic" says nothing before the time.
            if (words.size > 1 || words.firstOrNull()?.let { SwiftText.lowercased(it) !in LEADING } == true) {
                label = words.joinToString(" ")
            }
        }
        label = label.trimEnd(',', ';', ':', ' ')
        if (label.graphemeCount() <= MAX_LABEL) return label
        return label.graphemePrefix(MAX_LABEL).substringBeforeLast(' ') + "…"
    }
}

// The wire

/** What `clearlist_cook_start` and `_sync` answer (§16.6). */
public data class CookReply(
    public val sessionId: String?,
    public val now: Long,
    public val startedAt: Long? = null,
    public val expiresAt: Long? = null,
    public val endedAt: Long? = null,
    /** Only when `p_after` was 0. */
    public val plan: String? = null,
    public val cooks: List<Cook> = emptyList(),
    public val events: List<CookEvent> = emptyList(),
) {
    public data class Cook(
        public val id: String?,
        public val onProject: Boolean,
    )

    /** Cooks as [CookPlan] takes them: a distinct placeholder for each null id. */
    public val cookIds: List<String> get() = cooks.mapIndexed { index, cook -> cook.id?.lowercase() ?: "$GONE$index" }

    public companion object {
        /** A deleted account's place among the cooks. */
        public const val GONE: String = "gone-"

        public fun decode(body: String): CookReply? {
            val root = jsonObjectOf(body) ?: return null
            val now = root.long("now") ?: return null
            val cooks =
                root.objects("cooks")?.map { Cook(it.string("id"), (it["onProject"] as? JsonPrimitive)?.booleanOrNull ?: return null) }
            val events =
                root.objects("events")?.map {
                    CookEvent(
                        id = it.string("id")?.lowercase() ?: return null,
                        kind = it.string("kind") ?: return null,
                        step = it.string("step") ?: return null,
                        at = it.long("at") ?: return null,
                        by = it.string("by")?.lowercase(),
                        seq = it.long("seq")?.toInt() ?: 0,
                    )
                }
            return CookReply(
                root.string("sessionId"),
                now,
                root.long("startedAt"),
                root.long("expiresAt"),
                root.long("endedAt"),
                root.string("plan"),
                cooks.orEmpty(),
                events.orEmpty(),
            )
        }

        private fun JsonObject.long(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull

        private fun JsonObject.objects(key: String): List<JsonObject>? =
            (get(key) as? JsonArray)?.map { element: JsonElement -> element as? JsonObject ?: JsonObject(emptyMap()) }
    }
}

/** Why a call didn't give a session (§16.7). */
public enum class CookRefusal {
    /** Not on the project, or it is gone: drop the queue and the local copy. */
    FORBIDDEN,

    /** A viewer: drop the queue and go on watching. */
    READ_ONLY,

    /** The server has no cooking together yet. */
    UNAVAILABLE,
    NOT_A_PROJECT,
    NOT_A_COOK,
    TOO_MANY,
    INVALID,

    /** No answer, signed out, or "try again later": keep the queue. */
    OFFLINE,
    ;

    public companion object {
        public fun from(
            status: Int,
            body: String,
        ): CookRefusal {
            val json = jsonObjectOf(body)

            if (status == 404 && json.string("code") == "PGRST202") return UNAVAILABLE
            return when (json.string("hint")) {
                "forbidden" -> FORBIDDEN
                "read_only" -> READ_ONLY
                "not_a_project" -> NOT_A_PROJECT
                "not_a_cook" -> NOT_A_COOK
                "too_many" -> TOO_MANY
                "invalid_request" -> INVALID
                else -> OFFLINE
            }
        }
    }
}

// Words built from numbers. The sentences around them are the screens' strings.

public object CookingTimes {
    /** "4:05", "1:02:00". */
    public fun clock(seconds: Long): String {
        val s = maxOf(0L, seconds)

        fun two(n: Long) = n.toString().padStart(2, '0')
        return if (s >= 3600) "${s / 3600}:${two(s / 60 % 60)}:${two(s % 60)}" else "${s / 60}:${two(s % 60)}"
    }

    /** Hours and minutes, rounded up to a minute. */
    public fun hoursAndMinutes(seconds: Long): Pair<Long, Long> {
        val minutes = (maxOf(0L, seconds) + 59) / 60
        return minutes / 60 to minutes % 60
    }
}

// Before starting

/**
 * The plan as the review screen shows it (iOS `CookingReview.draft`): the dishes with the person's equipment counts,
 * served at [serveAt], else at the earliest the plan allows, to the next five minutes.
 */
public data class CookDraft(
    public val payload: CookPayload,
    /** Null: there is no schedule, and the steps are only listed. */
    public val plan: CookPlan.Plan? = null,
    public val problem: CookPlan.Failure? = null,
) {
    public companion object {
        public fun of(
            dishes: List<CookingDish>,
            equipment: Map<String, Int>,
            serveAt: Long?,
            opened: Long,
            cooks: List<String>,
        ): CookDraft {
            val made = CookPayload.make(dishes)
            val counts = made.equipment.mapValues { equipment[it.key] ?: it.value }
            val payload = made.copy(equipment = counts, serveAt = opened)

            fun input(at: Long) =
                CookSessionState(
                    payload.copy(serveAt = at),
                    startedAt = opened,
                    cooks = cooks,
                    me = cooks.first(),
                    anchor = CookAnchor(opened, CookClock(opened, 0, "")),
                ).input
            if (!payload.isComplete || payload.steps.isEmpty()) return CookDraft(payload)
            val soonest =
                when (val outcome = CookPlan.plan(input(opened))) {
                    is CookPlan.Outcome.Refused -> return CookDraft(payload, problem = outcome.failure)
                    is CookPlan.Outcome.Planned -> outcome.plan
                }
            val at = serveAt ?: ((soonest.finish + 299) / 300 * 300)
            val plan = (CookPlan.plan(input(at)) as? CookPlan.Outcome.Planned)?.plan
            return CookDraft(payload.copy(serveAt = at), plan)
        }

        /** What more than one step wants at once: the equipment, how many steps need it, and how many there are. */
        public fun sharing(payload: CookPayload): List<Triple<String, Int, Int>> =
            payload.equipment.keys.sorted().mapNotNull { name ->
                val uses = payload.steps.count { name in it.equipment }
                val count = payload.equipment[name] ?: 0
                if (uses > count) Triple(name, uses, count) else null
            }
    }
}

// Away from the cooking screen

/** A session time on this phone's clock, which a shared session's server may not agree with. */
public fun CookSessionState.wallTime(time: Long): Long = time - anchor.time + anchor.clock.wall

/**
 * The one step the notification and the watch show (iOS `CookingGlance.make`): the step in hand and its timer, and no more
 * of the recipe. Cooking step by step, a running timer comes first, the one that ends soonest: it is what a phone put
 * down is waiting for. Null when nothing is cooking or every step is done.
 */
public fun CookingGlance.Companion.make(
    state: CookSessionState?,
    now: Long,
): CookingGlance? {
    if (state == null || state.isExpired(now)) return null
    val live = state.live(state.plan, now)
    val open = live.steps.filter { it.status != CookPlan.Status.DONE }
    val timer =
        if (state.isStepByStep) {
            open
                .filter { it.status == CookPlan.Status.RUNNING && state.isTimed(it.id) }
                .minWithOrNull(compareBy({ it.remaining ?: 0 }, { it.id }))
        } else {
            null
        }
    val shown = state.focus(live, null)?.takeIf { id -> open.any { it.id == id } }
    val focus = timer?.id ?: shown ?: open.firstOrNull()?.id ?: return null
    val number = state.payload.steps.indexOfFirst { it.id == focus }
    val step = live.steps.firstOrNull { it.id == focus } ?: return null
    if (number < 0) return null
    val status =
        when (step.status) {
            CookPlan.Status.RUNNING -> CookingGlance.Status.RUNNING
            CookPlan.Status.PAUSED -> CookingGlance.Status.PAUSED
            CookPlan.Status.BLOCKED -> CookingGlance.Status.WAITING
            CookPlan.Status.READY, CookPlan.Status.DONE -> CookingGlance.Status.READY
        }
    val timed = state.isTimed(focus) && (status == CookingGlance.Status.RUNNING || status == CookingGlance.Status.PAUSED)
    val remaining = if (timed) maxOf(0, step.remaining ?: 0) else null
    return CookingGlance(
        stepId = focus,
        text = RecipeDocument.prefix(state.payload.steps[number].text, CookingGlance.MAX_TEXT),
        number = number + 1,
        total = state.payload.steps.size,
        status = status,
        remaining = remaining,
        endsAt =
            remaining?.takeIf { status == CookingGlance.Status.RUNNING }?.let { Instant.ofEpochSecond(state.wallTime(now) + it) },
        expiresAt =
            Instant.ofEpochSecond(state.wallTime(state.expiresAt ?: (maxOf(state.payload.serveAt, state.startedAt) + 12 * 3600))),
        canTap = state.canTap,
    )
}
