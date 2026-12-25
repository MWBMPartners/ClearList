package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.AgreedPattern
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.FiledThing
import com.mwbm.clearlist.core.featureslogic.FilingPatterns
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.PlacedThing
import com.mwbm.clearlist.core.featureslogic.RefusedPattern
import com.mwbm.clearlist.core.featureslogic.ThingKinds
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxImportRow
import com.mwbm.clearlist.core.sync.string
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.UUID

// What ClearList V2 files without being asked about (iOS `InboxSelfFiling`, UtilitiesInboxSelfFiling.swift): receipts and
// recipes, which have one place each, and things like those the person has always put in one list, once they said yes to that
// (`FilingPatterns`). One the server says a person should look at first still waits, as does a type set to "Always ask".

public object InboxSelfFiling {
    /** Set to "Always ask" (or to be suggested), a type waits; any other level lets it be saved. */
    public val types: Map<String, String> = mapOf("receipt.create" to "receipt", "recipe.create" to "recipe")

    /** What goes to a list, and so what the person's filing is learned from. */
    public val placed: Set<String> = setOf("item.save", "list.add_link", "list.add_items", "trip.add_plans")

    /** It may be one they have already, a figure on it couldn't be checked, or a rule or the server's operator holds it. */
    private val holds =
        (
            "possible_duplicate possible_amendment validation_failed conflict user_edited rule_conflict rule_dismiss sensitive " +
                "external_action shared_target domain_paused"
        ).split(' ').toSet()

    public fun asks(level: String?): Boolean = level == "ask" || level == "suggest"

    private fun isClear(action: InboxActionRow): Boolean {
        val match = action.match as? JsonObject

        fun isTrue(key: String) = (match?.get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
        return action.state == "proposed" &&
            strings(match?.get("policy_reasons")).none { it in holds } &&
            action.question !is JsonObject &&
            (match?.get("field_flags") as? JsonArray)?.isEmpty() != false &&
            !isTrue("possible_amendment") &&
            !isTrue("suggestion_only")
    }

    /** Whether a receipt or a recipe is saved now. */
    public fun files(
        action: InboxActionRow,
        levels: Map<String, String>,
    ): Boolean = types[action.kind]?.let { !asks(levels[it]) } == true && isClear(action)

    /**
     * Whether an agreed pattern may place it. Beside something else to decide, such as details for a thing they have, the
     * person chooses between the two; one that came back is theirs to say as well.
     */
    public fun mayPlace(
        action: InboxActionRow,
        beside: List<InboxActionRow>,
    ): Boolean =
        action.kind in placed &&
            isClear(action) &&
            action.handedBack == null &&
            beside.all { it.kind == action.kind || it.state != "proposed" }

    /** What the thing is, from its reading or its page. [row]: the capture it came with. */
    public fun thing(
        action: InboxActionRow,
        row: InboxImportRow?,
        kinds: ThingKinds,
    ): FiledThing {
        val payload = action.applyPayload as? JsonObject
        val title = payload.string("title")
        val subject = subjectOf(row?.understanding, payload?.get("facts") as? JsonObject)

        fun read(
            title: String?,
            facts: ItemFacts,
        ) = kinds.thing(
            title,
            facts.type,
            facts.concepts,
            strings(subject?.get("belongs")),
            facts.fields.mapNotNull { field -> (field.value as? ItemFacts.Value.Text)?.let { field.label to it.text } },
            InboxDetails.of(row?.details)?.provider?.let(InboxProviders::name),
        )

        fun facts(json: JsonElement?) = factsOf((json as? JsonObject)?.let { JsonObject(it - "source").toString() }) ?: ItemFacts()
        return when (action.kind) {
            "list.add_link" -> {
                val page = kinds.thing(title, payload.string("url"))
                val said = subject?.get("facts") ?: return page
                read(title, facts(said)).joined(page)
            }
            "list.add_items" ->
                kinds.thing((payload?.get("items") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject).string("name") })
            "trip.add_plans" -> {
                val plan = ((action.plansPayload as? JsonObject)?.get("plans") as? JsonArray)?.firstOrNull() as? JsonObject
                read(plan.string("title"), ItemFacts(type = InboxDetails.of(row?.details)?.subtype))
            }
            else -> read(title, facts(payload?.get("facts")))
        }
    }

