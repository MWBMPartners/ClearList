package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.UUID

/**
 * The lists the style designs show (iOS `StyleGallery.seedIfNeeded`, UtilitiesStyleGallery.swift:30-95, debug builds
 * only): the same names, emoji, kinds, colours, items and ages, so a screen drawn from them can be compared with the
 * iOS gallery screenshots in docs/ios-reference. Home's screenshots draw them; debug builds can seed them on a device.
 */
public object StyleGallery {
    public const val LOVED_NAME: String = "Things to do with the LOML"
    public const val GROCERIES_NAME: String = "Groceries"

    /** The one item given an emoji (and the remembered mapping iOS saves for it). */
    public const val ENGAGED_ITEM: String = "Get engaged"
    public const val ENGAGED_EMOJI: String = "💍"

    /** The lists (Weekend away archived) and their items, by list id. */
    public data class Seed(
        val lists: List<ClearList>,
        val items: Map<UUID, List<ListItem>>,
    ) {
        public val groceries: ClearList get() = lists.first { it.name == GROCERIES_NAME }
    }

    private data class Row(
        val name: String,
        val emoji: String,
        val category: AisleCategory,
        val checked: Boolean,
    )

    /**
     * The design's lists as of [now]: each list last updated [minutes][Row] ago as iOS seeds it, its items added
     * one minute apart before that, the collected ones collected now. [ids] names each new list and item in turn.
     */
    public fun home(
        now: Instant,
        backupScope: String = ClearList.UNASSIGNED_SCOPE,
        ids: () -> UUID = UUID::randomUUID,
    ): Seed {
        val lists = mutableListOf<ClearList>()
        val items = mutableMapOf<UUID, List<ListItem>>()

        fun list(
            name: String,
            emoji: String,
            type: ListType,
            hex: String,
            pinned: Boolean,
            rows: List<Row>,
            minutesAgo: Long,
            archived: Boolean = false,
        ) {
            val list =
                ClearList(
                    id = ids(),
                    name = name,
                    listType = type,
                    emoji = emoji,
                    accentColorHex = hex,
                    isPinned = pinned,
                    isArchived = archived,
                    createdAt = now,
                    updatedAt = now.minusSeconds(minutesAgo * 60),
                    backupAccountScope = backupScope,
                )
            lists += list
            items[list.id] =
                rows.mapIndexed { index, row ->
                    // Items show no emoji unless one was chosen (here, just the ring).
                    ListItem(
                        id = ids(),
                        name = row.name,
                        emoji = if (row.name == ENGAGED_ITEM) row.emoji else "",
                        category = row.category,
                        sortOrder = index,
                        createdAt = now.minusSeconds((minutesAgo + (rows.size - index)) * 60),
                    ).let { if (row.checked) it.withChecked(true, by = null, at = now) else it }
                }
        }

        list(
            GROCERIES_NAME,
            "🛒",
            ListType.GROCERY,
            "#34C759",
            pinned = true,
            rows =
                listOf(
                    Row("Milk", "🥛", AisleCategory.DAIRY, false),
                    Row("Sourdough", "🍞", AisleCategory.BAKERY, true),
                    Row("Bananas", "🍌", AisleCategory.PRODUCE, true),
                    Row("Eggs", "🥚", AisleCategory.DAIRY, true),
                ),
            minutesAgo = 51,
        )
        list("Generic packing", "🧳", ListType.PACKING, "#FF9500", pinned = true, rows = emptyList(), minutesAgo = 60 * 24 * 7)
        list(
            LOVED_NAME,
            "❤️",
            ListType.TODO,
            "#FF2D55",
            pinned = false,
            rows =
                listOf(
                    Row("The play that goes wrong", "🎭", AisleCategory.OTHER, false),
                    Row("South African restaurant", "🍽️", AisleCategory.OTHER, false),
                    Row("Thailand", "🏝️", AisleCategory.OTHER, false),
                    Row("Titanique", "🚢", AisleCategory.OTHER, false),
                    Row(ENGAGED_ITEM, ENGAGED_EMOJI, AisleCategory.OTHER, false),
                    Row("Picnic in the park", "🧺", AisleCategory.OTHER, false),
                    Row("Wine tasting", "🍷", AisleCategory.OTHER, false),
                    Row("Cinema night", "🍿", AisleCategory.OTHER, false),
                ),
            minutesAgo = 47,
        )
        list(
            "Example",
            "💼",
            ListType.GENERAL,
            "#007AFF",
            pinned = false,
            rows =
                listOf(
                    Row("Book the hall", "📅", AisleCategory.OTHER, false),
                    Row("Order the cake", "🎂", AisleCategory.BAKERY, false),
                    Row("Send invites", "✉️", AisleCategory.OTHER, false),
                    Row("Balloons", "🎈", AisleCategory.OTHER, false),
                ),
            minutesAgo = 60 * 24 * 180,
        )
        list(
            "Weekend away",
            "🏕️",
            ListType.PACKING,
            "#5856D6",
            pinned = false,
            rows = listOf(Row("Tent", "⛺️", AisleCategory.OTHER, true)),
            minutesAgo = 60 * 24 * 30,
            archived = true,
        )
        return Seed(lists, items)
    }
}
