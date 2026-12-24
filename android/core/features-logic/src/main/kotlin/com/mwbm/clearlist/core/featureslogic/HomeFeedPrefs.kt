package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeParseException

/**
 * What the person hid, dismissed or put off on Home, and which lists they open (iOS `HomeFeedPrefs`). Kept on this device only,
 * as the JSON [encoded] makes. Each change gives a new value.
 */
public data class HomeFeedPrefs(
    val hiddenSections: Set<HomeSection> = emptySet(),
    val mutedKinds: Set<HomeCardKind> = emptySet(),
    val dismissed: Map<String, Dismissal> = emptyMap(),
    val snoozed: Map<String, Instant> = emptyMap(),
    /** By lowercase list id. */
    val opens: Map<String, List<Instant>> = emptyMap(),
    /** When each recipe was last cooked here, by its title lowercased and trimmed ([StockEstimate.key]). */
    val cooked: Map<String, Instant> = emptyMap(),
    /** The folder suggestions said "Not Now" to ([ListTidy.Suggestion.keys]), oldest first. */
    val dismissedFolders: List<String> = emptyList(),
) {
    public data class Dismissal(
        val fingerprint: String,
        val at: Instant,
    )

    public data class Use(
        val count: Int,
        val last: Instant?,
    )

    public fun hides(
        card: HomeCard,
        now: Instant,
    ): Boolean {
        if (card.kind in mutedKinds) return true
        if (!card.kind.isDismissible) return false
        val until = snoozed[card.id]
        if (until != null && now < until) return true
        val dismissal = dismissed[card.id] ?: return false
        // A count that only fell is nothing new.
        if (card.count != null && card.kind in COUNTED) {
            val then = dismissal.fingerprint.toIntOrNull()
            val current = card.fingerprint.toIntOrNull()
            if (then != null && current != null) return current <= then
        }
        return dismissal.fingerprint == card.fingerprint
    }

    public fun dismiss(
        card: HomeCard,
        now: Instant,
    ): HomeFeedPrefs {
        if (!card.kind.isDismissible) return this
        var next = dismissed + (card.id to Dismissal(card.fingerprint, now))
        if (next.size > MAX_DISMISSED) {
            val oldest =
                next.entries
                    .sortedWith(compareBy({ it.value.at }, { it.key }))
                    .take(next.size - MAX_DISMISSED)
                    .map { it.key }
            next = next - oldest.toSet()
        }
        return copy(dismissed = next)
    }

    /** Hides the card until tomorrow starts. */
    public fun snooze(
        card: HomeCard,
        now: Instant,
        zone: ZoneId,
    ): HomeFeedPrefs {
        if (!card.kind.isDismissible) return this
        return copy(snoozed = snoozed.filterValues { it > now } + (card.id to WidgetTimelines.startOfTomorrow(now, zone)))
    }

    public fun mute(kind: HomeCardKind): HomeFeedPrefs = if (kind.isDismissible) copy(mutedKinds = mutedKinds + kind) else this

    public fun unmute(kind: HomeCardKind): HomeFeedPrefs = copy(mutedKinds = mutedKinds - kind)

    public fun show(
        section: HomeSection,
        shown: Boolean,
    ): HomeFeedPrefs = copy(hiddenSections = if (shown) hiddenSections - section else hiddenSections + section)

    /** Puts Home back as it came. Which lists are used most and what was cooked are kept, as they aren't choices. */
    public fun reset(): HomeFeedPrefs = HomeFeedPrefs(opens = opens, cooked = cooked, dismissedFolders = dismissedFolders)

    public fun dismissFolder(keys: List<String>): HomeFeedPrefs =
        copy(dismissedFolders = (dismissedFolders - keys.toSet() + keys).takeLast(MAX_DISMISSED))

    public fun recordCooked(
        titles: List<String>,
        at: Instant,
    ): HomeFeedPrefs {
        var next = cooked
        for (key in titles.map(StockEstimate::key)) {
            if (key.isNotEmpty()) next = next + (key to maxOf(next[key] ?: at, at))
        }
        if (next.size > MAX_DISMISSED) {
            val oldest = next.entries.sortedWith(compareBy({ it.value }, { it.key })).take(next.size - MAX_DISMISSED)
            next = next - oldest.map { it.key }.toSet()
        }
        return copy(cooked = next)
    }

    public fun recordOpen(
        listID: String,
        now: Instant,
    ): HomeFeedPrefs {
        // Kept as long as "Not Used Lately" looks back; [use] still counts its own window.
        val cutoff = now - ListTidy.QUIET_AFTER
        val kept = opens.mapValues { (_, at) -> at.filter { it > cutoff } }.filterValues { it.isNotEmpty() }
        val key = listID.lowercase()
        return copy(opens = kept + (key to (kept[key].orEmpty() + now).takeLast(MAX_OPENS)))
    }

    public fun use(
        listID: String,
        now: Instant,
    ): Use {
        val cutoff = now - USE_WINDOW
        val recent = opens[listID.lowercase()].orEmpty().filter { it > cutoff && it <= now }
        return Use(minOf(recent.size, MAX_OPENS), recent.maxOrNull())
    }

    public fun encoded(): String =
        buildJsonObject {
            put("hiddenSections", buildJsonArray { hiddenSections.forEach { add(JsonPrimitive(it.raw)) } })
            put("mutedKinds", buildJsonArray { mutedKinds.forEach { add(JsonPrimitive(it.raw)) } })
            put(
                "dismissed",
                buildJsonObject {
                    for ((id, dismissal) in dismissed) {
                        put(
                            id,
                            buildJsonObject {
                                put("fingerprint", JsonPrimitive(dismissal.fingerprint))
                                put("at", JsonPrimitive(dismissal.at.toString()))
                            },
                        )
                    }
                },
            )
            put("snoozed", buildJsonObject { for ((id, until) in snoozed) put(id, JsonPrimitive(until.toString())) })
            put(
                "opens",
                buildJsonObject {
                    for ((id, at) in opens) put(id, buildJsonArray { at.forEach { add(JsonPrimitive(it.toString())) } })
                },
            )
            if (dismissedFolders.isNotEmpty()) {
                put("dismissedFolders", buildJsonArray { dismissedFolders.forEach { add(JsonPrimitive(it)) } })
            }
            if (cooked.isNotEmpty()) {
                put("cooked", buildJsonObject { for ((title, at) in cooked) put(title, JsonPrimitive(at.toString())) })
            }
        }.toString()

    public companion object {
        public const val KEY: String = "clearlist.v2.homeFeed"
        public val USE_WINDOW: Duration = Duration.ofDays(14)
        public const val MAX_OPENS: Int = 10

        /** Old dismissals are forgotten past this many. */
        public const val MAX_DISMISSED: Int = 200

        /** The kinds whose fingerprint is their count. */
        private val COUNTED = setOf(HomeCardKind.APPROVALS, HomeCardKind.INBOX, HomeCardKind.YOURS, HomeCardKind.UNASSIGNED)

        /** What [encoded] made; anything else reads as nothing chosen, and a value it can't read is left out. */
        public fun decode(text: String): HomeFeedPrefs {
            val root =
                try {
                    Json.parseToJsonElement(text) as? JsonObject
                } catch (_: IllegalArgumentException) {
                    null
                } ?: return HomeFeedPrefs()
            return HomeFeedPrefs(
                hiddenSections = root["hiddenSections"].texts().mapNotNull(HomeSection::fromRaw).toSet(),
                mutedKinds = root["mutedKinds"].texts().mapNotNull(HomeCardKind::fromRaw).toSet(),
                dismissed =
                    (root["dismissed"] as? JsonObject)
                        .orEmpty()
                        .mapNotNull { (id, value) ->
                            val entry = value as? JsonObject ?: return@mapNotNull null
                            val fingerprint = entry["fingerprint"].text() ?: return@mapNotNull null
                            val at = instant(entry["at"].text()) ?: return@mapNotNull null
                            id to Dismissal(fingerprint, at)
                        }.toMap(),
                snoozed =
                    (root["snoozed"] as? JsonObject)
                        .orEmpty()
                        .mapNotNull { (id, value) -> instant(value.text())?.let { id to it } }
                        .toMap(),
                opens =
                    (root["opens"] as? JsonObject)
                        .orEmpty()
                        .mapValues { (_, value) -> value.texts().mapNotNull(::instant) },
                cooked =
                    (root["cooked"] as? JsonObject)
                        .orEmpty()
                        .mapNotNull { (title, value) -> instant(value.text())?.let { title to it } }
                        .toMap(),
                dismissedFolders = root["dismissedFolders"].texts(),
            )
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull

        private fun JsonElement?.texts(): List<String> = (this as? JsonArray).orEmpty().mapNotNull { it.text() }

        private fun instant(text: String?): Instant? =
            try {
                text?.let(Instant::parse)
            } catch (_: DateTimeParseException) {
                null
            }
    }
}
