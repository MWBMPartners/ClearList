package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.RecurringInterval
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

/**
 * A list (iOS `ClearList`, `ModelsList.swift`), keyed by `(accountScope, id)`
 * so two accounts' copies of one shared list never collide (SYNC_SPEC §1.2).
 * [accountScope] holds iOS `sharedAccountScope`: the account a shared copy
 * belongs to, or [PERSONAL_SCOPE] for a personal list, which every account
 * sees. Sharing a personal list in place moves it to its account's scope
 * (`ClearListDao.moveToScope`); its items, photos and recipes follow.
 *
 * Left out, as nothing on Android reads or writes them: `isSplit`,
 * `weeklyBudgetResetDate` and `budgetCarryover` (unused, kept on iOS because
 * CloudKit can't drop fields), `cloudShareRecordName` (legacy CloudKit
 * sharing), `legacyRecoveryCompleted` (recovery of pre-scope iOS copies) and
 * `storeLayout` (iOS never creates a `StoreLayout`; it only copies one between
 * a template and a list).
 */
@Entity(
    tableName = "lists",
    primaryKeys = ["accountScope", "id"],
    // A tree's lists by root and by parent (version 5, M5 design §1.4). No foreign key between lists: a subtree is deleted
    // in one transaction (`RoomSharedListStore.deleteSubtree`), and a stop can arrive before its trip.
    indices = [Index("id"), Index("accountScope", "rootListId"), Index("accountScope", "parentListId")],
)
public data class ClearListEntity(
    val id: UUID = UUID.randomUUID(),
    val accountScope: String = PERSONAL_SCOPE,
    val name: String = "",
    val emoji: String = "📝",
    /** [ListType] raw value. */
    val listType: String = ListType.GENERAL.raw,
    val accentColorHex: String = "#007AFF",
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    val isPermanent: Boolean = false,
    val isTemplate: Boolean = false,
    val eventDate: Instant? = null,
    val eventPlace: String? = null,
    /** When the event ends (iOS `ClearList.eventEndDate`); version 4 (`ClearlistMigrations.MIGRATION_3_4`). */
    val eventEndDate: Instant? = null,
    /**
     * The event's structured place as flat columns (iOS `placeName`…`placeTimeZoneID`, ModelsList.swift:32-39), version
     * 4. No `@Embedded`: a nullable embedded type with non-null fields is ambiguous in Room (M4 design §1.3). A place
     * needs [placeName], [placeLatitude] and [placeLongitude].
     */
    val placeName: String? = null,
    val placeAddress: String? = null,
    val placeLatitude: Double? = null,
    val placeLongitude: Double? = null,
    val placeMapsId: String? = null,
    val placeTimeZoneId: String? = null,
    /**
     * The tree (iOS `layout`, `parentListID`, `rootListID`, `sortOrderInParent`, ModelsList.swift:153-167); version 5
     * (`ClearlistMigrations.MIGRATION_4_5`). Null for every plain list.
     */
    val layout: String? = null,
    val parentListId: UUID? = null,
    val rootListId: UUID? = null,
    val sortOrderInParent: Int? = null,
    /**
     * The group the list is in, and the List Rules the server wrote (iOS `groupID`, `rule…`, docs/groups/DESIGN.md §5.1);
     * version 10 (`ClearlistMigrations.MIGRATION_9_10`). No group and the Everyday rules for every existing list.
     */
    val groupId: UUID? = null,
    /** This person's own folder for the list (iOS `folderID`, D46); version 17 (`ClearlistMigrations.MIGRATION_16_17`). */
    val folderId: UUID? = null,
    val ruleMembersAdd: Boolean = true,
    val ruleMembersTick: Boolean = true,
    val ruleTickApproval: Boolean = false,
    val ruleMembersClear: Boolean = true,
    val ruleMembersDeleteOwn: Boolean = true,
    val rulesFollowGroup: Boolean = true,
    val rulesRev: Int = 0,
    /**
     * A project's type, budget and on-device links (iOS `projectType`, `projectBudgetMinor`, `projectBudgetCurrency`,
     * `projectLinksData`; ClearList V2 A5); version 11 (`ClearlistMigrations.MIGRATION_10_11`). Null for every other list.
     */
    val projectType: String? = null,
    val projectBudgetMinor: Long? = null,
    val projectBudgetCurrency: String? = null,
    /** [LocalProjectLink]s as JSON (ids only, no names); read and written with [ProjectLinkCodec]. */
    val projectLinks: String? = null,
    /**
     * The trip hub (iOS `travellers`, `stayDraftJSON`; ClearList V2 A11); version 13 (`ClearlistMigrations.MIGRATION_12_13`).
     * A trip's budget is the two columns above. Null for every other list.
     */
    val travellers: Int? = null,
    val stayDraftJSON: String? = null,
    /** What the list is for (iOS `purpose`; ClearList V2 A12); version 15 (`ClearlistMigrations.MIGRATION_14_15`). */
    val purpose: String? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now(),
    val isSharedRemotely: Boolean = false,
    val backupAccountScope: String? = null,
    /** [ShareRole] raw value. */
    val shareRole: String? = null,
    val shareOwnerId: String? = null,
    val budget: Double? = null,
    val archiveReason: String? = null,
    val completedAt: Instant? = null,
    /** [RecurrenceFrequency] value: 0 off, 1 daily, 2 weekly, 3 monthly. */
    val recurrenceFrequency: Int = 0,
    val recurrenceWeekday: Int? = null,
    val recurrenceDay: Int? = null,
    val recurrenceHour: Int = 20,
    val recurrenceMinute: Int = 0,
    val lastResetAt: Instant? = null,
    val reminderEnabled: Boolean = false,
    val reminderHour: Int = 17,
    val reminderMinute: Int = 0,
    val reminderWeekday: Int? = null,
    val reminderDate: Instant? = null,
) {
    public companion object {
        /** The scope of a personal list: no account, so never a user id or "guest". */
        public const val PERSONAL_SCOPE: String = ""
    }
}

