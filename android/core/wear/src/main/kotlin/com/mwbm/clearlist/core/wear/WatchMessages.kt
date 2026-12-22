package com.mwbm.clearlist.core.wear

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.model.AppStyle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToLong

/** Where the phone and the watch meet on the Wear OS Data Layer (iOS's WatchConnectivity session). */
public object WatchDataLayer {
    /** The phone's lists snapshot, a data item that stays until replaced (iOS's application context). */
    public const val LISTS_PATH: String = "/clearlist/lists"

    /** Messages for the phone: ticks, adds, reviews and sync requests. */
    public const val PHONE_PATH: String = "/clearlist/phone"

    /** Messages for the watch: the phone's answers to its ticks. */
    public const val WATCH_PATH: String = "/clearlist/watch"

    /** The phone app's capability (res/values/wear.xml): a node with Clearlist on the phone (iOS `isReachable`'s other end). */
    public const val PHONE_CAPABILITY: String = "clearlist_phone_app"

    /** The watch app's capability: a watch with Clearlist installed (iOS `isWatchAppInstalled`). */
    public const val WATCH_CAPABILITY: String = "clearlist_watch_app"
}

/**
 * The lists the phone sends the watch (iOS `PhoneListsContext`, WatchConnectivityManager.swift:111-125, and the
 * context `sendListsToWatch` builds, ServicesWatchConnectivityService.swift:84-90), as the data item's entries: `lists`
 * (the encoded snapshots, [WatchSnapshotJson]), `accountScope` ("" once signed out), `groceryListID` and `timestamp`
 * (seconds, which only makes a forced resend a change the Data Layer delivers). Version 2 (W39) adds `v`, `style` (the app's
 * `AppStyle` raw value) and `nowNext` (at most four [WatchNowNext], encoded first).
 */
public data class PhoneListsContext(
    val accountScope: String,
    val lists: ByteArray?,
    val groceryListId: String,
    val timestamp: Double = 0.0,
    /** The payload version; a context from before v2 has none, which reads as 1. */
    val version: Int = 1,
    /** [AppStyle.raw]; null in a v1 context. */
    val style: String? = null,
    val nowNext: ByteArray? = null,
    /** An encoded [CookingGlance]; null when nothing is cooking. */
    val cooking: ByteArray? = null,
) {
    /** The app's style, Native when none or an unknown one is named (W4). */
    public fun appStyle(): AppStyle = AppStyle.fromRaw(style) ?: AppStyle.NATIVE

    /** The upcoming plans, none when there are none or they are unreadable. */
    public fun decodedNowNext(): List<WatchNowNext> = WatchNowNext.decode(nowNext)

    /** The snapshots, or null when they're missing or unreadable. */
    public fun decodedLists(): List<WatchListSnapshot>? = lists?.let(WatchSnapshotJson::decode)

    /** The data item's entries. */
    public fun toMap(): Map<String, Any> =
        buildMap {
            lists?.let { put(LISTS, it) }
            put(ACCOUNT_SCOPE, accountScope)
            put(GROCERY_LIST_ID, groceryListId)
            put(TIMESTAMP, timestamp)
            if (version >= 2) put(VERSION, version)
            style?.let { put(STYLE, it) }
            nowNext?.let { put(NOW_NEXT, it) }
            cooking?.let { put(COOKING, it) }
        }

    override fun equals(other: Any?): Boolean =
        other is PhoneListsContext &&
            accountScope == other.accountScope &&
            (lists contentEquals other.lists) &&
            groceryListId == other.groceryListId &&
            timestamp == other.timestamp &&
            version == other.version &&
            style == other.style &&
            (nowNext contentEquals other.nowNext) &&
            (cooking contentEquals other.cooking)

    override fun hashCode(): Int =
        listOf(
            accountScope,
            lists?.contentHashCode(),
            groceryListId,
            timestamp,
            version,
            style,
            nowNext?.contentHashCode(),
            cooking?.contentHashCode(),
        ).hashCode()

    public companion object {
        public const val LISTS: String = "lists"
        public const val ACCOUNT_SCOPE: String = "accountScope"
        public const val GROCERY_LIST_ID: String = "groceryListID"
        public const val TIMESTAMP: String = "timestamp"
        public const val VERSION: String = "v"
        public const val STYLE: String = "style"
        public const val NOW_NEXT: String = "nowNext"
        public const val COOKING: String = "cooking"

        /** A received data item's entries; null without an account scope, as iOS ignores such a context. */
        public fun of(entries: Map<String, Any?>): PhoneListsContext? {
            val scope = entries[ACCOUNT_SCOPE] as? String ?: return null
            return PhoneListsContext(
                accountScope = scope,
                lists = entries[LISTS] as? ByteArray,
                groceryListId = entries[GROCERY_LIST_ID] as? String ?: "",
                timestamp = (entries[TIMESTAMP] as? Number)?.toDouble() ?: 0.0,
                version = (entries[VERSION] as? Number)?.toInt() ?: 1,
                style = entries[STYLE] as? String,
                nowNext = entries[NOW_NEXT] as? ByteArray,
                cooking = entries[COOKING] as? ByteArray,
            )
        }
    }
}

