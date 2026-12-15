package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.ShakeSuggest
import com.mwbm.clearlist.core.featureslogic.ShareOutStrategy
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.UUID

/**
 * A list's screen in each style, light and dark, with the iOS style gallery's data, for review beside the iOS
 * captures in docs/ios-reference/components (`list-…`, `grocery-…`, `more-…`, with tools/ios_gallery_members.patch
 * `viewer-…`, `revoked-…` and `muted-…`, with tools/ios_gallery_assign.patch `assign-…` and `assign-filter-…`, and
 * with tools/ios_gallery_shareout.patch `shareout-…`, `shareout-evenly-…`, `shareout-one-…`, `taketurns-…`,
 * `chores-done-…` and `chores-done-sam-…`):
 * src/test/screenshots/<screen>/<style>-<mode>.png. `check` compares them pixel for pixel. More aisles has no iOS capture (the gallery doesn't seed it).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ListDetailScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        screen: String,
        state: ListDetailState,
        panel: AddPanelState = Gallery.panel(checkNotNull(state.content).list, checkNotNull(state.content).items),
        sheet: AddSheet? = null,
        shareOut: ShareOutChoices? = null,
    ) = compose.captureListScreen(screen, style, dark, state, panel = panel, sheet = sheet, shareOut = shareOut)

    /** iOS `list-<style>-<mode>.png`: "Things to do with the LOML", with the chores chips. */
    @Test
    fun list() = capture("list", Gallery.state(Gallery.loml, Gallery.lomlItems))

    /**
     * iOS `hint-list-<style>-<mode>.png` (tools/ios_gallery_ai.patch, beside docs/ios-reference/components): a grocery
     * list with AI & Automation on, its AI hint under the header (Android's words name Google Assistant). The hint shows
     * only on a grocery list the user can add to (its phrase adds to the grocery list), so not on the LOML list iOS's
     * reference was taken on before.
     */
    @Test
    fun aiHint() {
        val state = Gallery.state(Gallery.groceries, Gallery.groceryItems)
        val list = checkNotNull(state.content)
        compose.captureListScreen("hint-list", style, dark, state, panel = Gallery.panel(list.list, list.items), aiHint = true)
    }

    /** iOS `grocery-<style>-<mode>.png`: Groceries with Milk to get and three collected, and October's chips. */
    @Test
    fun grocery() = capture("grocery", Gallery.state(Gallery.groceries, Gallery.groceryItems))

    /** A bigger shop: five aisles in the default store order, amounts, two collected. */
    @Test
    fun groceryAisles() = capture("grocery-aisles", Gallery.state(Gallery.groceries, Gallery.bigShopItems))

    /** iOS `more-<style>-<mode>.png`: Groceries' Quick Add More sheet, large, over the list. */
    @Test
    fun more() = capture("more", Gallery.state(Gallery.groceries, Gallery.groceryItems), sheet = AddSheet.More)

    /**
     * iOS `viewer-<style>-<mode>.png` (tools/ios_gallery_members.patch): the LOML list as the view-only copy Aleesha
     * shared, her in the header and shopping it now, who added each item, and the viewer footer.
     */
    @Test
    fun viewer() =
        capture(
            "viewer",
            Gallery.state(Gallery.viewerCopy, Gallery.sharedLomlItems, members = Gallery.viewerMembers, shoppers = listOf("Aleesha")),
        )

    /** iOS `revoked-<style>-<mode>.png`: the same copy once access ended: read-only, nobody named, Manage still there. */
    @Test
    fun revoked() = capture("revoked", Gallery.state(Gallery.revokedCopy, Gallery.sharedLomlItems))

    /** iOS `muted-<style>-<mode>.png`: an editor's copy of Aleesha's list just after Mute Alerts, its toast above the add bar. */
    @Test
    fun muted() =
        capture(
            "muted",
            Gallery
                .state(Gallery.editorCopy, Gallery.sharedLomlItems, members = Gallery.editorMembers)
                .copy(toast = ListToast(ListToast.Kind.ALERTS_MUTED)),
        )

    /**
     * iOS `assign-<style>-<mode>.png` (tools/ios_gallery_assign.patch): the Example list given out in a household of
     * Sam and Jo: the people filter bar, each row's person button (an empty one on Balloons), "Yours" and the names.
     */
    @Test
    fun assign() = capture("assign", Gallery.state(Gallery.example, Gallery.exampleItems, household = Gallery.household))

    /** iOS `assign-filter-<style>-<mode>.png`: the same list showing only Sam's items, his chip chosen. */
    @Test
    fun assignFilter() =
        capture(
            "assign-filter",
            Gallery.state(Gallery.example, Gallery.exampleItems, household = Gallery.household, filter = PersonFilter.Person("n:sam")),
        )

    /**
     * iOS `shareout-<style>-<mode>.png` (tools/ios_gallery_shareout.patch): More ▸ Share Out Items… on the same list,
     * as it opens: everyone helping, By Category, what people have kept, so only Balloons goes, to Jo.
     */
    @Test
    fun shareOut() =
        capture(
            "shareout",
            Gallery.state(Gallery.example, Gallery.exampleItems, household = Gallery.household),
            shareOut = ShareOutChoices(),
        )

    /** iOS `shareout-evenly-<style>-<mode>.png`: dealt out Evenly, nobody's items kept: one each. */
    @Test
    fun shareOutEvenly() =
        capture(
            "shareout-evenly",
            Gallery.state(Gallery.example, Gallery.exampleItems, household = Gallery.household),
            shareOut = ShareOutChoices(strategy = ShareOutStrategy.EVENLY, keepsClaims = false),
        )

    /** iOS `shareout-one-<style>-<mode>.png`: Sam and Jo left out: "Choose at least two people." and the button off. */
    @Test
    fun shareOutOne() =
        capture(
            "shareout-one",
            Gallery.state(Gallery.example, Gallery.exampleItems, household = Gallery.household),
            shareOut = ShareOutChoices(deselected = setOf("n:sam", "n:jo")),
        )

    /** iOS `taketurns-<style>-<mode>.png`: the list just after More ▸ Take Turns, its toast above the add bar. */
    @Test
    fun takeTurns() =
        capture(
            "taketurns",
            Gallery
                .state(Gallery.example, Gallery.exampleTakenTurns, household = Gallery.household)
                .copy(toast = ListToast(ListToast.Kind.TOOK_TURNS)),
        )

    /**
     * iOS `chores-done-<style>-<mode>.png` (tools/ios_gallery_shareout.patch): the list as a to-do list just after
     * "Book the hall" was ticked, the user's last job: "🌟 You finished all your jobs!" above the add bar.
     */
    @Test
    fun choresDone() =
        capture(
            "chores-done",
            Gallery
                .state(Gallery.exampleChores, Gallery.exampleTicked("Book the hall"), household = Gallery.household)
                .copy(toast = ListToast(ListToast.Kind.CHORES_DONE_MINE)),
        )

    /** iOS `chores-done-sam-<style>-<mode>.png`: "Order the cake" ticked instead: "🌟 Sam finished every job!". */
    @Test
    fun choresDoneSam() =
        capture(
            "chores-done-sam",
            Gallery
                .state(Gallery.exampleChores, Gallery.exampleTicked("Order the cake"), household = Gallery.household)
                .copy(toast = ListToast(ListToast.Kind.CHORES_DONE, personName = "Sam")),
        )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * iOS `due-<style>-<mode>.png` (tools/ios_gallery_due.patch), in each style, light and dark: the LOML list with due
 * dates, "Due tomorrow, 09:00", "Overdue · today, 08:00" in red, a note, and "Due today, 19:30 · 💬 Front row". In
 * British English, as the iOS captures are, so the times are on a 24-hour clock.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS")
class ListDetailDueScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun due() {
        val state = Gallery.state(Gallery.loml, Gallery.dueLomlItems)
        compose.captureListScreen("due", style, dark, state, panel = Gallery.panel(Gallery.loml, Gallery.dueLomlItems))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * Rows with a link chip (holiday plan M1; iOS `LinkChip`, ViewsComponentsItemRow.swift:246-293), in each style, light and
 * dark: a chip with a cached favicon, one with the link glyph, a long host cut in the middle, and a collected item's
 * dimmed one. The iOS gallery doesn't seed links, so there is no iOS capture of it.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS")
class ListDetailLinkScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    /** A 16 px orange square standing in for a site's favicon, as the server would send it. */
    private fun favicon(): LinkPreview.Icon {
        val bitmap = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xFFE8710A.toInt())
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        return LinkPreview.Icon(
            "image/png",
            java.util.Base64
                .getEncoder()
                .encodeToString(out.toByteArray()),
        )
    }

    @Test
    fun link() {
        val kettle = "https://www.johnlewis.com/kettle/p1"
        val long = "https://a-very-long-shop-name.example.co.uk/p/2"
        val items =
            Gallery.lomlItems.mapIndexed { index, item ->
                when (index) {
                    0 -> item.copy(link = kettle)
                    1 -> item.copy(link = long)
                    2 -> item.copy(link = "https://example.com/thailand", quantity = 2.0)
                    3 -> item.copy(link = "https://example.org/titanique", isChecked = true)
                    else -> item
                }
            }
        val icon = favicon()
        // The chip decodes its icon on Dispatchers.Default and draws it once that is done, which the capture doesn't wait for. So the icon is
        // decoded first, at the size the chip asks for (14 dp), and the chip finds it in LinkIcons' cache when it is first drawn.
        val chipPx =
            (
                14 *
                    org.robolectric.RuntimeEnvironment
                        .getApplication()
                        .resources.displayMetrics.density
            ).toInt()
        com.mwbm.clearlist.core.designsystem.component.LinkIcons
            .load(icon.base64, chipPx) { icon.bytes() }
        val state = Gallery.state(Gallery.loml, items).copy(linkPreviews = mapOf(kettle to LinkPreview(title = "Kettle", icon = icon)))
        compose.captureListScreen("link", style, dark, state, panel = Gallery.panel(Gallery.loml, items))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * The event (tools/ios_gallery_event.patch), in each style, light and dark, beside iOS's `event-…` (the Event sheet
 * on the LOML list with no event yet, docs/ios-reference/components/event-*), `event-card-…` (its card),
 * `event-details-…` (the sheet on it), `event-shared-…` (the card on a shared copy, with who's coming) and
 * `event-rsvp-…` (that copy's sheet at the large detent, with Who's Coming). In British English, as the iOS captures
 * are. The countdown counts from the gallery's time, not the capture's, so its numbers differ.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS")
class ListDetailEventScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        screen: String,
        state: ListDetailState,
        eventSheet: SheetDetent? = null,
    ) = compose.captureListScreen(
        screen,
        style,
        dark,
        state,
        panel = Gallery.panel(checkNotNull(state.content).list, checkNotNull(state.content).items),
        eventSheet = eventSheet,
    )

    private val shared: ListDetailState
        get() =
            Gallery
                .state(Gallery.eventShared, Gallery.sharedLomlItems, members = Gallery.eventMembers)
                .copy(eventReplies = Gallery.eventReplies)

    /** iOS `event-<style>-<mode>.png`: More ▸ Add Event Details on the LOML list: the switch off, no place yet. */
    @Test
    fun event() = capture("event", Gallery.state(Gallery.loml, Gallery.lomlItems), eventSheet = SheetDetent.Medium)

    /** iOS `event-card-<style>-<mode>.png`: the list with its card: the countdown, "Sun 1 Nov at 19:00", the place. */
    @Test
    fun eventCard() = capture("event-card", Gallery.state(Gallery.eventLoml, Gallery.lomlItems))

    /** iOS `event-details-<style>-<mode>.png`: the card's tap: Starts, the place, Open in Maps and Remove Event Details. */
    @Test
    fun eventDetails() = capture("event-details", Gallery.state(Gallery.eventLoml, Gallery.lomlItems), eventSheet = SheetDetent.Medium)

    /** iOS `event-shared-<style>-<mode>.png`: Aleesha's shared copy, its card saying "2 going · 1 maybe". */
    @Test
    fun eventShared() = capture("event-shared", shared)

    /** iOS `event-rsvp-<style>-<mode>.png`: its sheet at the large detent: Who's Coming, your reply Going. */
    @Test
    fun eventRsvp() = capture("event-rsvp", shared, eventSheet = SheetDetent.Large)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * The screen's other states in each style, light: the Collected group open, a budget, the sort menu, edit mode, an
 * empty list, and the add panel typing, with frequently bought together, an item's Undo and Bulk Add. The iOS gallery
 * doesn't seed these, so there is no iOS capture of them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ListDetailStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        screen: String,
        state: ListDetailState,
        sortMenu: Boolean = false,
        panel: AddPanelState = Gallery.panel(checkNotNull(state.content).list, checkNotNull(state.content).items),
        text: String = "",
        sheet: AddSheet? = null,
    ) = compose.captureListScreen(screen, style, dark = false, state, sortMenu, panel, text, sheet)

    /** The Collected group open, most recently collected first, with Clear. */
    @Test
    fun collected() = capture("collected", Gallery.state(Gallery.groceries, Gallery.groceryItems, expanded = true))

    /** The budget banner: £33.40 of £40, past 80%. */
    @Test
    fun budget() = capture("budget", Gallery.state(Gallery.groceries.copy(budget = 40.0), Gallery.pricedItems))

    /** More ▸ Sort By, open. */
    @Test
    fun sortMenu() = capture("sort-menu", Gallery.state(Gallery.loml, Gallery.lomlItems), sortMenu = true)

    /** Edit mode: each aisle's rows with their grips. */
    @Test
    fun reorder() = capture("reorder", Gallery.state(Gallery.groceries, Gallery.bigShopItems, reordering = true))

    /** An empty list. */
    @Test
    fun empty() = capture("empty", Gallery.state(Gallery.loml, emptyList()))

    /** "Bana" typed, focused: autocomplete, "You usually buy 6 — tap to use" and "From receipts:"; no chips. */
    @Test
    fun autocomplete() =
        capture("autocomplete", Gallery.state(Gallery.groceries, Gallery.groceryItems), panel = Gallery.typingPanel(), text = "Bana")

    /** Just after Pasta was added: "Often with Pasta:" above the add bar. */
    @Test
    fun boughtTogether() =
        capture("bought-together", Gallery.state(Gallery.groceries, Gallery.groceryItems), panel = Gallery.boughtTogetherPanel())

    /** Milk swiped away: gone from the list, with "Deleted “Milk” · Undo" above the add bar. */
    @Test
    fun undo() =
        capture(
            "undo",
            Gallery.state(Gallery.groceries, Gallery.groceryItems.drop(1), pendingDelete = Gallery.groceryItems.first()),
        )

    /**
     * Just after a link was added (F1; iOS capture `link-toast`): the new item, named after the link's site (signed out, as the iOS
     * capture is, no page title) with its link chip, and "Named from the link" with Rename above the add bar.
     */
    @Test
    fun linkToast() {
        val added =
            Gallery.groceryItems.first().copy(
                id = UUID.fromString("00000000-0000-4000-8000-000000000060"),
                name = "example.com",
                category = com.mwbm.clearlist.core.model.AisleCategory.OTHER,
                link = "https://www.example.com/kettle",
                sortOrder = Gallery.groceryItems.size,
                createdAt = Gallery.NOW,
            )
        capture("link-toast", Gallery.state(Gallery.groceries, Gallery.groceryItems + added).copy(linkToastItem = added))
    }

    /** A pasted list in Bulk Add, one item left out. */
    @Test
    fun bulkAdd() =
        capture(
            "bulk-add",
            Gallery.state(Gallery.groceries, Gallery.groceryItems),
            sheet = AddSheet.Bulk(Gallery.pasted, chosen = listOf(true, true, false, true)),
        )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf<Any>(it) }
    }
}

