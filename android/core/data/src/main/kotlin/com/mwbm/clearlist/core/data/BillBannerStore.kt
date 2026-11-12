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

    /** The dismissed bills; anything that isn't an id is skipped. */
    public fun dismissed(settings: AppSettings): Set<UUID> = decode(settings[AppSetting.DISMISSED_BILL_BANNERS])

    /** Saves [ids]: the last [LIMIT] in id order, as iOS keeps them. */
    public suspend fun save(
        settings: AppSettings,
        ids: Set<UUID>,
    ) {
        settings.set(AppSetting.DISMISSED_BILL_BANNERS, encode(ids))
    }

    public fun decode(text: String): Set<UUID> = text.split(',').mapNotNullTo(LinkedHashSet()) { Ids.parse(it.trim()) }

    public fun encode(ids: Set<UUID>): String =
        ids
            .map(Ids::wire)
            .sorted()
            .takeLast(LIMIT)
            .joinToString(",")
}
