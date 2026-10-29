package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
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

/** Shows [content] once its window has drawn it ([awaitWindowsDrawn]). */
internal fun ComposeContentTestRule.setContentForCapture(content: @Composable () -> Unit) {
    setContent(content)
    awaitWindowsDrawn()
}

/** Captures the screen to [path], with any menu's window over it, once every window shows what Compose has now. */
internal fun ComposeContentTestRule.captureScreen(path: String) {
    awaitWindowsDrawn()
    onRoot().captureRoboImage(path)
}

/**
 * Draws every window again and waits until it has committed a frame of what Compose has now. At API 37 Robolectric
 * draws windows for real, on HWUI's render thread, and a capture copies the frame a window last committed to its
 * surface. HWUI can leave a window's newest frame uncommitted until the window draws another, and then the capture
 * copies the one before, however long the test waits. Home's rows enter by animating layer properties on the test's
 * clock, which draws no window frame, so the capture's own frame was the first since the window opened; when it was
 * left uncommitted, Soft's "All lists" card came out as invisible as its entrance starts (M6b's undrawn windows fit
 * this too). So a frame that hasn't committed within a few milliseconds is followed by another, which commits it.
 */
internal fun ComposeContentTestRule.awaitWindowsDrawn() {
    val views = onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view }
    for (view in views) {
        var committed = false
        val deadline = System.nanoTime() + DRAWN_TIMEOUT_NANOS
        while (!committed) {
            check(System.nanoTime() < deadline) { "A window committed no frame within ${DRAWN_TIMEOUT_NANOS / 1_000_000} ms" }
            runOnUiThread {
                view.viewTreeObserver.registerFrameCommitCallback { committed = true }
                view.invalidate()
            }
            val next = System.nanoTime() + COMMIT_WAIT_NANOS
            while (!committed && System.nanoTime() < next) {
                waitForIdle()
                if (!committed) Thread.sleep(1)
            }
        }
    }
}

/** How long a frame gets to commit (it takes a millisecond or two) before the window draws another. */
private const val COMMIT_WAIT_NANOS = 20_000_000L
private const val DRAWN_TIMEOUT_NANOS = 5_000_000_000L
