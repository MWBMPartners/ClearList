package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/** The `project_*` columns (API_CONTRACT §14.1; iOS `SyncedProject`). */
@Serializable
public data class SyncedProject(
    val type: String? = null,
    /** The budget pair: both or neither ([of] makes them so). */
    val budgetMinor: Long? = null,
    val budgetCurrency: String? = null,
) {
    public fun hasSameBudget(other: SyncedProject?): Boolean = other?.budgetMinor == budgetMinor && other?.budgetCurrency == budgetCurrency

    public companion object {
        /** With a budget the server's CHECKs take, else none. */
        public fun of(
            type: String?,
            budgetMinor: Long?,
            budgetCurrency: String?,
        ): SyncedProject {
            val valid =
                budgetMinor != null &&
                    budgetMinor in 1..1_000_000_000L &&
                    budgetCurrency != null &&
                    budgetCurrency.length == 3 &&
                    budgetCurrency.all { it in 'A'..'Z' }
            return SyncedProject(type, budgetMinor.takeIf { valid }, budgetCurrency.takeIf { valid })
        }
    }
}

/**
 * What the trip hub keeps on a trip's row (API_CONTRACT §18.1; iOS `SyncedTrip`). Only an itinerary has any, so no other
 * list's writes change.
 */
@Serializable
public data class SyncedTrip(
    val travellers: Int? = null,
    /** `StayDraft.text`, whether or not this version can read it. One value: the last editor's, whole. */
    val stayDraft: String? = null,
    /** The budget pair: both or neither. */
    val budgetMinor: Long? = null,
    val budgetCurrency: String? = null,
    /**
     * The row said nothing about these ([RemoteList.sendsTripColumns], [RemoteList.sendsStayDraft]); [ListMetadataJournal]
     * fills them in ([filled]). Not part of the value: they aren't compared or stored.
     */
    @Transient val lacksAll: Boolean = false,
    @Transient val lacksDraft: Boolean = false,
) {
    override fun equals(other: Any?): Boolean =
        other is SyncedTrip && travellers == other.travellers && stayDraft == other.stayDraft && hasSameBudget(other)

    override fun hashCode(): Int = listOf(travellers, stayDraft, budgetMinor, budgetCurrency).hashCode()

    private fun hasSameBudget(other: SyncedTrip) = budgetMinor == other.budgetMinor && budgetCurrency == other.budgetCurrency

    /** What the row left out is as [held] has it: never a reason to clear it. */
    public fun filled(held: SyncedTrip): SyncedTrip =
        when {
            lacksAll -> held.copy(lacksAll = false, lacksDraft = false)
            lacksDraft -> copy(stayDraft = held.stayDraft, lacksDraft = false)
            else -> this
        }

    /** Each column that differs; clearing one sends null. */
    public fun changes(since: SyncedTrip): Map<String, JsonElement> =
        buildMap {
            if (travellers != since.travellers) put("travellers", travellers?.let(::JsonPrimitive) ?: JsonNull)
            if (stayDraft != since.stayDraft) put("stay_draft", stayDraft?.let(::JsonPrimitive) ?: JsonNull)
            if (!hasSameBudget(since)) {
                put("project_budget_minor", budgetMinor?.let(::JsonPrimitive) ?: JsonNull)
                put("project_budget_currency", budgetCurrency?.let(::JsonPrimitive) ?: JsonNull)
            }
        }

    public fun merging(
        local: SyncedTrip,
        baseline: SyncedTrip,
    ): SyncedTrip {
        val keepBudget = !local.hasSameBudget(baseline)
        return copy(
            travellers = if (local.travellers != baseline.travellers) local.travellers else travellers,
            stayDraft = if (local.stayDraft != baseline.stayDraft) local.stayDraft else stayDraft,
            budgetMinor = if (keepBudget) local.budgetMinor else budgetMinor,
            budgetCurrency = if (keepBudget) local.budgetCurrency else budgetCurrency,
        )
    }

    /** Compared as sent, so one taken away here (0 or "") stays marked. */
    public fun applyTo(list: ClearList): ClearList {
        val held = of(list)
        val next = filled(held)
        val sameBudget = held.hasSameBudget(next)
        return list.copy(
            travellers = if (held.travellers == next.travellers) list.travellers else next.travellers,
            stayDraftJson = if (held.stayDraft == next.stayDraft) list.stayDraftJson else next.stayDraft,
            projectBudgetMinor = if (sameBudget) list.projectBudgetMinor else next.budgetMinor,
            projectBudgetCurrency = if (sameBudget) list.projectBudgetCurrency else next.budgetCurrency,
        )
    }

    public companion object {
        /** Within the server's bounds; what is outside them, 0 and "" included, reads as none. */
        public fun of(
            travellers: Int?,
            stayDraft: String?,
            budgetMinor: Long?,
            budgetCurrency: String?,
        ): SyncedTrip {
            val budget = ServerBounds.cost(budgetMinor, budgetCurrency)?.takeIf { it.first > 0 }
            return SyncedTrip(
                travellers = travellers?.takeIf { it in 1..99 },
                stayDraft = ServerBounds.stored(stayDraft, ServerBounds.STAY_DRAFT_LENGTH),
                budgetMinor = budget?.first,
                budgetCurrency = budget?.second,
            )
        }

        public fun of(list: ClearList): SyncedTrip =
            of(list.travellers, list.stayDraftJson, list.projectBudgetMinor, list.projectBudgetCurrency)
    }
}