/**
 * A tick asked for from the watch (iOS `ToggleQueueItem`): the item's new state, when it was asked for, and its place
 * in one watch's order ([sourceId] and [sourceSequence], which the phone's `CompanionToggle` uses so a late delivery
 * never undoes a newer tick).
 */
public data class WatchToggle(
    val listId: String,
    val itemId: String,
    val targetChecked: Boolean,
    val requestedAt: Instant,
    val sourceId: String? = null,
    val sourceSequence: Long? = null,
)

/** What a review does to the waiting ticks (the wire values of `clearlist_review_ticks`'s action). */
public enum class WatchReviewAction(
    public val raw: String,
) {
    CONFIRM("confirm"),
    REJECT("reject"),
    ;

    public companion object {
        public fun fromRaw(raw: String?): WatchReviewAction? = entries.firstOrNull { it.raw == raw }
    }
}

/**
 * What the phone and the watch send each other as messages, with iOS's dictionaries' keys and values as a JSON object
 * (WatchConnectivityManager.swift:76-80, :100, :127-145; ServicesWatchConnectivityService.swift:151-160, :202-226).
 */
public sealed interface WatchMessage {
    /** A queued tick for the phone (iOS `type: "toggle"`), named by its [operationId] so a redelivery is known. */
    public data class Toggle(
        val toggle: WatchToggle,
        val accountScope: String,
        val operationId: UUID,
    ) : WatchMessage

    /** Text to add to a list (iOS `type: "add"`, W32): the phone splits it into items and adds them by the List Rules. */
    public data class Add(
        val listId: String,
        val text: String,
        val accountScope: String,
        val operationId: UUID,
    ) : WatchMessage

    /** Approve or reject waiting ticks (iOS `type: "review"`, W33); the phone answers after it has sent the review. */
    public data class Review(
        val listId: String,
        val itemIds: List<String>,
        val action: WatchReviewAction,
        val accountScope: String,
        val operationId: UUID,
    ) : WatchMessage

    /** The watch asks for the lists again (iOS `type: "requestSync"`). */
    public data object RequestSync : WatchMessage

    /**
     * The phone's answer to one tick (iOS `PhoneToggleReceipt`: `queueAccepted` or `queueRejected`), naming its operation
     * and account; a refusal carries the reason the watch shows.
     */
    public data class Receipt(
        val accepted: Boolean,
        val operationId: UUID?,
        val accountScope: String?,
        val message: String? = null,
    ) : WatchMessage

    public companion object {
        private const val TYPE = "type"

        /** The message's bytes: a JSON object, as iOS's dictionary. */
        public fun encode(message: WatchMessage): ByteArray = JsonObject(entries(message)).toString().toByteArray(Charsets.UTF_8)

        /** The message in [bytes], or null for anything else (an unknown type, a missing or mistyped key). */
        public fun decode(bytes: ByteArray): WatchMessage? {
            val o =
                runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject }.getOrNull() ?: return null
            return when (o.string(TYPE)) {
                "toggle" -> toggle(o)
                "add" -> add(o)
                "review" -> review(o)
                "requestSync" -> RequestSync
                "queueAccepted" -> receipt(o, accepted = true)
                "queueRejected" -> receipt(o, accepted = false)
                else -> null
            }
        }

