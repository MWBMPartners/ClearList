package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import java.util.UUID

/**
 * The bill pick banners the user dismissed, by bill id (holiday plan M7 §5.2; iOS `BillBannerStore`,
 * ViewsBillsListView.swift:218-230), in [AppSetting.DISMISSED_BILL_BANNERS]: a list's screen hides the "pick what you had"
 * banner of a bill once it's dismissed. The newest few hundred are plenty: a banner only matters while its bill is open.
 */
public object BillBannerStore {
    /** iOS's `UserDefaults` key. */
    public const val KEY: String = "clearlist.dismissedBillBanners"

    /** At most this many ids are kept (iOS `suffix(300)`). */
    public const val LIMIT: Int = 300

    /** The dismissed bills, oldest dismissal first; anything that isn't an id is skipped (iOS `dismissed`/`ordered`, :207-213). */
    public fun dismissed(settings: AppSettings): Set<UUID> = decode(settings[AppSetting.DISMISSED_BILL_BANNERS])

    /** Remembers [id] as the newest dismissal (iOS `dismiss(_:)`, :216-220): the last [LIMIT] are kept. */
    public suspend fun dismiss(
        settings: AppSettings,
        id: UUID,
    ) {
        val ids = decode(settings[AppSetting.DISMISSED_BILL_BANNERS]).filter { it != id } + id
        settings.set(AppSetting.DISMISSED_BILL_BANNERS, encode(ids))
    }

    /**
     * Stores [ids]: the ones already remembered keep their order, new ones count as the newest dismissals, in id order (iOS
     * `save(_:)`, :224-228).
     */
    public suspend fun save(
        settings: AppSettings,
        ids: Set<UUID>,
    ) {
        val known = decode(settings[AppSetting.DISMISSED_BILL_BANNERS]).filter { it in ids }
        val fresh = (ids - known.toSet()).sortedBy { Ids.wire(it) }
        settings.set(AppSetting.DISMISSED_BILL_BANNERS, encode(known + fresh))
    }

    /** The ids in the order stored; anything that isn't an id is skipped. */
    public fun decode(text: String): Set<UUID> = text.split(',').mapNotNullTo(LinkedHashSet()) { Ids.parse(it.trim()) }

    /** The last [LIMIT] of [ids], in the order given (oldest first). */
    public fun encode(ids: Collection<UUID>): String = ids.map(Ids::wire).takeLast(LIMIT).joinToString(",")
}
