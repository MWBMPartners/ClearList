package com.mwbm.clearlist.feature.settings

import androidx.compose.runtime.Composable
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.model.HouseholdMember
import java.time.Instant
import java.util.UUID

/** tools/ios_gallery_household.patch's household: You (1 Mar 2026), Sam (👦 Coral, 14 Jun) and Jo (👩 Indigo, 2 Sep). */
internal object HouseholdSamples {
    val YOU: HouseholdMember =
        HouseholdMember(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000e1"),
            name = "You",
            isCurrentUser = true,
            createdAt = Instant.parse("2026-03-01T12:00:00Z"),
        )
    val SAM: HouseholdMember =
        HouseholdMember(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000e2"),
            name = "Sam",
            emoji = "👦",
            colorHex = "#FF6B6B",
            createdAt = Instant.parse("2026-06-14T12:00:00Z"),
        )
    val JO: HouseholdMember =
        HouseholdMember(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000e3"),
            name = "Jo",
            emoji = "👩",
            colorHex = "#5856D6",
            createdAt = Instant.parse("2026-09-02T12:00:00Z"),
        )

    val STATE: HouseholdState = HouseholdState(listOf(YOU, SAM, JO), loaded = true)
    val ONLY_YOU: HouseholdState = HouseholdState(listOf(YOU), loaded = true)
    val EMPTY: HouseholdState = HouseholdState(loaded = true)
}

/** Settings ▸ Household pushed, showing [page] (a [HouseholdPage] of the test's), as tools/ios_gallery_household.patch opens it. */
@Composable
internal fun HouseholdFrame(
    style: ClearlistStyle,
    dark: Boolean,
    page: @Composable (onBack: () -> Unit) -> Unit,
) {
    SettingsFrame(SettingsSamples.opened(style, dark), page = SettingsPage.HOUSEHOLD, subpages = SettingsSubpages(household = page))
}