/** The `projectLinks` column: iOS's `[LocalProjectLink]` JSON. What can't be read is left out, never a crash. */
public object ProjectLinkCodec {
    public fun encode(links: List<LocalProjectLink>): String? {
        if (links.isEmpty()) return null
        return JsonArray(
            links.map { link ->
                buildJsonObject {
                    put("id", link.id.toString())
                    put("role", link.role.raw)
                    put("kind", link.kind.raw)
                    put("target", link.target.toString())
                }
            },
        ).toString()
    }

    public fun decode(stored: String?): List<LocalProjectLink> {
        if (stored == null) return emptyList()
        val rows = runCatching { Json.parseToJsonElement(stored) }.getOrNull() as? JsonArray ?: return emptyList()
        return rows.mapNotNull { row ->
            val fields = row as? JsonObject ?: return@mapNotNull null

            fun text(key: String) = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

            fun id(key: String) = text(key)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            val kind = LocalProjectLink.Kind.entries.firstOrNull { it.raw == text("kind") } ?: return@mapNotNull null
            LocalProjectLink(
                id("id") ?: return@mapNotNull null,
                ProjectRole.fromWire(text("role")),
                kind,
                id("target") ?: return@mapNotNull null,
            )
        }
    }
}

/**
 * An item (iOS `ListItem`, `ModelsListItem.swift`), keyed like its list: the
 * same item id can sit in two accounts' copies. Deleting the list deletes it
 * (iOS cascade). Its photo is a separate row ([ListItemPhotoEntity]) so item
 * queries never load image bytes.
 */
