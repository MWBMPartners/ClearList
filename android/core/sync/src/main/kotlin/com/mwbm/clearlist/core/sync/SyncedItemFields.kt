package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The replicated fields of a shared item, and the three-way merge used when a
 * collaborator's change arrives while local edits are unsent. Port of iOS
 * `SyncedItemFields` (`ServicesSharedListItemMerge.swift`); SYNC_SPEC §4.
 */
@Serializable
public data class SyncedItemFields(
    val name: String,
    val emoji: String,
    val quantity: Double,
    val unit: String,
    val category: String,
    val isChecked: Boolean,
    val sortOrder: Int,
    val notes: String? = null,
    val price: Double? = null,
    val recipeSource: String? = null,
    val checkedBy: String? = null,
    /** Whole seconds: the server returns microseconds, so a round trip must not look like an edit. */
    val checkedAt: Long? = null,
    /** Who's getting it: a member's account (lowercased) and/or a name. */
    val assigneeId: String? = null,
    val assigneeName: String? = null,
    /** Whole seconds, like [checkedAt]. */
    val dueAt: Long? = null,
    /**
     * The item's https link (`list_items.link`), within [ServerBounds.link] (ServicesSharedListItemMerge.swift:437-439).
     * Journals written before links decode it as null.
     */
    val link: String? = null,
    /**
     * The link's starting price (`list_items.link_price_*`, 20261107200100; M9e §3.2): the amount in minor units (a JSON
     * integer), its code, when it was read (whole seconds, like [checkedAt]) and the link's key. One merge group, all four or
     * none, within [ServerBounds.linkPrice]; flat fields, like the cost pair, so journals stay plain optionals (P7). Journals
     * written before decode all four as null (iOS `SyncedItemFields.linkPriceMinor`…`linkPriceKey`).
     */
    val linkPriceMinor: Long? = null,
    val linkPriceCurrency: String? = null,
    val linkPriceAt: Long? = null,
    val linkPriceKey: String? = null,
    /**
     * Crossed out (`list_items.crossed_out_at`, 20261107130000): whole seconds, like [checkedAt]. With [crossedOutBy], one
     * merge group, separate from the check group. The raw values travel even while the item is checked (a tick wins on
     * display; the server's trigger clears the pair). Journals written before cross-outs decode both as null
     * (ServicesSharedListItemMerge.swift:440-447).
     */
    val crossedOutAt: Long? = null,
    /** Who crossed it out: a display name, like [checkedBy], within [ServerBounds.DISPLAY_NAME_LENGTH]. */
    val crossedOutBy: String? = null,
    /**
     * Whole seconds, like [checkedAt]. This and the fields below are a plan's (20261107150000, M5 design §1.7;
     * ServicesSharedListItemMerge.swift:449-462), in five merge groups: times ([startAt], [endAt], [durationMinutes],
     * [dayDate]), [place], cost ([costMinor], [currency]), [bookingRef] and [travelModeToNext]. Each within its
     * `ServerBounds` rule; journals written before M5 decode them as null.
     */
    val startAt: Long? = null,
    val endAt: Long? = null,
    val durationMinutes: Int? = null,
    /** "yyyy-MM-dd". */
    val dayDate: String? = null,
    /** Within [ServerBounds.place]; [SyncedPlace] because `core/model` has no serialization plugin. */
    val place: SyncedPlace? = null,
    val bookingRef: String? = null,
    val costMinor: Long? = null,
    val currency: String? = null,
    val travelModeToNext: String? = null,
    /** V2's meals (20261226100000): each one text that merges whole. Journals written before them decode them as null. */
    val meal: String? = null,
    val mealShopping: String? = null,
    /** A booking's cancel-by date (20261228100000), one text that merges whole. Null in journals written before it. */
    val cancelBy: String? = null,
    /** An item's details (20270101100000), one JSON value that merges whole ([ItemFactsWire.shared]). */
    val facts: String? = null,
) {
    /**
     * Remote state with every field the user changed locally since [base] kept.
     * Without a base, remote wins outright.
     */
    public fun merging(
        localEdits: SyncedItemFields,
        since: SyncedItemFields?,
    ): SyncedItemFields {
        val base = since ?: return this
        val local = localEdits
        var result =
            copy(
                name = if (local.name != base.name) local.name else name,
                emoji = if (local.emoji != base.emoji) local.emoji else emoji,
                quantity = if (local.quantity != base.quantity) local.quantity else quantity,
                unit = if (local.unit != base.unit) local.unit else unit,
                category = if (local.category != base.category) local.category else category,
                sortOrder = if (local.sortOrder != base.sortOrder) local.sortOrder else sortOrder,
                notes = if (local.notes != base.notes) local.notes else notes,
                price = if (local.price != base.price) local.price else price,
                recipeSource = if (local.recipeSource != base.recipeSource) local.recipeSource else recipeSource,
                dueAt = if (local.dueAt != base.dueAt) local.dueAt else dueAt,
                // An ordinary field, merged on its own like notes (ServicesSharedListItemMerge.swift:574).
                link = if (local.link != base.link) local.link else link,
                meal = if (local.meal != base.meal) local.meal else meal,
                mealShopping = if (local.mealShopping != base.mealShopping) local.mealShopping else mealShopping,
                cancelBy = if (local.cancelBy != base.cancelBy) local.cancelBy else cancelBy,
                facts = if (local.facts != base.facts) local.facts else facts,
            )
        // Checked state, who and when travel together, so a local re-attribution is carried forward too.
        val localCheckEdit = local.isChecked != base.isChecked || local.checkedBy != base.checkedBy || local.checkedAt != base.checkedAt
        if (localCheckEdit) {
            result = result.copy(isChecked = local.isChecked, checkedBy = local.checkedBy, checkedAt = local.checkedAt)
        }
        // The assignee's account and name are one choice.
        if (local.assigneeId != base.assigneeId || local.assigneeName != base.assigneeName) {
            result = result.copy(assigneeId = local.assigneeId, assigneeName = local.assigneeName)
        }
        // Crossed out, who and when: one group, independent of the check group, except when the remote tick wins (the check
        // group is the remote's, and it ticked an item open at the base). Then the remote pair is taken too: the server's
        // trigger has cleared it, a local cross-out sent now would only be dropped, and that write would still restamp the
        // row's `last_modified_by`, so this person's next "collected" batch would claim the other's tick. A local tick still
        // sends its nulls, design §2.4 rule 1 (ServicesSharedListItemMerge.swift:591-603).
        val remoteTickWins = !localCheckEdit && result.isChecked && !base.isChecked
        if (!remoteTickWins && (local.crossedOutAt != base.crossedOutAt || local.crossedOutBy != base.crossedOutBy)) {
            result = result.copy(crossedOutAt = local.crossedOutAt, crossedOutBy = local.crossedOutBy)
        }
        // Plan groups (M5 design §1.7, §4.8; ServicesSharedListItemMerge.swift:604-624): each merges as a whole, so one
        // member's day never lands with another member's time, nor one's amount with another's currency.
        if (local.hasTimesEdit(base)) {
            result =
                result.copy(
                    startAt = local.startAt,
                    endAt = local.endAt,
                    durationMinutes = local.durationMinutes,
                    dayDate = local.dayDate,
                )
        }
        result =
            result.copy(
                place = if (local.place != base.place) local.place else result.place,
                bookingRef = if (local.bookingRef != base.bookingRef) local.bookingRef else result.bookingRef,
                travelModeToNext = if (local.travelModeToNext != base.travelModeToNext) local.travelModeToNext else result.travelModeToNext,
            )
        if (local.costMinor != base.costMinor || local.currency != base.currency) {
            result = result.copy(costMinor = local.costMinor, currency = local.currency)
        }
        // The link price as a whole when any of it differs: never one member's amount with another's currency or key (M9e §3.1).
        if (local.hasLinkPriceEdit(base)) {
            result =
                result.copy(
                    linkPriceMinor = local.linkPriceMinor,
                    linkPriceCurrency = local.linkPriceCurrency,
                    linkPriceAt = local.linkPriceAt,
                    linkPriceKey = local.linkPriceKey,
                )
        }
        return result
    }

    /** These fields with the link price group flattened from [price] (already bounded): all four, or four nulls. */
    private fun withLinkPrice(price: LinkPriceBaseline?): SyncedItemFields =
        copy(
            linkPriceMinor = price?.amountMinor,
            linkPriceCurrency = price?.currency,
            linkPriceAt = price?.at?.let(ServerBounds::epochSeconds),
            linkPriceKey = price?.key,
        )

    /** Any of the link price group differs from [base]. */
    private fun hasLinkPriceEdit(base: SyncedItemFields): Boolean =
        linkPriceMinor != base.linkPriceMinor ||
            linkPriceCurrency != base.linkPriceCurrency ||
            linkPriceAt != base.linkPriceAt ||
            linkPriceKey != base.linkPriceKey

    /** The four `link_price_*` columns, values or explicit nulls; the amount a JSON integer, the time a whole-second `Z` string. */
    private fun linkPriceColumns(): Map<String, JsonElement> =
        mapOf(
            "link_price_minor" to (linkPriceMinor?.let(::JsonPrimitive) ?: JsonNull),
            "link_price_currency" to text(linkPriceCurrency),
            "link_price_at" to stamp(linkPriceAt),
            "link_price_key" to text(linkPriceKey),
        )

    /** Any of the times group differs from [base] (iOS `hasTimesEdit`, :528-531). */
    private fun hasTimesEdit(base: SyncedItemFields): Boolean =
        startAt != base.startAt || endAt != base.endAt || durationMinutes != base.durationMinutes || dayDate != base.dayDate

    /**
     * The plan columns of a full row, group by group and only once set (iOS `planBodyFields`, :533-543): the four times
     * columns (values or null) when any is set, the six `place_*` with a place, the cost pair, `booking_ref`,
     * `travel_mode_to_next`.
     */
    private fun planBodyFields(): Map<String, JsonElement> =
        buildMap {
            if (startAt != null || endAt != null || durationMinutes != null || dayDate != null) putAll(timesColumns())
            place?.let { putAll(it.columns()) }
            if (costMinor != null || currency != null) putAll(costColumns())
            bookingRef?.let { put("booking_ref", JsonPrimitive(it)) }
            travelModeToNext?.let { put("travel_mode_to_next", JsonPrimitive(it)) }
        }

    private fun timesColumns(): Map<String, JsonElement> =
        mapOf(
            "start_at" to stamp(startAt),
            "end_at" to stamp(endAt),
            "duration_minutes" to (durationMinutes?.let(::JsonPrimitive) ?: JsonNull),
            "day_date" to text(dayDate),
        )

    /** `cost_minor` as a JSON integer. */
    private fun costColumns(): Map<String, JsonElement> =
        mapOf("cost_minor" to (costMinor?.let(::JsonPrimitive) ?: JsonNull), "currency" to text(currency))

    /**
     * Every replicated column with explicit nulls, for full-row upserts. The
     * assignee columns, `due_at`, `link`, the link price and the cross-out pair only once set:
     * older servers lack them, and a shared list's full row (an insert, or the
     * fallback when a PATCH matched no live row) can land on a row other members
     * write, where a merge-duplicates upsert with nulls would erase what they set
     * (ServicesSharedListItemMerge.swift:690-716). The pair goes as a pair, with
     * an explicit null for a missing half.
     */
    public fun fullBodyFields(): JsonObject =
        JsonObject(
            buildMap {
                put("name", JsonPrimitive(name))
                put("emoji", JsonPrimitive(emoji))
                put("quantity", JsonPrimitive(quantity))
                put("unit", JsonPrimitive(unit))
                put("category", JsonPrimitive(category))
                put("is_checked", JsonPrimitive(isChecked))
                put("sort_order", JsonPrimitive(sortOrder))
                put("notes", text(notes))
                put("price", number(price))
                put("recipe_source", text(recipeSource))
                put("checked_by", text(checkedBy))
                put("checked_at", stamp(checkedAt))
                if (assigneeId != null || assigneeName != null) {
                    put("assignee_id", text(assigneeId))
                    put("assignee_name", text(assigneeName))
                }
                if (dueAt != null) put("due_at", stamp(dueAt))
                if (link != null) put("link", JsonPrimitive(link))
                // The link price only once set (M9e §3.1): a shared list's full row can land on a row another member wrote.
                if (linkPriceMinor != null || linkPriceCurrency != null || linkPriceAt != null || linkPriceKey != null) {
                    putAll(linkPriceColumns())
                }
                if (crossedOutAt != null || crossedOutBy != null) {
                    put("crossed_out_at", stamp(crossedOutAt))
                    put("crossed_out_by", text(crossedOutBy))
                }
                putAll(planBodyFields())
                if (meal != null) put("meal", JsonPrimitive(meal))
                if (mealShopping != null) put("meal_shopping", JsonPrimitive(mealShopping))
                if (cancelBy != null) put("cancel_by", JsonPrimitive(cancelBy))
                facts?.let { put("facts", ItemFactsWire.column(it)) }
            },
        )

    /**
     * [fullBodyFields] plus each of [OPTIONAL_COLUMNS] it left out, as an explicit null: for a row only its owner writes
     * (`SupabaseRows.item(soleWriter = true)`). Every such row has the same keys, so a bulk upsert is one column group
     * (iOS `soleWriterBodyFields`, ServicesSharedListItemMerge.swift:718-725).
     */
    public fun soleWriterBodyFields(): JsonObject {
        val fields = fullBodyFields()
        return JsonObject(fields + OPTIONAL_COLUMNS.filterNot(fields::containsKey).associateWith { JsonNull })
    }

    /** The PATCH body: only changed columns, the check, assignee, link price and cross-out groups whole, clears as null. */
    public fun changes(since: SyncedItemFields): JsonObject {
        val base = since
        return JsonObject(
            buildMap {
                if (name != base.name) put("name", JsonPrimitive(name))
                if (emoji != base.emoji) put("emoji", JsonPrimitive(emoji))
                if (quantity != base.quantity) put("quantity", JsonPrimitive(quantity))
                if (unit != base.unit) put("unit", JsonPrimitive(unit))
                if (category != base.category) put("category", JsonPrimitive(category))
                if (sortOrder != base.sortOrder) put("sort_order", JsonPrimitive(sortOrder))
                if (notes != base.notes) put("notes", text(notes))
                if (price != base.price) put("price", number(price))
                if (recipeSource != base.recipeSource) put("recipe_source", text(recipeSource))
                if (isChecked != base.isChecked || checkedBy != base.checkedBy || checkedAt != base.checkedAt) {
                    put("is_checked", JsonPrimitive(isChecked))
                    put("checked_by", text(checkedBy))
                    put("checked_at", stamp(checkedAt))
                }
                if (assigneeId != base.assigneeId || assigneeName != base.assigneeName) {
                    put("assignee_id", text(assigneeId))
                    put("assignee_name", text(assigneeName))
                }
                if (dueAt != base.dueAt) put("due_at", stamp(dueAt))
                // On its own, an explicit null when cleared (ServicesSharedListItemMerge.swift:768).
                if (link != base.link) put("link", text(link))
                // The link price group whole, four explicit nulls to clear; with a link change it goes in the same PATCH (M9e §3.1).
                if (hasLinkPriceEdit(base)) putAll(linkPriceColumns())
                // The cross-out pair always travels together; restoring sends both as null (ServicesSharedListItemMerge.swift:769-773).
                if (crossedOutAt != base.crossedOutAt || crossedOutBy != base.crossedOutBy) {
                    put("crossed_out_at", stamp(crossedOutAt))
                    put("crossed_out_by", text(crossedOutBy))
                }
                // Plan groups, each whole when any of it differs (a difference always has a value on one side, so a list
                // that never planned never sends these keys); clearing sends explicit nulls (ServicesSharedListItemMerge.swift:774-780).
                if (hasTimesEdit(base)) putAll(timesColumns())
                if (place != base.place) putAll(place?.columns() ?: SyncedPlace.CLEARED_COLUMNS)
                if (costMinor != base.costMinor || currency != base.currency) putAll(costColumns())
                if (bookingRef != base.bookingRef) put("booking_ref", text(bookingRef))
                if (travelModeToNext != base.travelModeToNext) put("travel_mode_to_next", text(travelModeToNext))
                if (meal != base.meal) put("meal", text(meal))
                if (mealShopping != base.mealShopping) put("meal_shopping", text(mealShopping))
                if (cancelBy != base.cancelBy) put("cancel_by", text(cancelBy))
                // Never while the server has no column: a journal from before a restart must not clear it.
                if (facts != base.facts && UniversalColumns.live) put("facts", facts?.let(ItemFactsWire::column) ?: JsonNull)
            },
        )
    }

    /** These values written onto [item]. An unknown category keeps the item's own. */
    public fun applyTo(item: ListItem): ListItem =
        item.copy(
            name = name,
            emoji = emoji,
            quantity = quantity,
            unit = unit,
            category = AisleCategory.fromRaw(category) ?: item.category,
            isChecked = isChecked,
            sortOrder = sortOrder,
            notes = notes,
            estimatedPrice = price,
            recipeSource = recipeSource,
            checkedBy = checkedBy,
            // Keep the local sub-second instant when the whole second already matches.
            checkedAt =
                if (item.checkedAt?.let(ServerBounds::epochSeconds) ==
                    checkedAt
                ) {
                    item.checkedAt
                } else {
                    checkedAt?.let(ServerBounds::instant)
                },
            assignedToUserId = if (item.assignedToUserId?.lowercase() == assigneeId) item.assignedToUserId else assigneeId,
            assignedTo = assigneeName,
            dueDate = if (item.dueDate?.let(ServerBounds::epochSeconds) == dueAt) item.dueDate else dueAt?.let(ServerBounds::instant),
            link = link,
            // All four or none; `at` is whole seconds already (M9e §3.2).
            linkPrice = ServerBounds.linkPrice(linkPriceMinor, linkPriceCurrency, linkPriceAt?.let(ServerBounds::instant), linkPriceKey),
            // Whole seconds, keeping the local sub-second instant, as checkedAt (ServicesSharedListItemMerge.swift:806-811).
            crossedOutAt =
                if (item.crossedOutAt?.let(ServerBounds::epochSeconds) == crossedOutAt) {
                    item.crossedOutAt
                } else {
                    crossedOutAt?.let(ServerBounds::instant)
                },
            crossedOutBy = crossedOutBy,
            // Plan fields; the instants in whole seconds, keeping a local sub-second one, as checkedAt
            // (ServicesSharedListItemMerge.swift:812-827).
            startAt = if (item.startAt?.let(ServerBounds::epochSeconds) == startAt) item.startAt else startAt?.let(ServerBounds::instant),
            endAt = if (item.endAt?.let(ServerBounds::epochSeconds) == endAt) item.endAt else endAt?.let(ServerBounds::instant),
            durationMinutes = durationMinutes,
            dayDate = dayDate,
            place = if (item.place?.let(SyncedPlace::from) == place) item.place else place?.toPlace(),
            bookingRef = bookingRef,
            costMinor = costMinor,
            currency = currency,
            travelModeToNext = travelModeToNext,
            // Compared as sent, so one taken away here ("") stays marked.
            mealJson = if (ServerBounds.stored(item.mealJson, ServerBounds.MEAL_LENGTH) == meal) item.mealJson else meal,
            mealShoppingJson =
                if (ServerBounds.stored(item.mealShoppingJson, ServerBounds.MEAL_SHOPPING_LENGTH) == mealShopping) {
                    item.mealShoppingJson
                } else {
                    mealShopping
                },
            cancelByText = if (ServerBounds.cancelBy(item.cancelByText) == cancelBy) item.cancelByText else cancelBy,
            // Likewise; this device's photo position and capture stay with the server's value.
            factsJson =
                if (ItemFactsWire.shared(item.factsJson) == facts) {
                    item.factsJson
                } else {
                    facts?.let { ItemFactsWire.keepingLocal(it, item.factsJson) }
                },
        )

    public companion object {
        /**
         * The optional item columns [fullBodyFields] leaves out until set, each with the migration that adds it
         * (iOS `optionalColumns`, ServicesSharedListItemMerge.swift:348-360). A full row with a single writer, the owner's
         * own rows (the first share and the personal backup: API_CONTRACT §5.2, §8), sends every one of them, null when
         * unset: those rows have the same ids, so a value cleared after a backup must be cleared on the server before the
         * list is shared, or the next pull brings it back. A server without a column answers PGRST204 to every such row,
         * so a column joins this list only once its migration is live or ROLLOUT requires it before the apps ship. `meal`,
         * `meal_shopping` (20261226100000), `cancel_by` (20261228100000) and `facts` (20270101100000) aren't in it: V1 must back up to a server without
         * them, so `SupabaseRows.item` names them only for an item that had one.
         */
        public val OPTIONAL_COLUMNS: List<String> =
            listOf(
                "assignee_id", // 20261017120000 (live)
                "assignee_name",
                "due_at", // 20261019120000 (live)
                "link", // 20261107120000
                "crossed_out_at", // 20261107130000
                "crossed_out_by",
                // 20261107150000 (trips): ROLLOUT pushes it before either app ships trips (ServicesSharedListItemMerge.swift:568-571).
                "start_at",
                "end_at",
                "duration_minutes",
                "day_date",
                "place_name",
                "place_address",
                "place_lat",
                "place_lng",
                "place_maps_id",
                "place_tz",
                "booking_ref",
                "cost_minor",
                "currency",
                "travel_mode_to_next",
                // 20261107200100 (link price): ROLLOUT pushes it before either app ships
                "link_price_minor",
                "link_price_currency",
                "link_price_at",
                "link_price_key",
            )

        /** An item's replicated fields, with numbers and names brought within the server's bounds. */
        public fun from(item: ListItem): SyncedItemFields =
            withPlan(
                item.startAt?.let(ServerBounds::epochSeconds),
                item.endAt?.let(ServerBounds::epochSeconds),
                item.durationMinutes,
                item.dayDate,
                item.place,
                item.bookingRef,
                item.costMinor,
                item.currency,
                item.travelModeToNext,
            ) {
                SyncedItemFields(
                    name = item.name,
                    emoji = item.emoji,
                    quantity = ServerBounds.quantity(item.quantity),
                    unit = item.unit,
                    category = item.category.raw,
                    isChecked = item.isChecked,
                    sortOrder = item.sortOrder,
                    notes = item.notes,
                    price = ServerBounds.amount(item.estimatedPrice),
                    recipeSource = item.recipeSource,
                    checkedBy = item.checkedBy,
                    checkedAt = item.checkedAt?.let(ServerBounds::epochSeconds),
                    assigneeId = item.assignedToUserId?.lowercase(),
                    assigneeName = item.assignedTo?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
                    dueAt = item.dueDate?.let(ServerBounds::epochSeconds),
                    link = ServerBounds.link(item.link),
                    // The raw pair, even while the item is checked (ServicesSharedListItemMerge.swift:489-490).
                    crossedOutAt = item.crossedOutAt?.let(ServerBounds::epochSeconds),
                    crossedOutBy = item.crossedOutBy?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
                    meal = ServerBounds.stored(item.mealJson, ServerBounds.MEAL_LENGTH),
                    mealShopping = ServerBounds.stored(item.mealShoppingJson, ServerBounds.MEAL_SHOPPING_LENGTH),
                    cancelBy = ServerBounds.cancelBy(item.cancelByText),
                    facts = ItemFactsWire.shared(item.factsJson),
                )
            }.withLinkPrice(item.linkPrice?.let { ServerBounds.linkPrice(it.amountMinor, it.currency, it.at, it.key) })

        /**
         * Remote values, keeping the local emoji and category when the server's are
         * missing or unknown to this app version. Numbers are clamped: another client
         * (or the web) can store values this app would never produce.
         */
        public fun from(
            remote: RemoteListItem,
            fallback: ListItem,
        ): SyncedItemFields =
            withPlan(
                SupabaseTimestamp.parse(remote.startAt)?.let(ServerBounds::epochSeconds),
                SupabaseTimestamp.parse(remote.endAt)?.let(ServerBounds::epochSeconds),
                remote.durationMinutes,
                remote.dayDate,
                place(remote),
                remote.bookingRef,
                remote.costMinor,
                remote.currency,
                remote.travelModeToNext,
            ) {
                SyncedItemFields(
                    name = remote.name,
                    emoji = remote.emoji?.takeIf { it.isNotEmpty() } ?: fallback.emoji,
                    quantity = ServerBounds.quantity(remote.quantity),
                    unit = remote.unit,
                    category = if (AisleCategory.fromRaw(remote.category) != null) remote.category else fallback.category.raw,
                    isChecked = remote.isChecked,
                    sortOrder = remote.sortOrder,
                    notes = remote.notes,
                    price = ServerBounds.amount(remote.price),
                    recipeSource = remote.recipeSource,
                    checkedBy = remote.checkedBy,
                    checkedAt = SupabaseTimestamp.parse(remote.checkedAt)?.let(ServerBounds::epochSeconds),
                    assigneeId = remote.assigneeId?.lowercase(),
                    assigneeName = remote.assigneeName,
                    dueAt = SupabaseTimestamp.parse(remote.dueAt)?.let(ServerBounds::epochSeconds),
                    // A link another client stored outside the bounds is dropped on arrival (ServicesSharedListItemMerge.swift:548).
                    link = ServerBounds.link(remote.link),
                    // Clamped as checked_at is; the name as it is, as checked_by (ServicesSharedListItemMerge.swift:549-550).
                    crossedOutAt = SupabaseTimestamp.parse(remote.crossedOutAt)?.let(ServerBounds::epochSeconds),
                    crossedOutBy = remote.crossedOutBy,
                    meal = ServerBounds.stored(remote.meal, ServerBounds.MEAL_LENGTH),
                    mealShopping = ServerBounds.stored(remote.mealShopping, ServerBounds.MEAL_SHOPPING_LENGTH),
                    cancelBy = ServerBounds.cancelBy(remote.cancelBy),
                    // A realtime row can leave out a long value that didn't change: not sent is never "taken away".
                    facts = if (remote.sendsFacts) ItemFactsWire.text(remote.facts) else ItemFactsWire.shared(fallback.factsJson),
                )
            }.withLinkPrice(
                // Re-bounded, so another writer's value can't look like a local edit (M9e §3.1).
                ServerBounds.linkPrice(
                    remote.linkPriceMinor,
                    remote.linkPriceCurrency,
                    SupabaseTimestamp.parse(remote.linkPriceAt),
                    remote.linkPriceKey,
                ),
            )

        /**
         * [fields] with the plan groups through their `ServerBounds` rules, from the model or a remote row alike: a remote
         * value is re-bounded so another writer's value can't look like a local edit (iOS `setPlan`,
         * ServicesSharedListItemMerge.swift:511-527).
         */
        private inline fun withPlan(
            start: Long?,
            end: Long?,
            duration: Int?,
            day: String?,
            place: Place?,
            bookingRef: String?,
            costMinor: Long?,
            currency: String?,
            travelMode: String?,
            fields: () -> SyncedItemFields,
        ): SyncedItemFields {
            val (startAt, endAt, minutes) = ServerBounds.planTimes(start, end, duration)
            val cost = ServerBounds.cost(costMinor, currency)
            return fields().copy(
                startAt = startAt,
                endAt = endAt,
                durationMinutes = minutes,
                dayDate = ServerBounds.dayDate(day),
                place = ServerBounds.place(place)?.let(SyncedPlace::from),
                bookingRef = ServerBounds.bookingRef(bookingRef),
                costMinor = cost?.first,
                currency = cost?.second,
                travelModeToNext = ServerBounds.travelMode(travelMode),
            )
        }

        /**
         * A `list_items` row's place, unbounded: null unless the name and both coordinates are present
         * (`list_items_place_complete`; iOS `Place.complete`, ModelsPlace.swift:49-56).
         */
        private fun place(remote: RemoteListItem): Place? {
            val name = remote.placeName ?: return null
            val latitude = remote.placeLat ?: return null
            val longitude = remote.placeLng ?: return null
            return Place(name, remote.placeAddress, latitude, longitude, remote.placeMapsId, remote.placeTz)
        }

        private fun text(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

        private fun number(value: Double?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

        private fun stamp(seconds: Long?): JsonElement =
            seconds?.let { JsonPrimitive(SupabaseTimestamp.format(ServerBounds.instant(it))) } ?: JsonNull
    }
}
