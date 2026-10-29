package com.mwbm.clearlist.feature.home

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ListDeleter
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistTab
import com.mwbm.clearlist.core.designsystem.component.StyleTabBar
import com.mwbm.clearlist.core.featureslogic.ArchiveContent
import com.mwbm.clearlist.core.featureslogic.HomeContent
import com.mwbm.clearlist.core.featureslogic.StyleGallery
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * The style gallery's lists (iOS `StyleGallery`), as Home shows them: the same lists, items and ages as the iOS
 * screenshots in docs/ios-reference/styles, which were taken a little after the gallery was seeded (their ages read
 * "1 hr ago" for lists seeded 47 and 51 minutes before): here, a quarter of an hour after, at 14:00 in London.
 */
internal object HomeSamples {
    val seededAt: Instant = Instant.parse("2026-10-28T13:45:00Z")
    val now: Instant = Instant.parse("2026-10-28T14:00:00Z")

    private var next = 0

    private fun ids(): () -> UUID {
        next = 0
        return { UUID.fromString("00000000-0000-4000-8000-%012d".format(++next)) }
    }

    fun seed(): StyleGallery.Seed = StyleGallery.home(seededAt, ids = ids())

    /** Home over the gallery, searched for [query], with [hidden] lists waiting out a delete. */
    fun state(
        query: String = "",
        seed: StyleGallery.Seed = seed(),
        hidden: Set<UUID> = emptySet(),
        pending: ListDeleter.Pending? = null,
        cards: HomeCards = HomeCards(),
        templates: List<ClearList> = emptyList(),
        scope: String = ClearList.GUEST_SCOPE,
    ): HomeState {
        val active = seed.lists.filter { !it.isArchived }
        val archived = seed.lists.filter { it.isArchived }
        val items = (seed.lists + templates).associate { it.key to seed.items[it.id].orEmpty() }
        val content = HomeContent.of(active, templates, archived, items, scope, hidden, query, null, null, Locale.UK)
        return HomeState(
            true,
            content,
            query,
            pending,
            deleteError = null,
            cards = cards,
            now = now,
            archive = ArchiveContent.of(archived, items, scope, hidden),
        )
    }

    /** A template beside the gallery's lists: "Weekly basics" (grocery, green) with two items. */
    fun withTemplate(): Pair<StyleGallery.Seed, ClearList> {
        val seed = seed()
        val template =
            ClearList(
                id = UUID.fromString("00000000-0000-4000-8000-000000000900"),
                name = "Weekly basics",
                listType = ListType.GROCERY,
                emoji = "🛒",
                accentColorHex = "#34C759",
                isTemplate = true,
                createdAt = seededAt,
                updatedAt = seededAt,
            )
        val items =
            listOf("Milk", "Bread").mapIndexed { index, name ->
                ListItem(
                    id = UUID.fromString("00000000-0000-4000-8000-00000000091$index"),
                    name = name,
                    sortOrder = index,
                    createdAt = seededAt,
                )
            }
        return seed.copy(items = seed.items + (template.id to items)) to template
    }

    /**
     * The gallery with its Example list given out (tools/ios_gallery_assign.patch): "Book the hall" yours, "Order the
     * cake" Sam's, "Send invites" Jo's and collected. Home counts the one that's yours.
     */
    fun assigned(): StyleGallery.Seed {
        val seed = seed()
        val example = seed.lists.single { it.name == "Example" }
        val items =
            seed.items[example.id].orEmpty().map {
                when (it.name) {
                    "Book the hall" -> it.copy(assignedTo = "You")
                    "Order the cake" -> it.copy(assignedTo = "Sam")
                    "Send invites" -> it.copy(assignedTo = "Jo", isChecked = true, checkedAt = seededAt)
                    else -> it
                }
            }
        return seed.copy(items = seed.items + (example.id to items))
    }

    val empty: HomeState
        get() = HomeState(true, HomeContent.EMPTY, "", null, null, now = now)
}

/**
 * The whole Lists screen as the app draws it: Home, with the style's tab bar (Native's is the shell's Material bar).
 * With [iPhoneSafeArea], 62 dp at the top and 34 dp at the foot stand in for the iPhone 17 Pro's status bar and home
 * indicator, so rows line up with the iOS screenshots (Robolectric draws no system bars).
 */
@Composable
internal fun HomeFrame(
    state: HomeState,
    actions: HomeActions = HomeActions(),
    iPhoneSafeArea: Boolean = true,
    archiveShown: Boolean = false,
    onArchiveClosed: () -> Unit = {},
) {
    val canvas = ClearlistTheme.colors.canvas
    Column(Modifier.fillMaxSize().background(canvas)) {
        if (iPhoneSafeArea) Spacer(Modifier.height(62.dp))
        HomeScreen(
            state,
            actions,
            tabBar = { hasLists ->
                StyleTabBar(
                    ClearlistTab.LISTS,
                    onSelect = {},
                    onNewList =
                        {}.takeIf {
                            hasLists &&
                                ClearlistTheme.metrics.home.newListInTabBar
                        },
                )
            },
            Modifier.weight(1f),
            archiveShown = archiveShown,
            onArchiveClosed = onArchiveClosed,
        )
        if (ClearlistTheme.metrics.usesSystemTabBar) StyleTabBar(ClearlistTab.LISTS, onSelect = {})
        if (iPhoneSafeArea) Spacer(Modifier.height(34.dp))
    }
}

/**
 * Shows [content] and makes sure its window has drawn it (the design system's `setContentForCapture`, M6b): Robolectric
 * sometimes leaves a Compose window that opens after another undrawn, so the view is invalidated and the main looper
 * idled before anything is captured.
 */
internal fun ComposeContentTestRule.setContentForCapture(content: @Composable () -> Unit) {
    var view: View? = null
    setContent {
        view = LocalView.current
        content()
    }
    runOnUiThread { view?.invalidate() }
    waitForIdle()
}