@Entity(
    tableName = "list_items",
    primaryKeys = ["accountScope", "id"],
    foreignKeys = [
        ForeignKey(
            entity = ClearListEntity::class,
            parentColumns = ["accountScope", "id"],
            childColumns = ["accountScope", "listId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("accountScope", "listId")],
)
public data class ListItemEntity(
    val id: UUID = UUID.randomUUID(),
    val accountScope: String = ClearListEntity.PERSONAL_SCOPE,
    val listId: UUID,
    val name: String = "",
    val emoji: String = "",
    val quantity: Double = 1.0,
    val unit: String = "each",
    /** [AisleCategory] raw value. */
    val category: String = AisleCategory.OTHER.raw,
    val isChecked: Boolean = false,
    val checkedBy: String? = null,
    val checkedAt: Instant? = null,
    /** When it was crossed out (iOS `ListItem.crossedOutAt`); version 3 (`ClearlistMigrations.MIGRATION_2_3`). */
    val crossedOutAt: Instant? = null,
    /** Who crossed it out, a display name (iOS `ListItem.crossedOutBy`); version 3. */
    val crossedOutBy: String? = null,
    val notes: String? = null,
    val estimatedPrice: Double? = null,
    val isRecurring: Boolean = false,
    /** [RecurringInterval] raw value. */
    val recurringInterval: String? = null,
    val recipeSource: String? = null,
    val addedBy: String? = null,
    val assignedTo: String? = null,
    val assignedToUserID: String? = null,
    val dueDate: Instant? = null,
    /** The item's https link (iOS `ListItem.link`); version 2 (`ClearlistMigrations.MIGRATION_1_2`). */
    val link: String? = null,
    /**
     * The link's starting price (iOS `ListItem.linkPriceMinor`…`linkPriceKey`): the amount in minor units, its ISO code, when
     * it was read and the link's key; all four or none, read and written through `LinkPriceBaseline.bounded`. Version 9
     * (`ClearlistMigrations.MIGRATION_8_9`; docs/plans/designs/M9e-link-price-check.md §2.3).
     */
    val linkPriceMinor: Long? = null,
    val linkPriceCurrency: String? = null,
    val linkPriceAt: Instant? = null,
    val linkPriceKey: String? = null,
    /** V2's meals (iOS `ListItem.mealJSON`, `mealShoppingJSON`); version 11 (`ClearlistMigrations.MIGRATION_10_11`). */
    val mealJSON: String? = null,
    val mealShoppingJSON: String? = null,
    /** A booking's cancel-by date and what its confirmation said (iOS the same names); version 13. */
    val cancelByText: String? = null,
    val bookingSaidJSON: String? = null,
    /** An item's details (iOS `factsJSON`; ClearList V2 A12); version 15 (`ClearlistMigrations.MIGRATION_14_15`). */
    val factsJSON: String? = null,
    /** The item this plain row shows (iOS `sameItemID`; ClearList V2 A12, U4); version 16. Device only. */
    val sameItemID: UUID? = null,
    /**
     * A plan's fields (iOS `ListItem.startAt`…`travelModeToNext`, ModelsListItem.swift:61-89); version 5
     * (`ClearlistMigrations.MIGRATION_4_5`). The place is six flat columns, as the list's (M4 §1.3).
     */
    val startAt: Instant? = null,
    val endAt: Instant? = null,
    val durationMinutes: Int? = null,
    val dayDate: String? = null,
    val placeName: String? = null,
    val placeAddress: String? = null,
    val placeLatitude: Double? = null,
    val placeLongitude: Double? = null,
    val placeMapsId: String? = null,
    val placeTimeZoneId: String? = null,
    val bookingRef: String? = null,
    val costMinor: Long? = null,
    val currency: String? = null,
    val travelModeToNext: String? = null,
    val sortOrder: Int = 0,
    val createdAt: Instant = Instant.now(),
    /**
     * Who added and ticked the item as account ids, and a tick waiting for an admin (iOS `addedByUserID`, `checkedByUserID`,
     * `tickPending*`, docs/groups/DESIGN.md §5.1); version 10. Server-written: null until a pull fills them.
     */
    val addedByUserId: String? = null,
    val checkedByUserId: String? = null,
    val tickPendingBy: String? = null,
    val tickPendingAt: Instant? = null,
    val tickPendingName: String? = null,
    /** The newest accepted watch toggle per source, as iOS writes it: `{"source":sequence}`. */
    val extensionToggleSequencesJSON: String? = null,
)

/** An item's photo (iOS `ListItem.photoData`, a JPEG of at most 1600 px). Goes when its item does. */
@Entity(
    tableName = "list_item_photos",
    primaryKeys = ["accountScope", "itemId"],
    foreignKeys = [
        ForeignKey(
            entity = ListItemEntity::class,
            parentColumns = ["accountScope", "id"],
            childColumns = ["accountScope", "itemId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
)
public class ListItemPhotoEntity(
    public val accountScope: String,
    public val itemId: UUID,
    public val photoData: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is ListItemPhotoEntity &&
            accountScope == other.accountScope &&
            itemId == other.itemId &&
            photoData.contentEquals(other.photoData)

    override fun hashCode(): Int = 31 * (31 * accountScope.hashCode() + itemId.hashCode()) + photoData.contentHashCode()
}

public fun ClearListEntity.toDomain(): ClearList =
    ClearList(
        id = id,
        name = name,
        listType = ListType.fromRaw(listType),
        emoji = emoji,
        accentColorHex = accentColorHex,
        isPinned = isPinned,
        isArchived = isArchived,
        isPermanent = isPermanent,
        isTemplate = isTemplate,
        eventDate = eventDate,
        eventPlace = eventPlace,
        eventEndDate = eventEndDate,
        place = storedPlace(),
        layout = layout,
        parentListId = parentListId,
        rootListId = rootListId,
        sortOrderInParent = sortOrderInParent,
        groupId = groupId,
        folderId = folderId,
        rules = ListRules(ruleMembersAdd, ruleMembersTick, ruleTickApproval, ruleMembersClear, ruleMembersDeleteOwn),
        rulesFollowGroup = rulesFollowGroup,
        rulesRev = rulesRev,
        projectType = projectType,
        projectBudgetMinor = projectBudgetMinor,
        projectBudgetCurrency = projectBudgetCurrency,
        projectLinks = ProjectLinkCodec.decode(projectLinks),
        travellers = travellers,
        stayDraftJson = stayDraftJSON,
        purpose = purpose,
        createdAt = createdAt,
        updatedAt = updatedAt,
        isSharedRemotely = isSharedRemotely,
        sharedAccountScope = accountScope.takeUnless { it == ClearListEntity.PERSONAL_SCOPE },
        backupAccountScope = backupAccountScope,
        shareRole = ShareRole.fromRaw(shareRole),
        shareOwnerId = shareOwnerId,
        budget = budget,
        archiveReason = archiveReason,
        completedAt = completedAt,
        recurrence = RecurrenceFrequency.fromValue(recurrenceFrequency),
        recurrenceWeekday = recurrenceWeekday,
        recurrenceDay = recurrenceDay,
        recurrenceHour = recurrenceHour,
        recurrenceMinute = recurrenceMinute,
        lastResetAt = lastResetAt,
        reminderEnabled = reminderEnabled,
        reminderHour = reminderHour,
        reminderMinute = reminderMinute,
        reminderWeekday = reminderWeekday,
        reminderDate = reminderDate,
    )

/** The stored place, raw: null unless its name and both coordinates are set (iOS `ClearList.place`, ModelsPlace.swift:70-74). */
private fun ClearListEntity.storedPlace(): Place? {
    val name = placeName ?: return null
    val latitude = placeLatitude ?: return null
    val longitude = placeLongitude ?: return null
    return Place(name, placeAddress, latitude, longitude, placeMapsId, placeTimeZoneId)
}

/** The row for this list; its key scope is [ClearList.sharedAccountScope], or personal without one. */
public fun ClearList.toEntity(): ClearListEntity =
    ClearListEntity(
        id = id,
        accountScope = storageScope,
        name = name,
        emoji = emoji,
        listType = listType.raw,
        accentColorHex = accentColorHex,
        isPinned = isPinned,
        isArchived = isArchived,
        isPermanent = isPermanent,
        isTemplate = isTemplate,
        eventDate = eventDate,
        eventPlace = eventPlace,
        eventEndDate = eventEndDate,
        placeName = place?.name,
        placeAddress = place?.address,
        placeLatitude = place?.latitude,
        placeLongitude = place?.longitude,
        placeMapsId = place?.appleMapsId,
        placeTimeZoneId = place?.timeZoneId,
        layout = layout,
        parentListId = parentListId,
        rootListId = rootListId,
        sortOrderInParent = sortOrderInParent,
        groupId = groupId,
        folderId = folderId,
        ruleMembersAdd = rules.membersAdd,
        ruleMembersTick = rules.membersTick,
        ruleTickApproval = rules.tickApproval,
        ruleMembersClear = rules.membersClear,
        ruleMembersDeleteOwn = rules.membersDeleteOwn,
        rulesFollowGroup = rulesFollowGroup,
        rulesRev = rulesRev,
        projectType = projectType,
        projectBudgetMinor = projectBudgetMinor,
        projectBudgetCurrency = projectBudgetCurrency,
        projectLinks = ProjectLinkCodec.encode(projectLinks),
        travellers = travellers,
        stayDraftJSON = stayDraftJson,
        purpose = purpose,
        createdAt = createdAt,
        updatedAt = updatedAt,
        isSharedRemotely = isSharedRemotely,
        backupAccountScope = backupAccountScope,
        shareRole = shareRole?.raw,
        shareOwnerId = shareOwnerId,
        budget = budget,
        archiveReason = archiveReason,
        completedAt = completedAt,
        recurrenceFrequency = recurrence.value,
        recurrenceWeekday = recurrenceWeekday,
        recurrenceDay = recurrenceDay,
        recurrenceHour = recurrenceHour,
        recurrenceMinute = recurrenceMinute,
        lastResetAt = lastResetAt,
        reminderEnabled = reminderEnabled,
        reminderHour = reminderHour,
        reminderMinute = reminderMinute,
        reminderWeekday = reminderWeekday,
        reminderDate = reminderDate,
    )

/** The scope this list is stored under: its account for a shared copy, [ClearListEntity.PERSONAL_SCOPE] otherwise. */
public val ClearList.storageScope: String get() = sharedAccountScope ?: ClearListEntity.PERSONAL_SCOPE

/** An unknown aisle reads as Other, as an unknown list type reads as General. */
public fun ListItemEntity.toDomain(): ListItem =
    ListItem(
        id = id,
        name = name,
        emoji = emoji,
        quantity = quantity,
        unit = unit,
        category = AisleCategory.fromRaw(category) ?: AisleCategory.OTHER,
        isChecked = isChecked,
        checkedBy = checkedBy,
        checkedAt = checkedAt,
        crossedOutAt = crossedOutAt,
        crossedOutBy = crossedOutBy,
        notes = notes,
        estimatedPrice = estimatedPrice,
        isRecurring = isRecurring,
        recurringInterval = RecurringInterval.fromRaw(recurringInterval),
        recipeSource = recipeSource,
        addedBy = addedBy,
        assignedTo = assignedTo,
        assignedToUserId = assignedToUserID,
        dueDate = dueDate,
        link = link,
        // A part, or a value out of bounds, reads as no starting price (M9e §2.3).
        linkPrice = LinkPriceBaseline.bounded(linkPriceMinor, linkPriceCurrency, linkPriceAt, linkPriceKey),
        mealJson = mealJSON,
        mealShoppingJson = mealShoppingJSON,
        cancelByText = cancelByText,
        factsJson = factsJSON,
        bookingSaidJson = bookingSaidJSON,
        sameItemId = sameItemID,
        startAt = startAt,
        endAt = endAt,
        durationMinutes = durationMinutes,
        dayDate = dayDate,
        place = storedPlace(),
        bookingRef = bookingRef,
        costMinor = costMinor,
        currency = currency,
        travelModeToNext = travelModeToNext,
        sortOrder = sortOrder,
        addedByUserId = addedByUserId,
        checkedByUserId = checkedByUserId,
        tickPendingBy = tickPendingBy,
        tickPendingAt = tickPendingAt,
        tickPendingName = tickPendingName,
        createdAt = createdAt,
        extensionToggleSequences = ToggleSequencesJson.decode(extensionToggleSequencesJSON),
    )

/** The plan's stored place, raw: null unless its name and both coordinates are set (iOS `ListItem.place`, ModelsTrip.swift:69-73). */
private fun ListItemEntity.storedPlace(): Place? {
    val name = placeName ?: return null
    val latitude = placeLatitude ?: return null
    val longitude = placeLongitude ?: return null
    return Place(name, placeAddress, latitude, longitude, placeMapsId, placeTimeZoneId)
}

/** The row for this item on [listId], stored under its list's [accountScope]. */
public fun ListItem.toEntity(
    listId: UUID,
    accountScope: String,
): ListItemEntity {
    // All four or none (M9e §2.3).
    val price = linkPrice?.let { LinkPriceBaseline.bounded(it.amountMinor, it.currency, it.at, it.key) }
    return ListItemEntity(
        id = id,
        accountScope = accountScope,
        listId = listId,
        name = name,
        emoji = emoji,
        quantity = quantity,
        unit = unit,
        category = category.raw,
        isChecked = isChecked,
        checkedBy = checkedBy,
        checkedAt = checkedAt,
        crossedOutAt = crossedOutAt,
        crossedOutBy = crossedOutBy,
        notes = notes,
        estimatedPrice = estimatedPrice,
        isRecurring = isRecurring,
        recurringInterval = recurringInterval?.raw,
        recipeSource = recipeSource,
        addedBy = addedBy,
        assignedTo = assignedTo,
        assignedToUserID = assignedToUserId,
        dueDate = dueDate,
        link = link,
        linkPriceMinor = price?.amountMinor,
        linkPriceCurrency = price?.currency,
        linkPriceAt = price?.at,
        linkPriceKey = price?.key,
        mealJSON = mealJson,
        mealShoppingJSON = mealShoppingJson,
        cancelByText = cancelByText,
        factsJSON = factsJson,
        bookingSaidJSON = bookingSaidJson,
        sameItemID = sameItemId,
        startAt = startAt,
        endAt = endAt,
        durationMinutes = durationMinutes,
        dayDate = dayDate,
        placeName = place?.name,
        placeAddress = place?.address,
        placeLatitude = place?.latitude,
        placeLongitude = place?.longitude,
        placeMapsId = place?.appleMapsId,
        placeTimeZoneId = place?.timeZoneId,
        bookingRef = bookingRef,
        costMinor = costMinor,
        currency = currency,
        travelModeToNext = travelModeToNext,
        sortOrder = sortOrder,
        addedByUserId = addedByUserId,
        checkedByUserId = checkedByUserId,
        tickPendingBy = tickPendingBy,
        tickPendingAt = tickPendingAt,
        tickPendingName = tickPendingName,
        createdAt = createdAt,
        extensionToggleSequencesJSON = ToggleSequencesJson.encode(extensionToggleSequences),
    )
}

/** iOS `extensionToggleSequencesJSON`: a JSON object of source → sequence, absent until a watch toggles the item. */
internal object ToggleSequencesJson {
    fun encode(sequences: Map<String, Long>): String? =
        if (sequences.isEmpty()) {
            null
        } else {
            buildJsonObject { sequences.forEach { (source, sequence) -> put(source, sequence) } }.toString()
        }

    /** Unreadable text counts as no toggles yet. */
    fun decode(json: String?): Map<String, Long> =
        json?.let { text ->
            runCatching { Json.parseToJsonElement(text).jsonObject.mapValues { it.value.jsonPrimitive.long } }.getOrNull()
        } ?: emptyMap()
}
