package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.BuiltInNames
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.detailBuiltIns
import com.mwbm.clearlist.core.data.holding
import com.mwbm.clearlist.core.featureslogic.CaptureContext
import com.mwbm.clearlist.core.featureslogic.CaptureMeaning
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationInput
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import com.mwbm.clearlist.core.featureslogic.DestinationSuggest
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.featureslogic.FilingRule
import com.mwbm.clearlist.core.featureslogic.Habit
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ListPurpose
import com.mwbm.clearlist.core.featureslogic.MeaningLearningState
import com.mwbm.clearlist.core.featureslogic.NamedId
import com.mwbm.clearlist.core.featureslogic.PurposeItem
import com.mwbm.clearlist.core.featureslogic.ReadingChoice
import com.mwbm.clearlist.core.featureslogic.everydayWords
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.util.UUID

// What saving a thing of any kind needs beside the proposal (ARCHITECTURE A12), all of it on this device and per account:
// where it might go, which details go to places the item already has, what the capture said was missing, and what the person
// usually does with things of a kind nobody listed.

/** "Kept for later" (§19.7): the same list on every device of one person. */
public fun keptListId(account: String): UUID = NamedId.uuid("clearlist:keep:v1:${account.lowercase()}")

/** "Kept for later" is the person's own private place: never shared, grouped or offered as a place to put something. */
public fun isKeptPrivate(
    list: ClearList,
    account: String,
): Boolean = list.id == keptListId(account) || list.backupAccountScope?.let { list.id == keptListId(it) } == true

/** What the review of one `item.save` offers. Nothing is chosen or saved by itself. */
public data class InboxSaveModel(
    /** Every place that can take it. */
    val places: List<DestinationContainer>,
    /** Best first, each with why. */
    val suggestions: List<DestinationSuggestion>,
    /** What the capture says is not shown on it. */
    val missing: List<String> = emptyList(),
    /** Where the capture says two things that don't agree. */
    val contradictions: List<String> = emptyList(),
    /** Whether the first suggestion may be marked as the suggested one. The person still taps. */
    val preselect: Boolean = false,
    /** Another place fits about as well, so the person is asked. */
    val close: Boolean = false,
)

internal fun saveModel(
    save: InboxItemSave,
    origin: JsonElement?,
    containers: List<DestinationContainer>,
    lists: List<ClearList>,
    items: (ClearList) -> List<ListItem>,
    account: String,
    today: String,
    learning: DestinationLearningState,
    learned: MeaningLearningState?,
    belongs: List<String> = emptyList(),
    rules: List<FilingRule> = emptyList(),
    /** Items the person chose the list for themselves (lower-case ids), the oldest choice first. */
    chosen: Set<String> = emptySet(),
    /** What each of [chosen] is kept under ([PurposeItem.belongs]). */
    keptUnder: Map<String, List<String>> = emptyMap(),
    /** What the lists were read to be for, while the person has that on. */
    about: ListsAbout? = null,
    /** Which list the reading said this fits, when the lists were shown to it. */
    choice: ReadingChoice? = null,
): InboxSaveModel {
    // "Kept for later" is offered by itself, never as a place among the lists.
    val kept = keptListId(account).toString()
    val everywhere = containers.filter { it.id != kept }
    val places = DestinationSuggest.eligible(everywhere)
    val byId = places.associateBy { it.id }
    val facts = factsOf(JsonObject(save.facts - "source").toString()) ?: ItemFacts()
    val since = Habit.since(chosen)
    val profiles =
        lists.filter { it.id.toString() in byId }.map { list ->
            ListPurpose.profile(
                list.id.toString(),
                list.name,
                list.purpose,
                items(list).sortedByDescending { it.createdAt }.map { item ->
                    val own = factsOf(item.factsJson)
                    val id = item.id.toString()
                    PurposeItem(item.name, own?.type, own?.concepts.orEmpty(), id in since, keptUnder[id].orEmpty(), since[id])
                },
                list.listType.everydayWords,
                about?.words(list.id.toString(), list.name),
            )
        }
    val from = origin as? JsonObject
    val started =
        (from?.get("id") as? JsonPrimitive)?.content?.lowercase()?.let { id ->
            byId[id]?.let { Destination(false, it.kind, it.id) }
        }
    val result =
        DestinationSuggest.suggest(
            DestinationInput(
                type = "notSure",
                title = save.title,
                containers = everywhere,
                learning = learning,
                today = today,
                capture =
                    CaptureContext(
                        meaning = CaptureMeaning.of(facts, save.title, belongs),
                        startedIn = started,
                        profiles = profiles,
                        account = account,
                        learned = learned,
                        rules = rules,
                        choice = choice,
                    ),
            ),
        )
    // A new trip and the calendar aren't places an item can be kept (§19.5).
    val suggestions = result.suggestions.filter { it.id != null }.map { it.copy(calendar = false) }
    return InboxSaveModel(
        places,
        suggestions,
        preselect = result.preselect && result.suggestions.firstOrNull()?.id == suggestions.firstOrNull()?.id,
        close = result.check?.match == "close",
    )
}

