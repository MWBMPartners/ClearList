package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.CaptureMeaning
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationLearning
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.core.featureslogic.FilingRule
import com.mwbm.clearlist.core.featureslogic.MeaningLearning
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
 * What this phone remembers about where a person puts things of any kind (ARCHITECTURE A12, UNI-03; iOS `FilingMemory`,
 * UtilitiesFilingMemory.swift): their own choices, the rules they wrote or accepted, and the suggested lists they turned down.
 * Per account, never sent. Only a choice the person made themselves is recorded.
 */
public class FilingMemory(
    private val prefs: PreferenceStore,
    private val account: String,
) {
    @Serializable
    private data class Kept(
        /** A learned key's words as they were read, for showing it and for making a rule of it. */
        val labels: Map<String, String> = emptyMap(),
        /** Items the person chose the list for (lower-case ids), oldest first. */
        val chosen: List<String> = emptyList(),
        val rules: List<StoredFilingRule> = emptyList(),
        val refused: List<String> = emptyList(),
    )

    private val meanings = InboxMeaningStore(prefs, account)

    private fun load(): Kept =
        prefs.getString(key(account))?.let { runCatching { JSON.decodeFromString(Kept.serializer(), it) }.getOrNull() } ?: Kept()

    private fun change(body: (Kept) -> Kept) {
        prefs.putString(key(account), JSON.encodeToString(Kept.serializer(), body(load())))
    }

    public val rules: List<StoredFilingRule> get() = load().rules

    public val chosen: Set<String> get() = load().chosen.toSet()

    public val refused: List<String> get() = load().refused

    /** Whether there is anything to reset. */
    public val isEmpty: Boolean get() = rules.isEmpty() && meanings.state.state.entries.isEmpty()

    /** The person saved [item], which means [meaning], to [choice]. */
    public fun record(
        meaning: CaptureMeaning,
        item: UUID,
        choice: Destination,
        today: Int,
    ) {
        meanings.state = MeaningLearning.record(meanings.state, account, meaning, choice, today)
        val learnt = keys(meaning)
        val words = meaning.concepts.associateBy { concept -> keys(CaptureMeaning(null, null, listOf(concept))).firstOrNull() }
        val known = meanings.state.state.entries.map { it.key }.toSet()
        change { kept ->
            val labels = kept.labels.toMutableMap()
            for (key in learnt) (if (key.startsWith("what:")) meaning.type else words[key])?.let { labels[key] = it }
            val id = item.toString()
            kept.copy(labels = labels.filterKeys { it in known }, chosen = (kept.chosen - id + id).takeLast(MAX_CHOSEN))
        }
    }

    /** The person took that save back. */
    public fun forget(
        meaning: CaptureMeaning,
        item: UUID,
        choice: Destination,
    ) {
        meanings.state = MeaningLearning.undo(meanings.state, account, meaning, choice)
        change { it.copy(chosen = it.chosen - item.toString()) }
    }

    /** The keys a thing like this is learned under. */
    private fun keys(meaning: CaptureMeaning): List<String> =
        MeaningLearning.record(null, account, meaning, Destination(false, "list", null), 0).state.entries.map { it.key }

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

    public fun remove(rule: String) {
        change { kept -> kept.copy(rules = kept.rules.filterNot { it.id == rule }) }
    }

    /** Rules and what was learned, both gone. */
    public fun reset() {
        meanings.state = meanings.state.copy(state = DestinationLearningState())
        prefs.remove(key(account))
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

        val JSON = Json { ignoreUnknownKeys = true }
        const val MAX_CHOSEN = 500
        const val MAX_RULES = 100
        const val MAX_WORDS = 40
    }
}
