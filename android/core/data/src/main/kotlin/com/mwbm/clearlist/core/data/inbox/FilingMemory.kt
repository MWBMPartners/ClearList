package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.CaptureMeaning
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationLearning
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.core.featureslogic.FilingRule
import com.mwbm.clearlist.core.featureslogic.MeaningLearning
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.json
import com.mwbm.clearlist.core.sync.putJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** A rule the person wrote, or accepted from what was learned ([origin]: written or accepted). */
@Serializable
public data class StoredFilingRule(
    val id: String,
    val origin: String,
    val type: String? = null,
    val concepts: List<String>? = null,
    val kind: String? = null,
    val target: String? = null,
) {
    /** What the rule is about, in the person's or the item's own words. */
    public val about: String get() = (listOfNotNull(type) + concepts.orEmpty()).joinToString(", ")

    public val destination: Destination get() = Destination(false, kind, target)

    public val rule: FilingRule get() = FilingRule(origin, type, concepts, target = destination)
}

/**
 * What this phone keeps of the switch that lets the AI see the lists (A13; iOS `AIListState`). Signing out, another account
 * and "Delete Smart Inbox Data" remove it.
 */
@Serializable
public data class AiListState(
    val isOn: Boolean = false,
    /** The locks as the server has them, "private" or "open", by list id. */
    val saved: Map<String, String> = emptyMap(),
    /** The server has said what they are, to this phone. */
    val locksRead: Boolean = false,
    /** The person's taps the server hasn't taken yet. */
    val pending: Map<String, String> = emptyMap(),
    /** The menu the server holds, as it was sent; null: none. */
    val sent: String? = null,
    /** The day it was sent: the server drops one not sent for 90 days. */
    val sentDay: Int? = null,
    /** The server reads captures with a menu. False: none is sent. */
    val hasMenu: Boolean? = null,
    /** Lists the server left out of the menu as shared or sensitive: they read as private here too. */
    val heldBack: Map<String, String> = emptyMap(),
    /** By list id: the name each unlocked list was unlocked under. */
    val openedAs: Map<String, String> = emptyMap(),
    /** Shared lists whose name changed under an unlock: private until the person unlocks them again. */
    val renamed: Set<String> = emptySet(),
    /** The step after agreeing isn't finished: no list is sent until Done. */
    val isReviewDue: Boolean = false,
    /** The one suggestion to turn it on: "due" to be shown, "done" never again. Null: nothing has called for it. */
    val offer: String? = null,
) {
    public fun isRenamed(
        id: String,
        name: String,
    ): Boolean = id in renamed || openedAs[id]?.let { it != name } == true
}

/**
 * What this phone remembers about where a person puts things of any kind (ARCHITECTURE A12, UNI-03; iOS `FilingMemory`,
 * UtilitiesFilingMemory.swift): their own choices, the rules they wrote or accepted, and the suggested lists they turned down.
 * Per account, never sent. Only a choice the person made themselves is recorded.
 */