internal fun factsOf(stored: String?): ItemFacts? = (ItemFacts.read(stored) as? ItemFacts.Reading.Facts)?.facts

/** The capture's own words for details that are plainly not there, for Add Detail to offer (§19.4). */
internal fun missingLabels(
    understanding: JsonElement?,
    facts: JsonObject?,
): List<String> = subjectWords(understanding, facts, "missing")

/**
 * What the reading called the capture: its first subject's title, else the first proposal's, and how many more there are. It
 * names a row before the file's own name does ("IMG_2752.PNG" says nothing). iOS: `InboxStore.readTitle`.
 */
internal fun readTitle(
    understanding: JsonElement?,
    payloads: List<JsonElement>,
): String? {
    fun title(json: JsonElement?): String? =
        ((json as? JsonObject)?.get("title") as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    val subjects = ((understanding as? JsonObject)?.get("subjects") as? JsonArray).orEmpty().mapNotNull(::title)
    val titles = subjects.ifEmpty { payloads.mapNotNull(::title) }
    val first = titles.firstOrNull() ?: return null
    return if (titles.size == 1) first else "$first and ${titles.size - 1} more"
}

/** The reading's subject that these [facts] are from. */
internal fun subjectOf(
    understanding: JsonElement?,
    facts: JsonObject?,
): JsonObject? {
    val subjects = ((understanding as? JsonObject)?.get("subjects") as? JsonArray).orEmpty()
    val index = ((facts?.get("source") as? JsonObject)?.get("subject") as? JsonPrimitive)?.intOrNull ?: 0
    return subjects.getOrNull(index) as? JsonObject
}

/** A list of words the reading gave about the subject these [facts] are from. */
internal fun subjectWords(
    understanding: JsonElement?,
    facts: JsonObject?,
    key: String,
): List<String> {
    val subject = subjectOf(understanding, facts) ?: return emptyList()
    return (subject[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.take(6)
}

private val LENIENT = Json { ignoreUnknownKeys = true }

/** A small map kept for one account. */
private class Stored<T>(
    private val prefs: PreferenceStore,
    private val key: String,
    value: KSerializer<T>,
) {
    private val serializer = MapSerializer(String.serializer(), value)

    fun load(): Map<String, T> =
        prefs.getString(key)?.let { runCatching { LENIENT.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

    fun put(
        id: String,
        value: T?,
    ) {
        val all = load()
        val next = if (value == null) all - id else (all - id) + (id to value)
        // The newest few hundred are plenty.
        if (next.isEmpty()) {
            prefs.remove(
                key,
            )
        } else {
            prefs.putString(
                key,
                LENIENT.encodeToString(
                    serializer,
                    next.entries.toList().takeLast(300).associate {
                        it.toPair()
                    },
                ),
            )
        }
    }
}

public class InboxMissing(
    prefs: PreferenceStore,
    account: String,
) {
    private val stored = Stored(prefs, "clearlist.inbox.missing.$account", ListSerializer(String.serializer()))

    public fun of(item: UUID): List<String> = stored.load()[item.toString()].orEmpty()

    public fun set(
        item: UUID,
        labels: List<String>,
    ): Unit = stored.put(item.toString(), labels.ifEmpty { null })
}

/** [MeaningLearningState] for one account. */
public class InboxMeaningStore(
    private val prefs: PreferenceStore,
    private val account: String,
) {
    private val key = "clearlist.inbox.meaning.$account"

    public var state: MeaningLearningState
        get() = MeaningLearningState(account, prefs.getString(key)?.let(DestinationLearningState::decode) ?: DestinationLearningState())
        set(value) = prefs.putString(key, value.state.encode())
}

/** What V2 keeps about an account's captures on this phone only, all of it gone with the account. */
internal fun removeAccountNotes(
    account: String,
    prefs: PreferenceStore,
) {
    CaptureLocationStore.forget(prefs, account)
    InboxCalendarAdditions.removeAll(account, prefs)
    listOf("clearlist.inbox.missing.", "clearlist.inbox.meaning.", "clearlist.inbox.homes.", "clearlist.filing.")
        .forEach { prefs.remove(it + account) }
}

/** A detail to put in a place the item has of its own, if that place still holds what the person saw. */
@Serializable
public data class InboxHome(
    /** The entry's id in [part]. */
    val entry: String,
    /** fields or links. */
    val part: String,
    /** An [ItemDetailsLayout.Slot] word. */
    val slot: String,
    /** What was in the place, as text; null for nothing. */
    val held: String? = null,
)

@Serializable
public data class InboxItemValues(
    val facts: String? = null,
    val price: Double? = null,
    val cost: Long? = null,
    val currency: String? = null,
    val link: String? = null,
)

/** What one accepted proposal does beside `facts`. */
@Serializable
public data class InboxHomes(
    /** The currency set in Settings. */
    val currency: String = "",
    val homes: List<InboxHome> = emptyList(),
    /** "Kept for later" in the person's language, for when it has to be made. */
    val keptName: String? = null,
    /** The app's word for a price, which is how a price detail is told from other amounts. */
    val priceName: String = "",
    val before: InboxItemValues? = null,
    val after: InboxItemValues? = null,
)

public class InboxHomesStore(
    prefs: PreferenceStore,
    account: String,
) {
    private val stored = Stored(prefs, "clearlist.inbox.homes.$account", InboxHomes.serializer())

    public fun of(action: UUID): InboxHomes? = stored.load()[action.toString()]

    public fun set(
        action: UUID,
        homes: InboxHomes?,
    ): Unit = stored.put(action.toString(), homes)
}

internal val ListItem.values: InboxItemValues
    get() = InboxItemValues(factsJson, estimatedPrice, costMinor, currency, link)

/** Each part of [before] put back where the item still holds [after]. */
internal fun ListItem.restored(
    before: InboxItemValues,
    after: InboxItemValues,
): ListItem =
    copy(
        factsJson = if (factsJson == after.facts) before.facts else factsJson,
        estimatedPrice = if (estimatedPrice == after.price) before.price else estimatedPrice,
        costMinor = if (costMinor == after.cost) before.cost else costMinor,
        currency = if (currency == after.currency) before.currency else currency,
        link = if (link == after.link) before.link else link,
    )

/** The accepted details that have a place of their own, moved there: there is one copy (A12). */
public fun ListItem.movingHome(
    homes: InboxHomes,
    isPlan: Boolean,
): ListItem =
    homes.homes.fold(this) { item, home ->
        val facts = factsOf(item.factsJson) ?: return@fold item
        val slot = ItemDetailsLayout.Slot.entries.firstOrNull { it.raw == home.slot } ?: return@fold item
        val value =
            if (home.part == "links") {
                facts.links.firstOrNull { it.id == home.entry }?.let { ItemFacts.Value.Link(it.url) }
            } else {
                facts.fields.firstOrNull { it.id == home.entry }?.value
            } ?: return@fold item
        val held = item.detailBuiltIns(BuiltInNames(), homes.currency, isPlan).firstOrNull { it.slot == slot }?.value
        if (held?.toString() != home.held) return@fold item
        val next = item.holding(slot, value, homes.currency, isPlan) ?: return@fold item
        val rest = facts.remove("${home.part}:${home.entry}")
        next.copy(factsJson = if (rest.isEmpty) null else rest.stored)
    }