        private fun entries(message: WatchMessage): Map<String, JsonElement> =
            when (message) {
                is Toggle ->
                    buildMap {
                        put(TYPE, JsonPrimitive("toggle"))
                        put("listID", JsonPrimitive(message.toggle.listId))
                        put("itemID", JsonPrimitive(message.toggle.itemId))
                        put("isChecked", JsonPrimitive(message.toggle.targetChecked))
                        put("requestedAt", WatchSnapshotJson.number(seconds(message.toggle.requestedAt)))
                        put("accountScope", JsonPrimitive(message.accountScope))
                        put("operationID", JsonPrimitive(uuidString(message.operationId)))
                        message.toggle.sourceId?.let { put("sourceID", JsonPrimitive(it)) }
                        message.toggle.sourceSequence?.let { put("sourceSequence", JsonPrimitive(it)) }
                    }
                is Add ->
                    mapOf(
                        TYPE to JsonPrimitive("add"),
                        "listID" to JsonPrimitive(message.listId),
                        "text" to JsonPrimitive(message.text),
                        "accountScope" to JsonPrimitive(message.accountScope),
                        "operationID" to JsonPrimitive(uuidString(message.operationId)),
                    )
                is Review ->
                    mapOf(
                        TYPE to JsonPrimitive("review"),
                        "listID" to JsonPrimitive(message.listId),
                        "itemIDs" to JsonArray(message.itemIds.map(::JsonPrimitive)),
                        "action" to JsonPrimitive(message.action.raw),
                        "accountScope" to JsonPrimitive(message.accountScope),
                        "operationID" to JsonPrimitive(uuidString(message.operationId)),
                    )
                RequestSync -> mapOf(TYPE to JsonPrimitive("requestSync"))
                is Receipt ->
                    buildMap {
                        put(TYPE, JsonPrimitive(if (message.accepted) "queueAccepted" else "queueRejected"))
                        message.message?.let { put("message", JsonPrimitive(it)) }
                        message.operationId?.let { put("operationID", JsonPrimitive(uuidString(it))) }
                        message.accountScope?.let { put("accountScope", JsonPrimitive(it)) }
                    }
            }

        /** As the phone reads one (iOS `handle(_:)`): a missing `requestedAt`, or one that isn't finite, is now. */
        private fun toggle(o: JsonObject): Toggle? {
            val operation = o.string("operationID")?.let(::parseUuid) ?: return null
            val requestedAt = o["requestedAt"]?.let(::jsonNumber)?.let(::instant)
            return Toggle(
                toggle =
                    WatchToggle(
                        listId = o.string("listID") ?: return null,
                        itemId = o.string("itemID") ?: return null,
                        targetChecked = o.boolean("isChecked") ?: return null,
                        requestedAt = requestedAt ?: Instant.now(),
                        sourceId = o.string("sourceID"),
                        sourceSequence = (o["sourceSequence"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull,
                    ),
                accountScope = o.string("accountScope") ?: return null,
                operationId = operation,
            )
        }

        private fun add(o: JsonObject): Add? =
            Add(
                listId = o.string("listID") ?: return null,
                text = o.string("text") ?: return null,
                accountScope = o.string("accountScope") ?: return null,
                operationId = o.string("operationID")?.let(::parseUuid) ?: return null,
            )

        private fun review(o: JsonObject): Review? =
            Review(
                listId = o.string("listID") ?: return null,
                itemIds = (o["itemIDs"] as? JsonArray ?: return null).map { it.stringOrNull() ?: return null },
                action = WatchReviewAction.fromRaw(o.string("action")) ?: return null,
                accountScope = o.string("accountScope") ?: return null,
                operationId = o.string("operationID")?.let(::parseUuid) ?: return null,
            )

        private fun receipt(
            o: JsonObject,
            accepted: Boolean,
        ) = Receipt(
            accepted = accepted,
            operationId = o.string("operationID")?.let(::parseUuid),
            accountScope = o.string("accountScope"),
            message = o.string("message"),
        )

        /** Foundation's `uuidString`: upper case. */
        public fun uuidString(id: UUID): String = id.toString().uppercase(Locale.ROOT)

        /** Foundation's `UUID(uuidString:)`: any case, the 8-4-4-4-12 form only. */
        public fun parseUuid(text: String): UUID? = Ids.parse(text)

        /** `timeIntervalSince1970`. */
        public fun seconds(instant: Instant): Double = instant.epochSecond + instant.nano / 1e9

        /** `Date(timeIntervalSince1970:)`, or null for a time that isn't finite or that `Instant` can't hold. */
        public fun instant(seconds: Double): Instant? {
            if (!seconds.isFinite()) return null
            val whole = floor(seconds)
            return runCatching { Instant.ofEpochSecond(whole.toLong(), ((seconds - whole) * 1e9).roundToLong()) }
                .getOrNull()
                ?.takeIf { whole > Long.MIN_VALUE && whole < Long.MAX_VALUE }
        }
    }
}