public class FilingMemory(
    private val prefs: PreferenceStore,
    private val account: String,
    private val clock: () -> Instant = Instant::now,
) {
    @Serializable
    private data class Kept(
        /** A learned key's words as they were read, for showing it and for making a rule of it. */
        val labels: Map<String, String> = emptyMap(),
        /** Items the person chose the list for (lower-case ids), oldest first. */
        val chosen: List<String> = emptyList(),
        /** What the reading said a person would keep each of [chosen] under, for those it said it of. */
        val keptUnder: Map<String, List<String>> = emptyMap(),
        val rules: List<StoredFilingRule> = emptyList(),
        val refused: List<String> = emptyList(),
        /** What the lists were read to be for; null: the person hasn't turned that on. */
        val about: ListsAbout? = null,
        /** The setting was turned off and the server hasn't heard yet that the agreement is withdrawn. */
        val withdrawsAbout: Boolean = false,
        /** The switch that lets the AI see the lists, and the locks. Absent: never touched. */
        val ai: AiListState? = null,
        /** What the inbox filed by itself, and what the person's own filing showed. */
        val byItself: FilingLearned = FilingLearned(),
    )

    private val meanings = InboxMeaningStore(prefs, account)

    private fun load(): Kept = prefs.json(key(account), Kept.serializer(), JSON) ?: Kept()

    private fun change(body: (Kept) -> Kept) {
        // The lists are read in the background while the person may change something here.
        synchronized(LOCK) { prefs.putJson(key(account), Kept.serializer(), body(load()), JSON) }
    }

    public val rules: List<StoredFilingRule> get() = load().rules

    public val chosen: Set<String> get() = load().chosen.toSet()

    /** By item id: the words each chosen item is kept under ([PurposeItem.belongs]). */
    public val keptUnder: Map<String, List<String>> get() = load().keptUnder

    public val refused: List<String> get() = load().refused

    /** What the lists were read to be for; null while that setting is off (API_CONTRACT §17.9). */
    public val about: ListsAbout? get() = load().about

    /** Turned off here, and the server is still to be told. */
    public val withdrawsAbout: Boolean get() = load().withdrawsAbout

    public val byItself: FilingLearned get() = load().byItself

    public fun changeByItself(body: (FilingLearned) -> FilingLearned): Unit = change { it.copy(byItself = body(it.byItself)) }

    /** [AiListState]; null when never touched. */
    public val ai: AiListState? get() = load().ai

    public fun changeAi(body: (AiListState) -> AiListState): Unit = change { it.copy(ai = body(it.ai ?: AiListState())) }

    /** The person renamed a list on this phone: it stays unlocked under its new name. */
    public fun renamedHere(
        list: String,
        old: String,
        name: String,
    ) {
        if (ai?.openedAs?.get(list) == old) changeAi { it.copy(openedAs = it.openedAs + (list to name)) }
    }

    public fun removeAi(): Unit = change { it.copy(ai = null) }

    /** Changes what was read; nothing while the setting is off. */
    public fun changeAbout(body: (ListsAbout) -> ListsAbout): Unit = change { it.copy(about = it.about?.let(body)) }

    /** The setting: on starts with nothing read, off drops every word. [withdraws]: the server is still to be told. */
    public fun setAbout(
        on: Boolean,
        withdraws: Boolean = false,
    ): Unit = change { it.copy(about = if (on) ListsAbout() else null, withdrawsAbout = withdraws) }

    /** Whether there is anything to reset. */
    public val isEmpty: Boolean get() =
        rules.isEmpty() &&
            keptUnder.isEmpty() &&
            about?.lists?.values?.any { it.words.isNotEmpty() } != true &&
            byItself.placed.isNullOrEmpty() &&
            meanings.state.state.entries
                .isEmpty()

    /**
     * The person saved [item], which means [meaning], to [choice]; [belongs] is what the reading said they would keep it
     * under. The words stay with the item, so they count for whichever list it is on.
     */
    public fun record(
        meaning: CaptureMeaning,
        item: UUID,
        choice: Destination,
        today: Int,
        belongs: List<String> = emptyList(),
    ) {
        meanings.state = MeaningLearning.record(meanings.state, account, meaning, choice, today)
        val learnt = keys(meaning)
        val words = meaning.concepts.associateBy { concept -> keys(CaptureMeaning(null, null, listOf(concept))).firstOrNull() }
        val known =
            meanings.state.state.entries
                .map { it.key }
                .toSet()
        change { kept ->
            val labels = kept.labels.toMutableMap()
            for (key in learnt) (if (key.startsWith("what:")) meaning.type else words[key])?.let { labels[key] = it }
            val id = item.toString()
            val chosen = (kept.chosen - id + id).takeLast(MAX_CHOSEN)
            val under =
                belongs
                    .map { words ->
                        words
                            .split(Regex("\\s+"))
                            .filter { it.isNotEmpty() }
                            .joinToString(" ")
                            .take(MAX_WORDS)
                    }.filter { it.isNotEmpty() }
                    .distinct()
                    .take(MAX_BELONGS)
            val all = if (under.isEmpty()) kept.keptUnder - id else kept.keptUnder + (id to under)
            val held = chosen.toSet()
            kept.copy(labels = labels.filterKeys { it in known }, chosen = chosen, keptUnder = all.filterKeys { it in held })
        }
    }

    /**
     * The person moved a saved item from one list to another themselves: it counts as one save there, and no longer as one
     * where it was. What it is kept under stays with the item.
     */
    public fun moved(
        meaning: CaptureMeaning,
        item: UUID,
        from: Destination,
        to: Destination,
        today: Int,
    ) {
        val under = keptUnder[item.toString()].orEmpty()
        meanings.state = MeaningLearning.undo(meanings.state, account, meaning, from)
        record(meaning, item, to, today, under)
    }

    /**
     * The person took that move back: what it taught goes. A save it replaced is not counted again, so undoing can only
     * leave less to choose by, never more.
     */
    public fun unmoved(
        meaning: CaptureMeaning,
        to: Destination,
    ) {
        meanings.state = MeaningLearning.undo(meanings.state, account, meaning, to)
    }

    /** The person took that save back. */
    public fun forget(
        meaning: CaptureMeaning,
        item: UUID,
        choice: Destination,
    ) {
        meanings.state = MeaningLearning.undo(meanings.state, account, meaning, choice)
        change { it.copy(chosen = it.chosen - item.toString(), keptUnder = it.keptUnder - item.toString()) }
    }

    /** The keys a thing like this is learned under. */
    private fun keys(meaning: CaptureMeaning): List<String> =
        MeaningLearning
            .record(null, account, meaning, Destination(false, "list", null), 0)
            .state.entries
            .map { it.key }

    public fun learned(today: Int): List<DestinationRule> = DestinationLearning.rules(meanings.state.state, today)

    public fun words(rule: DestinationRule): String = load().labels[rule.key] ?: rule.key.substringAfter(':')

    /** What was learned becomes a rule, because the person asked for it. It stops being listed as learned. */
    public fun accept(learned: DestinationRule) {
        val words = words(learned)
        val isType = learned.key.startsWith("what:")
        add("accepted", words.takeIf { isType }, listOf(words).takeUnless { isType }, learned.choice)
        forgetLearned(learned.key)
    }

    /** A rule the person wrote: things about [words] go to [target]. One about the same words replaces it. */
    public fun write(
        words: String,
        target: Destination,
    ) {
        val clean = words.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (usable(clean)) add("written", null, listOf(clean.take(MAX_WORDS)), target)
    }

    /** Whether there is a word in this worth comparing. */
    public fun usable(words: String): Boolean = keys(CaptureMeaning(null, null, listOf(words))).isNotEmpty()

    private fun add(
        origin: String,
        type: String?,
        concepts: List<String>?,
        target: Destination,
    ) {
        change { kept ->
            val rule = StoredFilingRule(UUID.randomUUID().toString(), origin, type, concepts, target.kind, target.id)
            kept.copy(rules = (kept.rules.filterNot { it.type == type && it.concepts == concepts } + rule).takeLast(MAX_RULES))
        }
    }

    public fun forgetLearned(key: String) {
        meanings.state = meanings.state.copy(state = DestinationLearning.reset(meanings.state.state, key))
    }

    /** Forgets what these items are kept under. The lists they were chosen for stay as they are. */
    public fun forgetKeptUnder(items: Collection<String>) {
        change { it.copy(keptUnder = it.keptUnder - items.toSet()) }
    }

    public fun remove(rule: String) {
        change { kept -> kept.copy(rules = kept.rules.filterNot { it.id == rule }) }
    }

    /** Rules and what was learned, both gone. The setting for reading the lists stays as the person has it. */
    public fun reset() {
        meanings.state = meanings.state.copy(state = DestinationLearningState())
        // What the inbox already holds isn't learned from again.
        val since = FilingLearned(placedSince = clock().truncatedTo(ChronoUnit.SECONDS).toString())
        change { Kept(about = it.about?.cleared(), withdrawsAbout = it.withdrawsAbout, ai = it.ai, byItself = since) }
    }

    /** "Forget What You've Learned": a rule the person wrote isn't something learned, so it stays. */
    public fun forgetLearning() {
        val written = rules.filter { it.origin == "written" }
        reset()
        if (written.isNotEmpty()) change { it.copy(rules = written) }
    }

    public fun refuse(cluster: String) {
        change { it.copy(refused = (it.refused - cluster + cluster).takeLast(MAX_RULES)) }
    }

    private companion object {
        fun key(account: String) = "clearlist.filing.$account"

        val LOCK = Any()

        val JSON = Json { ignoreUnknownKeys = true }
        const val MAX_CHOSEN = 500
        const val MAX_RULES = 100
        const val MAX_WORDS = 40
        const val MAX_BELONGS = 6
    }
}
