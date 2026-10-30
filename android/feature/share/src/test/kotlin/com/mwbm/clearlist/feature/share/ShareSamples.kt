package com.mwbm.clearlist.feature.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.ShareImport
import com.mwbm.clearlist.core.featureslogic.ShareList
import com.mwbm.clearlist.core.featureslogic.SharedContent
import java.time.Instant
import java.time.ZoneId

/** The iOS references' shares (tools/ios_gallery_extensions.patch `ExtensionsGallery.shared`) over the gallery's lists. */
internal object ShareSamples {
    val NOW: Instant = Instant.parse("2026-10-30T09:41:00Z")
    val ZONE: ZoneId = ZoneId.of("Europe/London")

    /** The style gallery's open lists in Home's order (UtilitiesStyleGallery.swift), Groceries the grocery list. */
    val lists: List<ShareList> =
        listOf(
            ShareList("0a1b2c3d-0000-4000-8000-000000000001", "Groceries", "guest"),
            ShareList("0a1b2c3d-0000-4000-8000-000000000002", "Generic packing", "guest"),
            ShareList("0a1b2c3d-0000-4000-8000-000000000003", "Things to do with the LOML", "guest"),
            ShareList("0a1b2c3d-0000-4000-8000-000000000004", "Example", "guest"),
        )

    val items: SharedContent = SharedContent.ofText("Milk, Eggs, Sourdough\nBananas", null)

    val recipe: SharedContent =
        SharedContent.ofText("https://www.bbcgoodfood.com/recipes/chicken-tikka-masala", "Chicken tikka masala")

    val travel: SharedContent =
        SharedContent.ofText("Your flight to Barcelona is confirmed. Booking reference ABC123, departing London Gatwick (LGW).", null)

    fun state(
        content: SharedContent,
        lists: List<ShareList> = ShareSamples.lists,
    ): ShareState = ShareState(form = ShareImport.start(content, lists, lists.firstOrNull()?.id.orEmpty(), NOW, ZONE))
}

/** The sheet over a screen in the extension's look, its large detent 62 below the top as under iOS's status bar. */
@Composable
internal fun ShareFrame(
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    ClearlistTheme(ClearlistStyle.NATIVE, darkMode = dark) {
        Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
            CompositionLocalProvider(LocalSheetWindow provides inPlaceSheetWindow(62.dp)) { content() }
        }
    }
}