/**
 * Voice input on Groceries (tools/ios_gallery_voice.patch), in each style, light and dark, beside iOS's `voice-…` (the
 * mic recording, "Milk, eggs and bread" heard so far), `voice-added-…` ("Added 3 items" above the add bar),
 * `voice-tip-…` (the first opens' tip under it) and `voice-denied-…` ("Microphone Access Required").
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ListDetailVoiceScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val state = Gallery.state(Gallery.groceries, Gallery.groceryItems)
    private val panel = Gallery.panel(Gallery.groceries, Gallery.groceryItems)

    /** iOS `voice-<style>-<mode>.png`: recording, the mic red, at the top of its pulse (1.2×), the words so far in the bar. */
    @Test
    fun voice() =
        compose.captureListScreen(
            "voice",
            style,
            dark,
            state,
            panel = panel.copy(isRecording = true, transcript = "Milk, eggs and bread"),
            clockedMillis = 600,
        )

    /** iOS `voice-added-<style>-<mode>.png`: "Added 3 items" above the add bar. */
    @Test
    fun voiceAdded() = compose.captureListScreen("voice-added", style, dark, state, panel = panel.copy(voiceAdded = VoiceAdded(3)))

    /** iOS `voice-tip-<style>-<mode>.png`: "Tip: Tap [mic] to add multiple items at once" under the add bar. */
    @Test
    fun voiceTip() = compose.captureListScreen("voice-tip", style, dark, state, panel = panel.copy(showsMicTip = true))

    /** iOS `voice-denied-<style>-<mode>.png`: "Microphone Access Required" over the list. */
    @Test
    fun voiceDenied() = compose.captureListScreen("voice-denied", style, dark, state, panel = panel, micAlert = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * Shake to suggest on Groceries (tools/ios_gallery_shake.patch), in each style, light and dark, beside iOS's `shake-…`
 * ("Forgotten something?" from purchase history: coffee bought five times this week, yoghurt four, pasta three, apples
 * two), `shake-common-…` (no history: the commonly forgotten not on the list) and `shake-added-…` (the first two added:
 * "Done · 2 added").
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ListDetailShakeScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val state = Gallery.state(Gallery.groceries, Gallery.groceryItems)
    private val panel = Gallery.panel(Gallery.groceries, Gallery.groceryItems)

    private fun sheet(history: Boolean) =
        checkNotNull(
            ShakeSuggest.sheet(
                Gallery.groceryItems.map { it.name },
                if (history) Gallery.shakeHistory else emptyList(),
                emptyMap(),
                Gallery.NOW,
                Gallery.ZONE,
            ),
        )

    private fun capture(
        screen: String,
        sheet: ShakeSuggest.Sheet,
    ) = compose.captureListScreen(screen, style, dark, state, panel = panel, shakeSheet = sheet)

    /** iOS `shake-<style>-<mode>.png`: Coffee, Yoghurt, Pasta and Apples, "Based on your past purchases". */
    @Test
    fun shake() = capture("shake", sheet(history = true))

    /** iOS `shake-common-<style>-<mode>.png`: the eight commonly forgotten not on Groceries. */
    @Test
    fun shakeCommon() = capture("shake-common", sheet(history = false))

    /** iOS `shake-added-<style>-<mode>.png`: Coffee and Yoghurt added, "Done · 2 added". */
    @Test
    fun shakeAdded() =
        capture(
            "shake-added",
            sheet(history = true).let { sheet -> checkNotNull(checkNotNull(sheet.markingAdded(0)).first.markingAdded(1)).first },
        )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * Schedule & Reminders on the LOML list (tools/ios_gallery_schedule.patch), in each style, light and dark, in British
 * English as the iOS captures are, beside iOS's `schedule-…` (nothing set), `schedule-weekly-…` (Mondays at 08:00,
 * reminding at 07:30), `schedule-once-…` (a one-time reminder on 2 Nov 2026 at 18:00) and `schedule-shared-…` (a
 * member of a shared list: no Recurring reset).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS")
class ListDetailScheduleScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        screen: String,
        list: ClearList,
        items: List<ListItem> = Gallery.lomlItems,
    ) = compose.captureListScreen(screen, style, dark, Gallery.state(list, items), panel = Gallery.panel(list, items), schedule = true)

    /** iOS `schedule-<style>-<mode>.png`: nothing set, Repeat Off, Remind me to finish off. */
    @Test
    fun schedule() = capture("schedule", Gallery.loml)

    /** iOS `schedule-weekly-<style>-<mode>.png`: weekly on Mondays at 08:00, reminding at 07:30, with both footers. */
    @Test
    fun scheduleWeekly() =
        capture(
            "schedule-weekly",
            Gallery.loml.copy(
                recurrence = RecurrenceFrequency.WEEKLY,
                recurrenceWeekday = 2,
                recurrenceHour = 8,
                recurrenceMinute = 0,
                lastResetAt = Gallery.NOW,
                reminderEnabled = true,
                reminderHour = 7,
                reminderMinute = 30,
            ),
        )

    /** iOS `schedule-once-<style>-<mode>.png`: a one-time reminder on 2 Nov 2026 at 18:00 (London is on GMT then). */
    @Test
    fun scheduleOnce() =
        capture("schedule-once", Gallery.loml.copy(reminderEnabled = true, reminderDate = Instant.parse("2026-11-02T18:00:00Z")))

    /** iOS `schedule-shared-<style>-<mode>.png`: an editor of Aleesha's shared copy, who can only set a reminder. */
    @Test
    fun scheduleShared() = capture("schedule-shared", Gallery.editorCopy, Gallery.sharedLomlItems)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * The weather strip on the gallery's London trip (ios `-ClearlistGallery weather`, WeatherUITests'
 * "Weather strip"), in each style, light and dark: 8 forecast days and 8 typical ones under the event card, Apple's mark
 * (a stand-in, as iOS's seed has) and "Other data sources". src/test/screenshots/weather/<style>-<mode>.png. The day
 * sheet (`weather-day`) is a forecast day's hours, at the large detent. The trip counts from the gallery's time.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS")
class ListDetailWeatherScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun weather() = compose.captureWeather("weather", style, dark)

    @Test
    fun weatherDay() = compose.captureWeather("weather-day", style, dark, weatherDay = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** The strip at font scale 2.0: the chips and the attribution grow with the text. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS", fontScale = 2.0f)
class ListDetailWeatherLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun weatherAtFontScale2() = compose.captureWeather("weather-font-2", style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ListDetailWeatherScreenshotTest.cases()
    }
}

/** The strip right to left: the chips start from the right edge and scroll the other way; the digits keep their order. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS")
class ListDetailWeatherRightToLeftScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun weatherRightToLeft() = compose.captureWeather("weather-rtl", style, dark, rtl = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ListDetailWeatherScreenshotTest.cases()
    }
}

/**
 * The Event sheet's M4 rows (WeatherUITests-era iOS captures `Event sheet with a date range` and `with a place`, and
 * `Place search results`, from ClearlistUITests): `event-range` (Starts, End Date on with Ends), `event-place` (the
 * picked place with its address, Open in Maps and Remove Place) and `place-search` (Find a Place with the canned
 * suggestions), in each style, light and dark, at the large detent.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-$SCREENSHOT_QUALIFIERS")
class ListDetailEventPlaceScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val items = Gallery.lomlItems

    private fun capture(
        screen: String,
        list: ClearList,
        placeSearch: Boolean = false,
        results: PlaceSearch.State = PlaceSearch.State(),
    ) = compose.captureListScreen(
        screen,
        style,
        dark,
        Gallery.state(list, items).copy(placeSearch = results),
        panel = Gallery.panel(list, items),
        eventSheet = SheetDetent.Large,
        placeSearch = placeSearch,
    )

    /** An event with an end: the card's range, and the sheet's Starts, End Date and Ends. */
    @Test
    fun eventRange() = capture("event-range", Gallery.eventLoml.copy(eventEndDate = Gallery.EVENT.plusSeconds(3 * 86_400)))

    /** A picked place: its name and address on the row, Open in Maps, Remove Place. */
    @Test
    fun eventPlace() =
        capture(
            "event-place",
            Gallery.eventLoml.copy(
                eventPlace = SeededWeather.sagrada.name,
                place = SeededWeather.sagrada,
            ),
        )

    /** Find a Place with "Sagr" typed: the canned suggestions. */
    @Test
    fun placeSearch() =
        capture(
            "place-search",
            Gallery.eventLoml.copy(eventPlace = "Sagr"),
            placeSearch = true,
            results =
                PlaceSearch.State(
                    query = "Sagr",
                    suggestions =
                        listOf(
                            PlaceSearch.Suggestion(0, SeededWeather.sagrada.name, checkNotNull(SeededWeather.sagrada.address)),
                            PlaceSearch.Suggestion(1, SeededWeather.sagradaMetro.name, checkNotNull(SeededWeather.sagradaMetro.address)),
                        ),
                ),
        )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ListDetailWeatherScreenshotTest.cases()
    }
}

