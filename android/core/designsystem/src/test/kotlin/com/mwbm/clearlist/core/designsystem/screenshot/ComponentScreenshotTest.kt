package com.mwbm.clearlist.core.designsystem.screenshot

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.QuickAddChip
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ListMarkerKind
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.CheckboxButton
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetLayout
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.ClearlistTab
import com.mwbm.clearlist.core.designsystem.component.Confetti
import com.mwbm.clearlist.core.designsystem.component.CountdownPill
import com.mwbm.clearlist.core.designsystem.component.ItemLinkChip
import com.mwbm.clearlist.core.designsystem.component.ItemRow
import com.mwbm.clearlist.core.designsystem.component.ItemSecondLine
import com.mwbm.clearlist.core.designsystem.component.ListMarker
import com.mwbm.clearlist.core.designsystem.component.LocalHighContrastText
import com.mwbm.clearlist.core.designsystem.component.MessageToast
import com.mwbm.clearlist.core.designsystem.component.PersonAvatar
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.ProgressRing
import com.mwbm.clearlist.core.designsystem.component.QuickAddChipButton
import com.mwbm.clearlist.core.designsystem.component.QuickAddChipsRow
import com.mwbm.clearlist.core.designsystem.component.QuickAddMoreChip
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleProgressBar
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.StyleTabBar
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRowLayout
import com.mwbm.clearlist.core.designsystem.component.SwipeToConfirmRowLayout
import com.mwbm.clearlist.core.designsystem.component.UndoBar
import com.mwbm.clearlist.core.designsystem.component.chipStyle
import com.mwbm.clearlist.core.designsystem.component.rememberItemPictures
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every M6b component in each style, light and dark, in its key states: one image per component, style and mode in
 * src/test/screenshots/components/<component>/<style>-<mode>.png, for review beside the iOS screens in
 * docs/ios-reference/components. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ComponentScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        component: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { content() } }
        compose.captureRoot("src/test/screenshots/components/$component/${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun listMarkers() =
        capture("list-marker") {
            val tokens = ClearlistTheme.tokens
            val home = tokens.metrics.home
            ComponentFrame {
                Caption("list marker at the Lists row size")
                GalleryLists.all.forEach { list ->
                    Row(
                        Modifier.padding(horizontal = 16.dp).heightIn(min = 44.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val tile = tokens.metrics.listMarker.kind == ListMarkerKind.TILE
                        ListMarker(list.hex, list.emoji, list.type, size = if (tile) home.markerSize else 30.dp)
                        BasicText(list.name, style = AppFont.app(17f).copy(color = tokens.colors.text))
                    }
                }
                Caption("progress bar 0, 3/8, 1 and rings")
                listOf(0f, 0.375f, 1f).forEachIndexed { index, progress ->
                    StyleProgressBar(progress, tokens.listBaseColor(GalleryLists.all[index].hex), Modifier.padding(horizontal = 16.dp))
                }
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ProgressRing(0.375f, tokens.listBaseColor(GalleryLists.loml.hex), Modifier.size(28.dp))
                    ProgressRing(1f, tokens.listBaseColor(GalleryLists.groceries.hex), Modifier.size(28.dp))
                }
            }
        }

    @Test
    fun checkbox() =
        capture("checkbox") {
            val tokens = ClearlistTheme.tokens
            val green = tokens.listBaseColor(GalleryLists.groceries.hex)
            val rose = tokens.listBaseColor(GalleryLists.loml.hex)
            ComponentFrame(listBackground()) {
                Caption("unchecked · checked · checked")
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CheckboxButton("Milk", isChecked = false, color = green, onToggle = {})
                    CheckboxButton("Sourdough", isChecked = true, color = green, onToggle = {})
                    CheckboxButton("Thailand", isChecked = true, color = rose, onToggle = {})
                }
                // The burst leaves the box only at the end (SwiftUI shrinks each dot's offset with it), so it's drawn
                // here on its own, at a quarter, half and three quarters of its 0.38 s.
                Caption("confetti at 1/4 · 1/2 · 3/4")
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    listOf(0.25f, 0.5f, 0.75f).forEach { progress -> Confetti(rose, progress) }
                }
            }
        }

    @Test
    fun itemRows() =
        capture("item-row") {
            val inset = ClearlistTheme.metrics.listDetail.rowSideInset
            val groceries = GalleryLists.groceries.hex
            val example = GalleryLists.example.hex
            val me = AssignablePerson("Xavier", colorHex = "#5856D6", isMe = true)
            val sam = AssignablePerson("Sam", colorHex = "#FF6B6B")
            val rows: List<Pair<String, @Composable () -> Unit>> =
                listOf(
                    "plain" to { ItemRow("Milk", false, groceries, {}) },
                    "emoji" to { ItemRow("Get engaged", false, GalleryLists.loml.hex, {}, emoji = "💍") },
                    "checked, quantity, collected by" to {
                        ItemRow(
                            "Sourdough",
                            true,
                            groceries,
                            {},
                            quantityText = "2",
                            secondLine = ItemSecondLine.of(style, isChecked = true, checkedBy = "Sam"),
                        )
                    },
                    "quantity, photo, due and note" to {
                        ItemRow(
                            "Olive oil",
                            false,
                            groceries,
                            {},
                            quantityText = "500 ml",
                            hasPhoto = true,
                            secondLine = ItemSecondLine.of(style, false, dueText = "Due today, 18:00", notes = "Extra virgin"),
                        )
                    },
                    "mine, overdue" to {
                        ItemRow(
                            "Book the hall",
                            false,
                            example,
                            {},
                            isMine = true,
                            secondLine = ItemSecondLine.of(style, false, assignee = me, dueText = "Overdue · Mon, 18:00", isOverdue = true),
                        )
                    },
                    "someone else's" to {
                        ItemRow("Order the cake", false, example, {}, secondLine = ItemSecondLine.of(style, false, assignee = sam))
                    },
                    "from a recipe" to {
                        ItemRow("Basil", false, groceries, {}, secondLine = ItemSecondLine.of(style, false, recipeSource = "Pesto pasta"))
                    },
                    "shared (Compact: meta)" to {
                        ItemRow(
                            "Bananas",
                            false,
                            groceries,
                            {},
                            quantityText = "6",
                            secondLine = ItemSecondLine.of(style, false, isShared = true, addedText = "Added 5 min ago by Sam"),
                            compactMeta = "S · 51m",
                        )
                    },
                )
            ComponentFrame(listBackground()) {
                rows.forEach { (caption, row) ->
                    Caption(caption)
                    Box(Modifier.padding(horizontal = inset)) { row() }
                }
            }
        }

    /** The items' pictures (iOS's "pictures" tour page): drawings, an aisle's stand-in, a chosen emoji, one collected. */
    @Test
    fun itemPictures() =
        capture("item-row-pictures") {
            val inset = ClearlistTheme.metrics.listDetail.rowSideInset
            val pictures = rememberItemPictures()
            val items =
                listOf(
                    "Bananas" to AisleCategory.PRODUCE,
                    "Vine tomatoes" to AisleCategory.PRODUCE,
                    "Semi skimmed milk" to AisleCategory.DAIRY,
                    "Sourdough loaf" to AisleCategory.BAKERY,
                    "Fish fingers" to AisleCategory.FROZEN,
                    "Spaghetti" to AisleCategory.CANNED_PANTRY,
                    "Baked beans" to AisleCategory.CANNED_PANTRY,
                    "Zzqx" to AisleCategory.SNACKS,
                    "Washing up liquid" to AisleCategory.CLEANING,
                    "Toothpaste" to AisleCategory.HEALTH_PHARMACY,
                )
            ComponentFrame(listBackground()) {
                Column(Modifier.padding(horizontal = inset)) {
                    items.forEach { (name, aisle) ->
                        val drawing = pictures.shown(null, name, aisle, ListType.GROCERY)?.drawing
                        ItemRow(name, name == "Spaghetti", GalleryLists.groceries.hex, {}, drawing = drawing)
                    }
                    ItemRow("Birthday cake", false, GalleryLists.groceries.hex, {}, emoji = "🎂")
                }
            }
        }

    /** Crossed out (iOS `ItemRow`, ViewsComponentsItemRow.swift): struck through and faded, the checkbox and assign control opaque. */
    @Test
    fun crossedOutItemRows() =
        capture("item-row-crossed-out") {
            val inset = ClearlistTheme.metrics.listDetail.rowSideInset
            val groceries = GalleryLists.groceries.hex
            val sam = AssignablePerson("Sam", colorHex = "#FF6B6B")
            val rows: List<Pair<String, @Composable () -> Unit>> =
                listOf(
                    "crossed out" to { ItemRow("Milk", false, groceries, {}, isCrossedOut = true) },
                    "shared: crossed out by Sam, emoji, quantity" to {
                        ItemRow(
                            "Bananas",
                            false,
                            groceries,
                            {},
                            emoji = "🍌",
                            quantityText = "6",
                            isCrossedOut = true,
                            secondLine = ItemSecondLine.of(style, false, isCrossedOut = true, crossedOutBy = "Sam"),
                            compactMeta = "S · 51m",
                        )
                    },
                    "photo, link chip, no name: the usual line, dimmed" to {
                        ItemRow(
                            "Olive oil",
                            false,
                            groceries,
                            {},
                            quantityText = "500 ml",
                            hasPhoto = true,
                            isCrossedOut = true,
                            secondLine = ItemSecondLine.of(style, false, dueText = "Due today, 18:00", isCrossedOut = true),
                            link = ItemLinkChip("example.com", null) {},
                        )
                    },
                    "assigned to Sam, crossed out: not mine, control stays opaque" to {
                        ItemRow(
                            "Order the cake",
                            false,
                            groceries,
                            {},
                            isMine = true,
                            isCrossedOut = true,
                            secondLine = ItemSecondLine.of(style, false, sam, isCrossedOut = true, crossedOutBy = "Sam"),
                            assignControl = { PersonAvatar(sam, 24.dp) },
                        )
                    },
                    "high-contrast text: 70%" to {
                        CompositionLocalProvider(LocalHighContrastText provides true) {
                            ItemRow("Milk", false, groceries, {}, isCrossedOut = true)
                        }
                    },
                )
            ComponentFrame(listBackground()) {
                rows.forEach { (caption, row) ->
                    Caption(caption)
                    Box(Modifier.padding(horizontal = inset)) { row() }
                }
            }
        }

    @Test
    fun chips() =
        capture("chips") {
            val tokens = ClearlistTheme.tokens
            val accent = tokens.listBaseColor(GalleryLists.groceries.hex)
            val ink = tokens.listColors(GalleryLists.groceries.hex).ink
            val chips =
                listOf(
                    QuickAddChip("🧹", "Vacuum"),
                    QuickAddChip("🧽", "Mop Floors", isSeasonal = true),
                    QuickAddChip("🛁", "Clean Bathroom"),
                )
            ComponentFrame(listBackground()) {
                Caption("chipStyle and glassPill: unselected · selected")
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BasicText(
                        "Dairy",
                        Modifier.chipStyle(accent),
                        style = AppFont.app(14f, FontWeight.Medium).copy(color = tokens.colors.text),
                    )
                    BasicText(
                        "Produce",
                        Modifier.chipStyle(accent, isSelected = true),
                        style = AppFont.app(14f, FontWeight.Medium).copy(color = accent),
                    )
                    PillChip("Milk", onClick = {})
                    PillChip("Eggs", onClick = {}, selected = true)
                }
                Caption("quick add: plain · ticked · seasonal · more")
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickAddChipButton("Vacuum", checked = false, accentColor = accent, ink = ink, onClick = {})
                    QuickAddChipButton("Mop Floors", checked = true, accentColor = accent, ink = ink, onClick = {})
                    QuickAddChipButton("Pumpkin", checked = false, accentColor = accent, ink = ink, onClick = {}, isSeasonal = true)
                    QuickAddMoreChip(onClick = {})
                }
                Caption("quick add strip (Ledger: words)")
                QuickAddChipsRow(chips, tapped = setOf("Mop Floors"), accentColor = accent, ink = ink, onTap = {}, onMoreTap = {})
            }
        }

    @Test
    fun controls() =
        capture("controls") {
            val tokens = ClearlistTheme.tokens
            ComponentFrame {
                Caption("section titles")
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    StyleSectionTitle("Pinned")
                    StyleSectionTitle("Dairy & Eggs", detail = "1")
                    StyleSectionTitle("Lists", detail = "13 open")
                    StyleSectionTitle("Overview", detail = "6 Jan 2027 at 12:05")
                }
                Caption("header buttons: archive with badge · settings · new list · more")
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StyleIconButton("archivebox", "Archive (1)", {}, badge = true)
                    StyleIconButton("slider.horizontal.3", "Settings", {})
                    StyleIconButton("plus", "New List", {})
                    StyleIconButton("ellipsis", "More options", {})
                }
                Caption("accent button: accent · list colour with icon · disabled")
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AccentButton("Sign In", onClick = {})
                    AccentButton("Done Shopping", onClick = {}, color = tokens.system.green, symbol = "checkmark.circle.fill")
                    AccentButton("Add 0 Items to List", onClick = {}, enabled = false)
                }
            }
        }

    @Test
    fun tabBar() =
        capture("tab-bar") {
            ComponentFrame {
                Caption("lists selected, with new list")
                StyleTabBar(ClearlistTab.LISTS, onSelect = {}, onNewList = {})
                Caption("analytics selected")
                StyleTabBar(ClearlistTab.ANALYTICS, onSelect = {})
            }
        }

    /** V2's three tabs. */
    @Test
    fun tabBarV2() =
        capture("tab-bar-v2") {
            ComponentFrame {
                Caption("home selected")
                StyleTabBar(ClearlistTab.HOME, onSelect = {}, tabs = ClearlistTab.BAR)
                Caption("lists selected, with new list")
                StyleTabBar(ClearlistTab.LISTS, onSelect = {}, onNewList = {}, tabs = ClearlistTab.BAR)
                Caption("groups selected")
                StyleTabBar(ClearlistTab.GROUPS, onSelect = {}, tabs = ClearlistTab.BAR)
            }
        }

    @Test
    fun swipeRows() =
        capture("swipe") {
            val tokens = ClearlistTheme.tokens
            val system = tokens.system
            val trailing =
                listOf(
                    SwipeAction("Delete", "trash", system.red) {},
                    SwipeAction("Archive", "archivebox", Rgb.fromHex("#636366").toColor()) {},
                )
            val leading =
                listOf(
                    SwipeAction("Pin", "pin.fill", system.orange) {},
                    SwipeAction("Make Permanent", "lock.fill", system.teal) {},
                )
            ComponentFrame(listBackground()) {
                listOf(
                    "swipe actions: closed" to 0.dp,
                    "trailing opening" to (-60).dp,
                    "trailing open" to (-148).dp,
                    "trailing full swipe" to (-260).dp,
                    "leading open" to 148.dp,
                ).forEach { (caption, offset) ->
                    Caption(caption)
                    SwipeActionsRowLayout(Modifier.fillMaxWidth(), leading, trailing, true, true, offset) { ListRowContent() }
                }
                listOf(
                    Triple("swipe to confirm: closed", false, 0.dp),
                    Triple("collecting, short of 80 dp", false, 50.dp),
                    Triple("collecting, past 80 dp", false, 110.dp),
                    Triple("putting back, past 80 dp", true, (-110).dp),
                ).forEach { (caption, checked, offset) ->
                    Caption(caption)
                    SwipeToConfirmRowLayout(
                        checked,
                        {},
                        Modifier.fillMaxWidth(),
                        true,
                        offset,
                    ) { ShoppingRowContent(if (checked) "Sourdough" else "Milk") }
                }
            }
        }

    @Test
    fun toasts() =
        capture("toasts") {
            val tokens = ClearlistTheme.tokens
            ComponentFrame(listBackground()) {
                Caption("undo bar (list deleted)")
                UndoBar("Deleted “Weekly shop”", onUndo = {}, modifier = Modifier.padding(horizontal = 16.dp))
                Caption("message toast")
                MessageToast("Saved Groceries as a template", Modifier.padding(horizontal = 16.dp))
                Caption("countdown: days · final day · reached")
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CountdownPill("2d 14h 05m", tokens.listBaseColor(GalleryLists.loml.hex))
                    CountdownPill("14:05:32", tokens.listBaseColor(GalleryLists.example.hex))
                    CountdownPill(null, tokens.listBaseColor(GalleryLists.weekend.hex))
                }
            }
        }

    @Test
    fun sheetMedium() =
        capture("sheet-medium") {
            SheetOverList(ClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Medium, true, presented = true))
        }

    @Test
    fun sheetLarge() =
        capture("sheet-large") {
            SheetOverList(ClearlistSheetState(listOf(SheetDetent.Large), SheetDetent.Large, true, presented = true))
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** A Lists row to swipe: the marker and name on the list background. */
@Composable
private fun ListRowContent() {
    val tokens = ClearlistTheme.tokens
    val list = GalleryLists.loml
    Row(
        Modifier
            .fillMaxWidth()
            .background(listBackground())
            .height(56.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ListMarker(list.hex, list.emoji, list.type)
        BasicText(list.name, style = AppFont.app(17f).copy(color = tokens.colors.text))
    }
}

/** A Shopping Mode row: the name on the surface. */
@Composable
private fun ShoppingRowContent(name: String) {
    val tokens = ClearlistTheme.tokens
    Box(
        Modifier
            .fillMaxWidth()
            .background(tokens.colors.surface)
            .height(56.dp)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicText(name, style = AppFont.app(20f, FontWeight.SemiBold).copy(color = tokens.colors.text))
    }
}

/** A list screen's rows under a sheet, in a 360 × 700 dp window with a 40 dp status bar. */
@Composable
private fun SheetOverList(state: ClearlistSheetState) {
    val tokens = ClearlistTheme.tokens
    Box(Modifier.size(360.dp, 700.dp).background(listBackground())) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(GalleryLists.loml.name, style = AppFont.app(28f, FontWeight.Bold).copy(color = tokens.colors.text))
            listOf("The play that goes wrong", "South African restaurant", "Thailand", "Titanique", "Get engaged").forEach {
                ItemRow(it, false, GalleryLists.loml.hex, {})
            }
        }
        // A 40 dp status bar, so the large sheet stops short of the top as it does below the safe area.
        ClearlistSheetLayout(state, onDismiss = {}, topInset = with(LocalDensity.current) { 40.dp.toPx() }) {
            Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText("Event", style = AppFont.app(17f, FontWeight.SemiBold).copy(color = tokens.colors.text))
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StyleSectionTitle("When")
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(tokens.colors.surface, RoundedCornerShape(tokens.metrics.cardRadius))
                            .padding(16.dp),
                    ) {
                        BasicText("Date & Time", style = AppFont.app(17f).copy(color = tokens.colors.text))
                    }
                }
            }
        }
    }
}