/**
 * A shared list's replicated fields (iOS `SyncedListMetadata`,
 * `ServicesListMetadataJournal.swift:3-229`; SYNC_SPEC §5). Pin, archive and list type
 * are personal or fixed, so they aren't here.
 *
 * Two merge groups (M4 design §1.6): the dates ([eventAt], [eventEndAt]) and the place ([eventPlace], [place]). Each
 * merges and is PATCHed whole; every other field merges on its own.
 */
@Serializable
public data class SyncedListMetadata(
    val name: String,
    val emoji: String,
    val accentColorHex: String,
    val budget: Double? = null,
    /** Whole seconds. */
    val eventAt: Long? = null,
    val eventPlace: String? = null,
    /**
     * The event's end (`event_end_at`, 20261107140000): whole seconds; null without a start, before it, or more than 366
     * days after it ([ServerBounds.eventEndSeconds]). Journals written before M4 decode it as null.
     */
    val eventEndAt: Long? = null,
    /** The structured place (`place_*`), within [ServerBounds.place]. Journals written before M4 decode it as null. */
    val place: SyncedPlace? = null,
    /**
     * The structure group (`layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent`; 20261107150000, M5 design
     * §1.7; ServicesListMetadataJournal.swift:18-24): owner-only, merged and sent as a whole. Ids lowercased ([from] makes
     * them so). Journals written before M5 decode them as null.
     */
    val layout: String? = null,
    val parentListId: String? = null,
    val rootListId: String? = null,
    val sortOrderInParent: Int? = null,
    /**
     * The group (`group_id`; 20261219100000, docs/groups/DESIGN.md D15): the fifth structure column, owner-only, sent with
     * the other four once any is set. Journals written before groups decode it as null.
     */
    val groupId: String? = null,
    /**
     * Null for a list that is no project, and for a server that doesn't say (before 20261223100000): never a reason to
     * clear what the device holds. Journals written before projects decode it as null.
     */
    val project: SyncedProject? = null,
    /** Empty for a list that is no trip. Journals written before the trip hub decode it as empty. */
    val trip: SyncedTrip = SyncedTrip(),
    /**
     * What the list is for (20270101100000). "" is none; null when the server doesn't say or the device never had one,
     * which is never a reason to clear what the other holds (iOS `SyncedListMetadata.purpose`).
     */
    val purpose: String? = null,
) {
    // Structure (M5; ServicesListMetadataJournal.swift:77-127)

    /** The five structure fields are equal. */
    public fun hasSameStructure(other: SyncedListMetadata): Boolean =
        layout == other.layout &&
            parentListId == other.parentListId &&
            rootListId == other.rootListId &&
            sortOrderInParent == other.sortOrderInParent &&
            groupId == other.groupId

    /** Whether any structure field is set (a trip, or a list in one). */
    val hasStructure: Boolean
        get() = layout != null || parentListId != null || rootListId != null || sortOrderInParent != null || groupId != null

    /** A copy with [other]'s five structure fields (members always take the server's shape; a refused or corrected one snaps back). */
    public fun adoptingStructure(other: SyncedListMetadata): SyncedListMetadata =
        copy(
            layout = other.layout,
            parentListId = other.parentListId,
            rootListId = other.rootListId,
            sortOrderInParent = other.sortOrderInParent,
            groupId = other.groupId,
        )

    /** A copy with the remote row's four structure fields. */
    public fun adoptingStructure(remote: RemoteList): SyncedListMetadata = adoptingStructure(from(remote))

    /** A copy with the structure the server returned from a PATCH (`patchListMetadataRow`). */
    public fun adoptingStructure(shape: RemoteListShape): SyncedListMetadata =
        copy(
            layout = ServerBounds.layout(shape.layout),
            parentListId = shape.parentListId?.lowercase(),
            rootListId = shape.rootListId?.lowercase(),
            sortOrderInParent = ServerBounds.sortOrderInParent(shape.sortOrderInParent),
            groupId = shape.groupId?.lowercase(),
        )

    /**
     * The structure columns for a full row: all four (values or null) once any is set, else none, so a list that was never
     * in a trip sends none (servers before 20261107150000 take it). Only the owner's or a personal copy's rows carry them
     * (`SupabaseRows.list`).
     */
    public fun structureFields(): Map<String, JsonElement> = if (hasStructure) structureColumns() else emptyMap()

    /**
     * All four structure columns, null when unset: for a row only its owner writes (the first share), so a list moved out
     * of a trip or turned back into a list is reshaped on the server too.
     */
    public fun soleWriterStructureFields(): Map<String, JsonElement> = structureColumns()

    private fun structureColumns(): Map<String, JsonElement> =
        mapOf(
            "layout" to (layout?.let(::JsonPrimitive) ?: JsonNull),
            "parent_list_id" to (parentListId?.let(::JsonPrimitive) ?: JsonNull),
            "root_list_id" to (rootListId?.let(::JsonPrimitive) ?: JsonNull),
            "sort_order_in_parent" to (sortOrderInParent?.let(::JsonPrimitive) ?: JsonNull),
            "group_id" to (groupId?.let(::JsonPrimitive) ?: JsonNull),
        )

    /**
     * The patch to send (ServicesListMetadataJournal.swift:189-198). [includeStructure] is false for anyone but the owner,
     * whose shape the server keeps anyway: structure columns are then never sent. When true, all four go once the group
     * differs from the baseline (a first push only when one is set).
     */
    public fun changes(
        since: SyncedListMetadata?,
        includeStructure: Boolean,
    ): JsonObject {
        val patch = changes(since)
        val differs = since?.let { !hasSameStructure(it) } ?: hasStructure
        return if (includeStructure && differs) JsonObject(patch + structureColumns()) else patch
    }

    /**
     * The five structure fields onto [list] (iOS `applyStructure`, :244-253). A parent or root id that isn't a uuid reads as
     * null.
     */
    public fun applyStructure(list: ClearList): ClearList =
        list.copy(
            layout = layout,
            parentListId = parentListId?.let(::uuidOrNull),
            rootListId = rootListId?.let(::uuidOrNull),
            sortOrderInParent = sortOrderInParent,
            groupId = groupId?.let(::uuidOrNull),
        )

    /**
     * The event columns for a full row, only those that are set: `event_at`, `event_end_at`, `event_place`, and the six
     * `place_*` (explicit nulls for its missing optionals) once there's a place. A list that never had an end or a place
     * sends neither, so servers before 20261107140000 still take it (ServicesListMetadataJournal.swift:130-140).
     */
    public fun eventFields(): Map<String, JsonElement> =
        buildMap {
            eventAt?.let { put("event_at", stamp(it)) }
            eventEndAt?.let { put("event_end_at", stamp(it)) }
            eventPlace?.let { put("event_place", JsonPrimitive(it)) }
            place?.let { putAll(it.columns()) }
        }

    /**
     * [eventFields] with every event column, null when unset, for a list row only its owner writes
     * (`SupabaseRows.list(soleWriter = true)`: the first share and the personal backup). An event, end or place removed
     * after a backup is then removed on the server too, before anyone joins
     * (iOS `soleWriterEventFields`, ServicesListMetadataJournal.swift:142-153): `event_at`, M4's `event_end_at`, `event_place`
     * and the six `place_*` columns (20261107140000, which ROLLOUT requires before the apps ship), a set value winning.
     */
    public fun soleWriterEventFields(): Map<String, JsonElement> =
        mapOf("event_at" to JsonNull, "event_end_at" to JsonNull, "event_place" to JsonNull) +
            SyncedPlace.CLEARED_COLUMNS + eventFields()

    /**
     * The server's copy (this) with every field the user changed since
     * [baseline] kept, by group for the dates and the place
     * (ServicesListMetadataJournal.swift:147-171). Without a baseline nothing proves a
     * local value is an edit rather than a stale copy, so the server's copy wins:
     * keeping local values would PATCH them over every member's list.
     */
    public fun merging(
        local: SyncedListMetadata,
        baseline: SyncedListMetadata?,
    ): SyncedListMetadata {
        // A server that says nothing about the project leaves the device's.
        val project = mergedProject(local, baseline)
        baseline ?: return copy(project = project, purpose = purpose ?: local.purpose)
        val purposeEdited = local.purpose.orEmpty() != baseline.purpose.orEmpty()
        // Any local change to a group keeps all of its local fields, so a concurrent text edit and place pick (or start
        // and end) can't mix into a mismatched pair.
        val datesEdited = local.eventAt != baseline.eventAt || local.eventEndAt != baseline.eventEndAt
        val placeEdited = local.eventPlace != baseline.eventPlace || local.place != baseline.place
        return SyncedListMetadata(
            name = if (local.name != baseline.name) local.name else name,
            emoji = if (local.emoji != baseline.emoji) local.emoji else emoji,
            accentColorHex = if (local.accentColorHex != baseline.accentColorHex) local.accentColorHex else accentColorHex,
            budget = if (local.budget != baseline.budget) local.budget else budget,
            eventAt = if (datesEdited) local.eventAt else eventAt,
            eventEndAt = if (datesEdited) local.eventEndAt else eventEndAt,
            eventPlace = if (placeEdited) local.eventPlace else eventPlace,
            place = if (placeEdited) local.place else place,
            project = project,
            trip = trip.merging(local.trip, baseline.trip),
            purpose = if (purposeEdited) local.purpose else purpose ?: local.purpose,
        ).let {
            // The structure group as a whole (M5 §4.8; ServicesListMetadataJournal.swift:183-185): only the owner's copy
            // ever has a local change to keep; members pass a local copy that already took the server's shape.
            if (!local.hasSameStructure(baseline)) it.adoptingStructure(local) else it.adoptingStructure(this)
        }
    }

    /** The type on its own, the budget pair as a whole (iOS `merging`). */
    private fun mergedProject(
        local: SyncedListMetadata,
        baseline: SyncedListMetadata?,
    ): SyncedProject? {
        val theirs = project ?: return local.project
        val mine = local.project
        if (baseline == null || mine == null) return theirs
        val keepType = mine.type != baseline.project?.type
        val keepBudget = !mine.hasSameBudget(baseline.project)
        return SyncedProject(
            type = if (keepType) mine.type else theirs.type,
            budgetMinor = if (keepBudget) mine.budgetMinor else theirs.budgetMinor,
            budgetCurrency = if (keepBudget) mine.budgetCurrency else theirs.budgetCurrency,
        )
    }

    /** The project columns for a full row: only what is set. */
    public fun projectFields(): Map<String, JsonElement> =
        buildMap {
            project?.type?.let { put("project_type", JsonPrimitive(it)) }
            val minor = project?.budgetMinor
            val currency = project?.budgetCurrency
            if (minor != null && currency != null) {
                put("project_budget_minor", JsonPrimitive(minor))
                put("project_budget_currency", JsonPrimitive(currency))
            }
        }

    /** [projectFields] with a cleared budget as nulls, for a row only its owner writes. */
    public fun soleWriterProjectFields(): Map<String, JsonElement> =
        if (project == null) {
            emptyMap()
        } else {
            mapOf<String, JsonElement>("project_budget_minor" to JsonNull, "project_budget_currency" to JsonNull) + projectFields()
        }

    /**
     * The PATCH body without structure columns (ServicesListMetadataJournal.swift:200-232); any other field as
     * `changes(since, includeStructure)`. With no baseline: name, emoji, colour and budget
     * always, event columns only once set. Each event group is sent whole when any of it changed: `event_at` and
     * `event_place` when there's a baseline or a value; `event_end_at` and the six `place_*` only when the baseline's or
     * the current value is set, so an end or a place that was never set is never sent (older servers lack those
     * columns). Clearing sends null.
     */
    public fun changes(since: SyncedListMetadata?): JsonObject =
        JsonObject(
            buildMap {
                if (since?.name != name) put("name", JsonPrimitive(name))
                if (since?.emoji != emoji) put("emoji", JsonPrimitive(emoji))
                if (since?.accentColorHex != accentColorHex) put("accent_color_hex", JsonPrimitive(accentColorHex))
                if (since == null || since.budget != budget) put("budget", budget?.let(::JsonPrimitive) ?: JsonNull)
                if (since?.eventAt != eventAt || since?.eventEndAt != eventEndAt) {
                    if (since != null || eventAt != null) put("event_at", eventAt?.let(::stamp) ?: JsonNull)
                    if (since?.eventEndAt != null || eventEndAt != null) put("event_end_at", eventEndAt?.let(::stamp) ?: JsonNull)
                }
                if (since?.eventPlace != eventPlace || since?.place != place) {
                    if (since != null || eventPlace != null) put("event_place", eventPlace?.let(::JsonPrimitive) ?: JsonNull)
                    if (since?.place != null || place != null) putAll(place?.columns() ?: SyncedPlace.CLEARED_COLUMNS)
                }
                if (project != null) {
                    // The type is never cleared: an older app's other layout plus a type is how a project is known again.
                    if (project.type != null && project.type != since?.project?.type) put("project_type", JsonPrimitive(project.type))
                    if (!project.hasSameBudget(since?.project) && (since?.project != null || project.budgetMinor != null)) {
                        put("project_budget_minor", project.budgetMinor?.let(::JsonPrimitive) ?: JsonNull)
                        put("project_budget_currency", project.budgetCurrency?.let(::JsonPrimitive) ?: JsonNull)
                    }
                }
                putAll(trip.changes(since?.trip ?: SyncedTrip()))
                if (purpose != null && purpose != since?.purpose.orEmpty() && UniversalColumns.live) {
                    put("purpose", if (purpose.isEmpty()) JsonNull else JsonPrimitive(purpose))
                }
            },
        )

    /**
     * [list] showing these fields (ServicesListMetadataJournal.swift:216-228). The dates are compared in whole seconds,
     * so a local sub-second time survives; the text and the place come from the same merged group, so they never
     * disagree. Kotlin's `==` on strings compares UTF-16 units, which is iOS's scalar-by-scalar `sameText`.
     */
    public fun applyTo(list: ClearList): ClearList =
        list
            .copy(
                name = name,
                emoji = emoji,
                accentColorHex = accentColorHex,
                budget = budget,
                eventDate =
                    if (list.eventDate?.let(ServerBounds::epochSeconds) ==
                        eventAt
                    ) {
                        list.eventDate
                    } else {
                        eventAt?.let(ServerBounds::instant)
                    },
                eventEndDate =
                    if (list.eventEndDate?.let(ServerBounds::epochSeconds) == eventEndAt) {
                        list.eventEndDate
                    } else {
                        eventEndAt?.let(ServerBounds::instant)
                    },
                eventPlace = eventPlace,
                place = place?.toPlace(),
                projectType = if (project != null) project.type else list.projectType,
                projectBudgetMinor = if (project != null) project.budgetMinor else list.projectBudgetMinor,
                projectBudgetCurrency = if (project != null) project.budgetCurrency else list.projectBudgetCurrency,
            ).let(::applyStructure)
            .let { if (layout == TripLayout.ITINERARY) trip.applyTo(it) else it }
            .let { if (purpose != null && it.purpose.orEmpty() != purpose) it.copy(purpose = purpose) else it }

    public companion object {
        /** The structure columns a patch carries (`patchListMetadataRow` asks for the stored shape back). */
        public val STRUCTURE_COLUMN_NAMES: Set<String> =
            setOf("layout", "parent_list_id", "root_list_id", "sort_order_in_parent", "group_id")

        private fun uuidOrNull(id: String): UUID? = runCatching { UUID.fromString(id) }.getOrNull()

        public fun from(list: ClearList): SyncedListMetadata {
            val eventAt = list.eventDate?.let(ServerBounds::epochSeconds)
            return SyncedListMetadata(
                name = list.name,
                emoji = list.emoji,
                accentColorHex = list.accentColorHex,
                budget = ServerBounds.amount(list.budget),
                eventAt = eventAt,
                eventPlace = list.eventPlace?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
                eventEndAt = ServerBounds.eventEndSeconds(list.eventEndDate?.let(ServerBounds::epochSeconds), eventAt),
                // The effective place (`EventPlace.effective`): one the text no longer names is never sent.
                place = ServerBounds.place(list.place)?.takeIf { list.eventPlace == it.name }?.let(SyncedPlace::from),
                layout = ServerBounds.layout(list.layout),
                parentListId = list.parentListId?.toString()?.lowercase(),
                rootListId = list.rootListId?.toString()?.lowercase(),
                sortOrderInParent = ServerBounds.sortOrderInParent(list.sortOrderInParent),
                groupId = list.groupId?.toString()?.lowercase(),
                // Only a list that is or was a project has the columns, so no other list's writes change.
                project =
                    if (list.layout == ProjectLayout.PROJECT || list.projectType != null) {
                        SyncedProject.of(list.projectType, list.projectBudgetMinor, list.projectBudgetCurrency)
                    } else {
                        null
                    },
                trip = if (list.layout == TripLayout.ITINERARY) SyncedTrip.of(list) else SyncedTrip(),
                purpose = ItemFactsWire.purpose(list.purpose),
            )
        }

        /**
         * The server's copy. `event_place` isn't re-bounded (the server's CHECK already holds it), but the place is:
         * rounding is idempotent, and another writer's 7-decimal coordinate must not look like a local edit
         * (ServicesListMetadataJournal.swift:36-48). `"infinity"` timestamps parse as absent ([SupabaseTimestamp.parse]).
         */
        public fun from(remote: RemoteList): SyncedListMetadata {
            val eventAt = SupabaseTimestamp.parse(remote.eventAt)?.let(ServerBounds::epochSeconds)
            return SyncedListMetadata(
                name = remote.name,
                emoji = remote.emoji,
                accentColorHex = remote.accentColorHex,
                budget = ServerBounds.amount(remote.budget),
                eventAt = eventAt,
                eventPlace = remote.eventPlace,
                eventEndAt =
                    ServerBounds.eventEndSeconds(
                        SupabaseTimestamp.parse(remote.eventEndAt)?.let(ServerBounds::epochSeconds),
                        eventAt,
                    ),
                place = ServerBounds.place(SyncedPlace.from(remote))?.let(SyncedPlace::from),
                layout = ServerBounds.layout(remote.layout),
                parentListId = remote.parentListId?.lowercase(),
                rootListId = remote.rootListId?.lowercase(),
                sortOrderInParent = ServerBounds.sortOrderInParent(remote.sortOrderInParent),
                groupId = remote.groupId?.lowercase(),
                project =
                    if (remote.sendsProjectColumns && (remote.layout == ProjectLayout.PROJECT || remote.projectType != null)) {
                        SyncedProject.of(remote.projectType, remote.projectBudgetMinor, remote.projectBudgetCurrency)
                    } else {
                        null
                    },
                trip =
                    when {
                        remote.layout != TripLayout.ITINERARY -> SyncedTrip()
                        !remote.sendsTripColumns -> SyncedTrip(lacksAll = true)
                        else ->
                            SyncedTrip
                                .of(
                                    remote.travellersColumn,
                                    remote.stayDraftColumn,
                                    remote.projectBudgetMinor,
                                    remote.projectBudgetCurrency,
                                ).copy(lacksDraft = !remote.sendsStayDraft)
                    },
                purpose = if (remote.sendsPurpose) remote.purposeColumn.orEmpty() else null,
            )
        }

        /** A whole-second UTC `Z` timestamp. */
        private fun stamp(seconds: Long): JsonElement = JsonPrimitive(SupabaseTimestamp.format(ServerBounds.instant(seconds)))
    }
}