/** The London trip's screen at [screen], with the seeded forecast and Apple's stand-in mark loaded; [weatherDay] opens the first day. */
private fun ComposeContentTestRule.captureWeather(
    screen: String,
    style: ClearlistStyle,
    dark: Boolean,
    rtl: Boolean = false,
    weatherDay: Boolean = false,
) {
    val list = SeededWeather.trip()
    val ui = SeededWeather.ui(SeededWeather.store(), list)
    val state = Gallery.state(list, Gallery.lomlItems).copy(weather = ui)
    captureListScreen(
        screen,
        style,
        dark,
        state,
        panel = Gallery.panel(list, Gallery.lomlItems),
        weatherDay =
            if (weatherDay) {
                ui.forecast
                    ?.days
                    ?.first()
                    ?.date
            } else {
                null
            },
        actions = ListDetailActions(weatherHours = { request, date -> SeededWeather.store().hours(request, date) }),
        rtl = rtl,
    )
}

/**
 * Draws the screen for [state] and [panel] in [style] under a phone's status bar, at the gallery's fixed time, and
 * captures it to src/test/screenshots/[screen]/<style>-<mode>.png. [text] is typed into the focused add bar. With
 * the sort menu or a sheet open, that is a window of its own, so the capture takes the whole screen.
 */