    private fun strings(json: JsonElement?): List<String> =
        (json as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
}

/** "T-Shirt from Abercrombie: the last 5 went to Summer": what the inbox asks once. */
public data class FilingOffer(
    val found: FilingPatterns.Found,
    /** The pattern in words, and the list's name. */
    val about: String,
    val list: String,
    /** Other people see that list. */
    val shared: Boolean,
)

/** Something ClearList filed without being asked. */
@Serializable
public data class SelfFiled(
    /** The inbox action. */
    val id: String,
    /** The pattern it went by and the place, until the person puts it elsewhere. Null for a receipt or a recipe. */
    val rule: String? = null,
    val place: String? = null,
    /** That pattern in words. */
    val about: String? = null,
)

/** "list:<id>", as [PlacedThing] keeps it. */
internal val Destination.place: String? get() = if (kind != null && id != null) "$kind:$id" else null

internal fun destinationAt(place: String): Destination? {
    val parts = place.split(':', limit = 2).filter { it.isNotEmpty() }
    return if (parts.size == 2) Destination(false, parts[0], parts[1]) else null
}

/**
 * What this device filed and was told, part of [FilingMemory] (iOS's fields of the same names, and the extension of
 * `FilingMemory` in UtilitiesInboxSelfFiling.swift). Each change answers a new value.
 */
@Serializable
public data class FilingLearned(
    /** What this device filed without being asked, oldest first. */
    val itself: List<SelfFiled>? = null,
    /** What the person put somewhere from the inbox themselves, oldest first. */
    val placed: List<PlacedThing>? = null,
    /** What was placed before this says nothing: they asked for it to be forgotten, or it is too long ago. A server time. */
    val placedSince: String? = null,
    val agreed: List<AgreedPattern>? = null,
    val declined: List<RefusedPattern>? = null,
) {
    /** Where something from the inbox is now, null when its save was taken back, and when that was last said. */
    public data class Standing(
        val id: String,
        val place: String?,
        val at: String,
    )

    /**
     * What the person placed, moved or took back since the last look. What ClearList filed teaches nothing until they put it
     * elsewhere, and then the pattern it went by is forgotten. [standings]: oldest first.
     */
    public fun look(
        standings: List<Standing>,
        thing: (String) -> FiledThing,
    ): FilingLearned {
        val now = placed.orEmpty().toMutableList()
        val filed = itself.orEmpty().toMutableList()
        val known = now.mapTo(HashSet()) { it.id }
        var rules = agreed
        var since = placedSince

        // The person's own word on where things like it go.
        fun add(new: PlacedThing) {
            val rule = FilingPatterns.place(new.thing, rules.orEmpty(), now)
            if (rule != null && rule.place != new.place) rules = rules?.filterNot { it.id == rule.id }
            now += new
        }
        for (one in standings) {
            val at = if (one.id in known) now.indexOfFirst { it.id == one.id } else -1
            val mine = filed.indexOfFirst { it.id == one.id }
            if (at >= 0) {
                if (now[at].place == one.place.orEmpty()) continue
                val old = now.removeAt(at)
                if (one.place != null) add(old.copy(place = one.place)) else known -= one.id
            } else if (mine >= 0) {
                val rule = filed[mine].rule
                if (rule == null || filed[mine].place == one.place) continue
                rules = rules?.filterNot { it.id == rule }
                filed[mine] = filed[mine].copy(rule = null, place = null)
                add(PlacedThing(one.id, thing(one.id), one.place.orEmpty()))
                known += one.id
            } else if (one.place != null && since.let { it == null || one.at > it }) {
                add(PlacedThing(one.id, thing(one.id), one.place))
                known += one.id
            }
        }
        val over = now.size - FilingPatterns.MOST
        if (over > 0) {
            // Older ones aren't taken for new the next time.
            val gone = now.take(over).mapTo(HashSet()) { it.id }
            since = standings.filter { it.id in gone }.maxOfOrNull { it.at }?.let { maxOf(it, since.orEmpty()) } ?: since
            now.subList(0, over).clear()
        }
        return FilingLearned(
            itself = if (itself != null) filed else null,
            placed = if (placed != null || now.isNotEmpty()) now else null,
            placedSince = since,
            agreed = rules,
            declined = declined,
        )
    }

    /**
     * What to offer filing by itself, from the newest things they placed. Null while nothing is sure, and for a while after
     * "Not Now". [asks]: whether they want to be asked about that thing.
     */
    public fun offer(asks: (String) -> Boolean = { false }): FilingPatterns.Found? {
        val things = placed.orEmpty()
        for (one in things.takeLast(8).asReversed()) {
            if (asks(one.id) || FilingPatterns.place(one.thing, agreed.orEmpty(), things) != null) continue
            val found = FilingPatterns.found(one.thing, things) ?: continue
            val isDeclined =
                declined.orEmpty().any { it.place == found.place && it.pattern.fits(one.thing) && found.run < it.run + ASK_AGAIN }
            if (!isDeclined) return found
        }
        return null
    }

    public fun agree(
        found: FilingPatterns.Found,
        shared: Boolean,
    ): FilingLearned {
        val rule = AgreedPattern(UUID.randomUUID().toString(), found.pattern, found.place, shared)
        return copy(agreed = (agreed.orEmpty().filter { it.pattern != found.pattern } + rule).takeLast(MAX_RULES))
    }

    public fun decline(found: FilingPatterns.Found): FilingLearned {
        val refused = RefusedPattern(found.pattern, found.place, found.run)
        val rest = declined.orEmpty().filter { it.pattern != found.pattern || it.place != found.place }
        return copy(declined = (rest + refused).takeLast(MAX_RULES))
    }

    public fun filedItself(
        action: String,
        rule: AgreedPattern? = null,
        about: String? = null,
    ): FilingLearned {
        val rest = itself.orEmpty().filter { it.id != action }
        return copy(itself = (rest + SelfFiled(action, rule?.id, rule?.place, about)).takeLast(MAX_RULES))
    }

    /** The person filed it themselves after all. */
    public fun notItself(action: String): FilingLearned = copy(itself = itself?.filter { it.id != action })

    public fun isSelfFiled(action: String): Boolean = itself?.any { it.id == action } == true

    /** "Ask again about …". */
    public fun stop(rule: String): FilingLearned = copy(agreed = agreed?.filter { it.id != rule })

    private companion object {
        /** So many more like it before something turned down is offered again. */
        const val ASK_AGAIN = 5
        const val MAX_RULES = 100
    }
}
