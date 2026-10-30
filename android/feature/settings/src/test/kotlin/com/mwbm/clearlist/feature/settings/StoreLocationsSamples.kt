package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.LocalPromptWindow
import com.mwbm.clearlist.core.designsystem.component.PromptWindow
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.LocationProblem
import com.mwbm.clearlist.core.featureslogic.StoreLocations
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.StoreLocation
import java.time.Instant
import java.util.UUID

/**
 * tools/ios_gallery_stores.patch's stores: Tesco Extra (visited 2 h 30 min ago, linked to Groceries), Sainsbury's Local
 * (3 days 4 h ago, no list) and Corner Shop (never visited, linked to a list that's gone).
 */
internal object StoreLocationsSamples {
    val NOW: Instant = Instant.parse("2026-10-30T12:00:00Z")
    val GROCERIES: ClearList =
        ClearList(id = UUID.fromString("00000000-0000-0000-0000-0000000000a1"), name = "Groceries", listType = ListType.GROCERY)
    val GONE: UUID = UUID.fromString("00000000-0000-0000-0000-00000000c0de")
    val TESCO: StoreLocation =
        StoreLocation(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000b1"),
            name = "Tesco Extra",
            latitude = 51.5014,
            longitude = -0.1419,
            linkedListId = GROCERIES.id,
            createdAt = Instant.parse("2026-10-01T12:00:00Z"),
            lastVisitedAt = NOW.minusSeconds(2 * 3_600 + 30 * 60),
        )
    val SAINSBURYS: StoreLocation =
        StoreLocation(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000b2"),
            name = "Sainsbury's Local",
            latitude = 51.5079,
            longitude = -0.1281,
            createdAt = Instant.parse("2026-09-15T12:00:00Z"),
            lastVisitedAt = NOW.minusSeconds(3 * 86_400 + 4 * 3_600),
        )
    val CORNER_SHOP: StoreLocation =
        StoreLocation(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000b3"),
            name = "Corner Shop",
            latitude = 51.5155,
            longitude = -0.0922,
            linkedListId = GONE,
            createdAt = Instant.parse("2026-10-20T12:00:00Z"),
        )

    fun state(
        access: LocationAccess = LocationAccess.ALWAYS,
        stores: List<StoreLocation> = listOf(TESCO, SAINSBURYS, CORNER_SHOP),
        problem: LocationProblem? = null,
    ): StoreLocationsState =
        StoreLocationsState(
            rows = StoreLocations.rows(stores, listOf(GROCERIES)),
            loaded = true,
            access = access,
            problem = problem,
            now = NOW,
        )
}

/** Settings ▸ Store Locations pushed, showing [page], as tools/ios_gallery_stores.patch opens it. */
@Composable
internal fun StoreLocationsFrame(
    style: ClearlistStyle,
    dark: Boolean,
    page: @Composable (onBack: () -> Unit) -> Unit,
) {
    SettingsFrame(
        SettingsSamples.opened(style, dark),
        page = SettingsPage.STORE_LOCATIONS,
        subpages = SettingsSubpages(storeLocations = page),
    )
}

/** Prompts drawn in place over a dim, centred as a dialog window centres them (Robolectric can't settle a field in one). */
internal val CenteredPrompts: PromptWindow =
    PromptWindow { _, content ->
        // A dialog window keeps its platform width's margins on a phone: the emulator's alert is 78% of the screen.
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)).padding(horizontal = 45.dp),
            contentAlignment = Alignment.Center,
        ) { content() }
    }

/** [content] with prompts drawn by [window]. */
@Composable
internal fun WithPrompts(
    window: PromptWindow,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalPromptWindow provides window) { content() }
}