@OptIn(ExperimentalRoborazziApi::class)
private fun ComposeContentTestRule.captureListScreen(
    screen: String,
    style: ClearlistStyle,
    dark: Boolean,
    state: ListDetailState,
    sortMenu: Boolean = false,
    panel: AddPanelState = AddPanelState(),
    text: String = "",
    sheet: AddSheet? = null,
    shareOut: ShareOutChoices? = null,
    eventSheet: SheetDetent? = null,
    micAlert: Boolean = false,
    shakeSheet: ShakeSuggest.Sheet? = null,
    schedule: Boolean = false,
    /** Captured on a stopped clock this long after the screen is drawn: the recording mic pulses for ever, so never settles. */
    clockedMillis: Long? = null,
    aiHint: Boolean = false,
    weatherDay: String? = null,
    placeSearch: Boolean = false,
    actions: ListDetailActions = ListDetailActions(onShare = {}, onStartShopping = {}),
    rtl: Boolean = false,
) {
    if (clockedMillis != null) mainClock.autoAdvance = false
    setContentForCapture {
        ClearlistTheme(style = style, darkMode = dark) {
            CompositionLocalProvider(
                LocalNow provides { Gallery.NOW },
                LocalZone provides { Gallery.ZONE },
                LocalSheetWindow provides PopupSheetWindow,
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                PhoneFrame(checkNotNull(state.content).list) {
                    ListDetailScreen(
                        state,
                        // Share (or Manage) shows, and Start Shopping on a grocery list with something to get, as on iOS.
                        actions,
                        panel = panel,
                        initialMenuOpen = sortMenu,
                        initialSortMenuOpen = sortMenu,
                        initialText = text,
                        initialFocus = text.isNotEmpty(),
                        initialSheet = sheet,
                        initialShareOut = shareOut,
                        initialEventSheet = eventSheet,
                        initialPlaceSearch = placeSearch,
                        initialWeatherDay = weatherDay,
                        initialMicAlert = micAlert,
                        shakeSheet = shakeSheet,
                        initialSchedule = schedule,
                        aiHint = aiHint,
                    )
                }
            }
        }
    }
    clockedMillis?.let(mainClock::advanceTimeBy)
    val path = "src/test/screenshots/$screen/${style.raw}-${if (dark) "dark" else "light"}.png"
    if (sortMenu ||
        sheet != null ||
        shareOut != null ||
        eventSheet != null ||
        weatherDay != null ||
        micAlert ||
        shakeSheet != null ||
        schedule
    ) {
        captureScreen(path)
    } else {
        captureRoot(path)
    }
}

/** The iPhone 17 Pro the iOS references were captured on, 402 × 874 pt, less the home indicator, at 1.5×. */
const val SCREENSHOT_QUALIFIERS: String = "w402dp-h840dp-hdpi"
