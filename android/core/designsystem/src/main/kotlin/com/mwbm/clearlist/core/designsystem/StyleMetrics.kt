package com.mwbm.clearlist.core.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A size and weight of text a style sets (pt on iOS, sp here), with SwiftUI's `tracking` in sp. Set it in the
 * style's typeface with `AppFont.app(style, size, weight)`, or `appNumber` where [number] is true.
 */
@Immutable
public data class TextToken(
    public val size: Float,
    public val weight: FontWeight = FontWeight.Normal,
    public val tracking: Float = 0f,
    public val number: Boolean = false,
)

/**
 * The shapes and layout each style draws its own way: radii, cards, chips, buttons, the add bar, the Lists and
 * list screens, item rows, checkboxes, the bottom tab bar, section titles, list markers and header buttons.
 * Every value is copied from the iOS view that draws it; each group cites the Swift lines.
 *
 * Shapes are circular-cornered: iOS draws `.continuous` (squircle) corners, which Compose has no built-in shape for.
 */
@Immutable
public data class StyleMetrics(
    /** UtilitiesStyle.swift:187-189, 367-495. */
    public val cardRadius: Dp,
    public val fieldRadius: Dp,
    public val chipRadius: Dp,
    /** `AppTheme.Radius.control`: the field radius, at most 14 (UtilitiesTheme.swift:31). */
    public val controlRadius: Dp,
    /** Section titles in capitals with wide tracking (UtilitiesStyle.swift:191-192). */
    public val capitalHeaders: Boolean,
    /** Native keeps the system tab bar; the others draw [tabBar] (UtilitiesStyle.swift:197). */
    public val usesSystemTabBar: Boolean,
    public val card: CardMetrics,
    public val chip: ChipMetrics,
    public val accentButton: AccentButtonMetrics,
    public val addBar: AddBarMetrics,
    public val home: HomeMetrics,
    public val listDetail: ListDetailMetrics,
    public val itemRow: ItemRowMetrics,
    public val checkbox: CheckboxMetrics,
    public val tabBar: TabBarMetrics,
    public val sectionTitle: SectionTitleMetrics,
    public val listMarker: ListMarkerMetrics,
    public val iconButton: IconButtonMetrics,
) {
    public companion object {
        /** A capsule: SwiftUI `Capsule()` and the `cornerRadius: 100` the styles use for one. */
        public val Capsule: Shape = RoundedCornerShape(percent = 50)

        /** A progress bar's default height (ViewsComponentsStyleKit.swift:389). */
        public val ProgressBarHeight: Dp = 4.dp

        public fun of(
            style: ClearlistStyle,
            colors: ClearlistColors,
        ): StyleMetrics {
            val native = style == ClearlistStyle.NATIVE
            val ledger = style == ClearlistStyle.LEDGER
            val tint = style == ClearlistStyle.TINT
            val soft = style == ClearlistStyle.SOFT
            val compact = style == ClearlistStyle.COMPACT
            // UtilitiesStyle.swift:430, 421, 445, 469, 494
            val (card, field, chip) =
                when (style) {
                    ClearlistStyle.NATIVE -> Triple(12.dp, 24.dp, 16.dp)
                    ClearlistStyle.LEDGER -> Triple(0.dp, 0.dp, 0.dp)
                    ClearlistStyle.TINT -> Triple(16.dp, 27.dp, 16.dp)
                    ClearlistStyle.SOFT -> Triple(18.dp, 28.dp, 17.dp)
                    ClearlistStyle.COMPACT -> Triple(10.dp, 12.dp, 8.dp)
                }
            return StyleMetrics(
                cardRadius = card,
                fieldRadius = field,
                chipRadius = chip,
                controlRadius = minOf(field, 14.dp),
                capitalHeaders = native || ledger || compact,
                usesSystemTabBar = native,
                // UtilitiesTheme.swift:61-86
                card =
                    CardMetrics(
                        shape = RoundedCornerShape(card),
                        fill = if (tint) colors.field else colors.surface,
                        accentWashAlpha = if (tint) 0.12f else 0f,
                        border = if (ledger || compact) colors.separator else null,
                    ),
                // UtilitiesGlass.swift:16-29, UtilitiesTheme.swift:132-142
                chip =
                    ChipMetrics(
                        shape = if (compact) RoundedCornerShape(chip) else Capsule,
                        horizontalPadding = if (compact) 10.dp else 14.dp,
                        verticalPadding = if (compact) 6.dp else 8.dp,
                        fill = if (soft) colors.surface else colors.field,
                        selectedAlpha = 0.18f,
                        border = if (ledger) colors.separator else null,
                    ),
                // UtilitiesTheme.swift:118-132
                accentButton =
                    AccentButtonMetrics(
                        text = TextToken(17f, FontWeight.SemiBold),
                        verticalPadding = 16.dp,
                        shape = RoundedCornerShape(if (compact) 10.dp else 28.dp),
                    ),
                // ViewsListDetailView.swift:2988-3090, 2503-2509
                addBar =
                    AddBarMetrics(
                        height =
                            when (style) {
                                ClearlistStyle.NATIVE -> 48.dp
                                ClearlistStyle.LEDGER, ClearlistStyle.COMPACT -> 52.dp
                                ClearlistStyle.TINT -> 54.dp
                                ClearlistStyle.SOFT -> 56.dp
                            },
                        shape = if (compact) RoundedCornerShape(12.dp) else Capsule,
                        fill =
                            when {
                                ledger -> null
                                native -> colors.field
                                else -> colors.addBar
                            },
                        topRule = if (ledger) colors.rule else null,
                        border = if (compact) colors.separator else null,
                        outerHorizontalPadding =
                            when {
                                ledger -> 24.dp
                                soft -> 20.dp
                                else -> 16.dp
                            },
                        outerTopPadding = 6.dp,
                        outerBottomPadding = 10.dp,
                        innerLeadingPadding = if (ledger) 0.dp else 12.dp,
                        innerTrailingPadding = if (ledger) 0.dp else 6.dp,
                        plus = TextToken(17f, FontWeight.SemiBold),
                        text = TextToken(if (compact) 15f else 16f),
                        // iOS's are 38 wide: Android's 48 dp to touch (M14a).
                        iconButtonWidth = 48.dp,
                        iconButtonHeight = 44.dp,
                        micFilled = tint || soft || compact,
                        micFillIsListColor = tint,
                        micSize = if (compact) 40.dp else 44.dp,
                        micShape = RoundedCornerShape(if (compact) 9.dp else 22.dp),
                    ),
                home = home(style),
                listDetail = listDetail(style),
                // ViewsComponentsItemRow.swift:45-111, 118-133
                itemRow =
                    ItemRowMetrics(
                        minHeight =
                            when (style) {
                                ClearlistStyle.NATIVE -> 48.dp
                                ClearlistStyle.LEDGER -> 52.dp
                                ClearlistStyle.TINT, ClearlistStyle.SOFT -> 50.dp
                                ClearlistStyle.COMPACT -> 44.dp
                            },
                        spacing = if (compact) 10.dp else 12.dp,
                        verticalPadding = 2.dp,
                        pictureSize = if (compact) 24f else 30f,
                        name =
                            when (style) {
                                ClearlistStyle.COMPACT -> TextToken(15f, FontWeight.Medium)
                                ClearlistStyle.SOFT -> TextToken(16f)
                                else -> TextToken(17f)
                            },
                        quantity = if (compact) TextToken(12f, FontWeight.Medium, number = true) else TextToken(13f, FontWeight.Medium),
                    ),
                // ViewsComponentsItemRow.swift:329-380
                checkbox =
                    CheckboxMetrics(
                        size = if (compact || ledger) 20.dp else 22.dp,
                        cornerRadius =
                            when (style) {
                                ClearlistStyle.LEDGER -> 2.dp
                                ClearlistStyle.COMPACT -> 5.dp
                                else -> null
                            },
                        uncheckedStrokeAlpha = if (ledger) 1f else 0.55f,
                        strokeWidth = if (ledger) 1.5.dp else 1.6.dp,
                        checkmark = if (ledger) colors.onCta else Color.White,
                        hitWidth = 32.dp,
                        hitHeight = 44.dp,
                    ),
                tabBar = tabBar(style),
                // ViewsComponentsStyleKit.swift:243-279
                sectionTitle =
                    SectionTitleMetrics(
                        text =
                            when (style) {
                                ClearlistStyle.NATIVE -> TextToken(13f, tracking = 0.3f)
                                ClearlistStyle.LEDGER -> TextToken(12f, FontWeight.Medium, tracking = 1.2f)
                                ClearlistStyle.COMPACT -> TextToken(12f, FontWeight.SemiBold, tracking = 0.4f)
                                ClearlistStyle.TINT, ClearlistStyle.SOFT -> TextToken(13f, FontWeight.SemiBold)
                            },
                        uppercase = native || ledger || compact,
                        rule = if (ledger) colors.rule else null,
                        ruleGap = if (ledger) 8.dp else 0.dp,
                        detail = TextToken(12f, number = true),
                    ),
                // ViewsComponentsStyleKit.swift:286-319
                listMarker =
                    ListMarkerMetrics(
                        kind =
                            when (style) {
                                ClearlistStyle.NATIVE, ClearlistStyle.TINT -> ListMarkerKind.TILE
                                ClearlistStyle.SOFT -> ListMarkerKind.DOT
                                ClearlistStyle.COMPACT -> ListMarkerKind.SQUARE
                                ClearlistStyle.LEDGER -> ListMarkerKind.NONE
                            },
                        tileCornerFactor = if (tint) 0.3f else 0.27f,
                        iconScale = 0.5f,
                        dotSize = 10.dp,
                        squareSize = 8.dp,
                        squareRadius = 2.dp,
                    ),
                // ViewsComponentsStyleKit.swift:324-337
                iconButton =
                    IconButtonMetrics(
                        size = 44.dp,
                        icon = TextToken(17f),
                        tint =
                            when {
                                native -> colors.accent
                                soft -> colors.text
                                else -> colors.textSecondary
                            },
                        backing = if (soft || native) colors.surface else null,
                        badgeSize = 7.dp,
                        badgeOffsetX = (-9).dp,
                        badgeOffsetY = 10.dp,
                    ),
            )
        }

        // ViewsHomeView.swift:403-515, 700-778, 864-909, 1488-1527; ViewsComponentsListCard.swift:55-212
        private fun home(style: ClearlistStyle): HomeMetrics =
            when (style) {
                ClearlistStyle.NATIVE ->
                    HomeMetrics(
                        header = HomeHeader.LARGE_TITLE_SUMMARY,
                        toolbarTitle = null,
                        sideInset = 16.dp,
                        groupedList = true,
                        sectionTitleTop = 14.dp,
                        sectionTitleBottom = 6.dp,
                        rowMinHeight = 56.dp,
                        rowHorizontalPadding = 0.dp,
                        rowVerticalPadding = 0.dp,
                        rowGap = 0.dp,
                        markerSize = 30.dp,
                        name = TextToken(17f),
                        count = TextToken(17f, number = true),
                        newListInTabBar = false,
                    )
                ClearlistStyle.LEDGER ->
                    HomeMetrics(
                        header = HomeHeader.BIG_COUNT,
                        toolbarTitle = TextToken(15f, FontWeight.SemiBold),
                        sideInset = 24.dp,
                        groupedList = false,
                        sectionTitleTop = 20.dp,
                        sectionTitleBottom = 0.dp,
                        rowMinHeight = 0.dp,
                        rowHorizontalPadding = 0.dp,
                        rowVerticalPadding = 14.dp,
                        rowGap = 0.dp,
                        markerSize = 0.dp,
                        name = TextToken(19f, FontWeight.Medium),
                        count = TextToken(19f, number = true),
                        newListInTabBar = true,
                    )
                ClearlistStyle.TINT ->
                    HomeMetrics(
                        header = HomeHeader.BRAND_TITLE,
                        toolbarTitle = null,
                        sideInset = 16.dp,
                        groupedList = false,
                        sectionTitleTop = 14.dp,
                        sectionTitleBottom = 6.dp,
                        rowMinHeight = 0.dp,
                        rowHorizontalPadding = 16.dp,
                        rowVerticalPadding = 14.dp,
                        rowGap = 5.dp,
                        markerSize = 40.dp,
                        name = TextToken(17f, FontWeight.SemiBold),
                        count = null,
                        newListInTabBar = true,
                    )
                ClearlistStyle.SOFT ->
                    HomeMetrics(
                        header = HomeHeader.GREETING,
                        toolbarTitle = null,
                        sideInset = 20.dp,
                        groupedList = false,
                        sectionTitleTop = 14.dp,
                        sectionTitleBottom = 6.dp,
                        rowMinHeight = 0.dp,
                        rowHorizontalPadding = 18.dp,
                        rowVerticalPadding = 16.dp,
                        rowGap = 0.dp,
                        markerSize = 10.dp,
                        name = TextToken(17f, FontWeight.SemiBold),
                        count = null,
                        newListInTabBar = true,
                    )
                ClearlistStyle.COMPACT ->
                    HomeMetrics(
                        header = HomeHeader.QUICK_ADD,
                        toolbarTitle = TextToken(22f, FontWeight.Bold),
                        sideInset = 8.dp,
                        groupedList = false,
                        sectionTitleTop = 14.dp,
                        sectionTitleBottom = 6.dp,
                        rowMinHeight = 48.dp,
                        rowHorizontalPadding = 12.dp,
                        rowVerticalPadding = 0.dp,
                        rowGap = 0.dp,
                        markerSize = 8.dp,
                        name = TextToken(15f, FontWeight.SemiBold),
                        count = TextToken(13f, number = true),
                        newListInTabBar = false,
                    )
            }

        // ViewsListDetailView.swift:814-823, 1710-1786, 1815-1890
        private fun listDetail(style: ClearlistStyle): ListDetailMetrics =
            when (style) {
                ClearlistStyle.NATIVE ->
                    ListDetailMetrics(
                        header = ListDetailHeader.TITLE_AND_SUMMARY,
                        title = TextToken(30f, FontWeight.Bold, tracking = -0.3f),
                        titleInListColor = true,
                        headerHorizontalPadding = 20.dp,
                        headerTopPadding = 4.dp,
                        headerBottomPadding = 8.dp,
                        background = ListDetailBackground.PLAIN,
                        rowSideInset = 20.dp,
                        sectionTitleInset = 20.dp,
                        rowSeparators = true,
                        groupedCardInset = null,
                    )
                ClearlistStyle.LEDGER ->
                    ListDetailMetrics(
                        header = ListDetailHeader.TITLE_AND_PEOPLE,
                        title = TextToken(30f, FontWeight.Medium, tracking = -0.5f),
                        titleInListColor = false,
                        headerHorizontalPadding = 24.dp,
                        headerTopPadding = 12.dp,
                        headerBottomPadding = 4.dp,
                        background = ListDetailBackground.CANVAS,
                        rowSideInset = 24.dp,
                        sectionTitleInset = 24.dp,
                        rowSeparators = true,
                        groupedCardInset = null,
                    )
                ClearlistStyle.TINT ->
                    ListDetailMetrics(
                        header = ListDetailHeader.MARKER_AND_TITLE,
                        title = TextToken(28f, FontWeight.Bold, tracking = -0.5f),
                        titleInListColor = false,
                        headerHorizontalPadding = 20.dp,
                        headerTopPadding = 4.dp,
                        headerBottomPadding = 20.dp,
                        background = ListDetailBackground.LIST_WASH,
                        rowSideInset = 16.dp,
                        sectionTitleInset = 16.dp,
                        rowSeparators = true,
                        groupedCardInset = null,
                    )
                ClearlistStyle.SOFT ->
                    ListDetailMetrics(
                        header = ListDetailHeader.PROGRESS_AND_TITLE,
                        title = TextToken(28f, FontWeight.Bold, tracking = -0.5f),
                        titleInListColor = false,
                        headerHorizontalPadding = 20.dp,
                        headerTopPadding = 8.dp,
                        headerBottomPadding = 4.dp,
                        background = ListDetailBackground.CANVAS,
                        rowSideInset = 36.dp,
                        sectionTitleInset = 24.dp,
                        rowSeparators = false,
                        groupedCardInset = 20.dp,
                    )
                ClearlistStyle.COMPACT ->
                    ListDetailMetrics(
                        header = ListDetailHeader.PEOPLE_AND_PROGRESS,
                        title = null,
                        titleInListColor = false,
                        headerHorizontalPadding = 20.dp,
                        headerTopPadding = 6.dp,
                        headerBottomPadding = 4.dp,
                        background = ListDetailBackground.CANVAS,
                        rowSideInset = 20.dp,
                        sectionTitleInset = 20.dp,
                        rowSeparators = false,
                        groupedCardInset = null,
                    )
            }

        // ViewsComponentsStyleKit.swift:17-216
        private fun tabBar(style: ClearlistStyle): TabBarMetrics =
            when (style) {
                ClearlistStyle.NATIVE ->
                    TabBarMetrics(
                        kind = TabBarKind.SYSTEM,
                        horizontalPadding = 0.dp,
                        verticalPadding = 0.dp,
                        tab = TextToken(0f),
                        selectedTabWeight = FontWeight.Normal,
                        tabHeight = 0.dp,
                        tabSpacing = 0.dp,
                        tabIcons = true,
                        newList = null,
                        newListHeight = 0.dp,
                        trackPadding = 0.dp,
                        trackHeight = 0.dp,
                        trackShape = null,
                        selectionShape = null,
                    )
                ClearlistStyle.LEDGER ->
                    TabBarMetrics(
                        kind = TabBarKind.LEDGER,
                        horizontalPadding = 24.dp,
                        verticalPadding = 6.dp,
                        tab = TextToken(15f),
                        selectedTabWeight = FontWeight.Medium,
                        tabHeight = 0.dp,
                        tabSpacing = 24.dp,
                        tabIcons = false,
                        newList = TextToken(15f, FontWeight.Medium),
                        newListHeight = 48.dp,
                        trackPadding = 0.dp,
                        trackHeight = 0.dp,
                        trackShape = null,
                        selectionShape = null,
                    )
                ClearlistStyle.TINT ->
                    TabBarMetrics(
                        kind = TabBarKind.TINT,
                        horizontalPadding = 16.dp,
                        verticalPadding = 8.dp,
                        tab = TextToken(14f, FontWeight.Medium),
                        selectedTabWeight = FontWeight.SemiBold,
                        tabHeight = 40.dp,
                        tabSpacing = 32.dp,
                        tabIcons = true,
                        newList = TextToken(16f, FontWeight.SemiBold),
                        newListHeight = 52.dp,
                        trackPadding = 0.dp,
                        trackHeight = 0.dp,
                        trackShape = null,
                        selectionShape = null,
                    )
                ClearlistStyle.SOFT ->
                    TabBarMetrics(
                        kind = TabBarKind.SOFT,
                        horizontalPadding = 20.dp,
                        verticalPadding = 6.dp,
                        tab = TextToken(15f),
                        selectedTabWeight = FontWeight.SemiBold,
                        tabHeight = 0.dp,
                        tabSpacing = 0.dp,
                        tabIcons = false,
                        newList = TextToken(22f, FontWeight.SemiBold),
                        newListHeight = 56.dp,
                        trackPadding = 4.dp,
                        trackHeight = 56.dp,
                        trackShape = Capsule,
                        selectionShape = Capsule,
                    )
                ClearlistStyle.COMPACT ->
                    TabBarMetrics(
                        kind = TabBarKind.COMPACT,
                        horizontalPadding = 16.dp,
                        verticalPadding = 6.dp,
                        tab = TextToken(14f, FontWeight.SemiBold),
                        selectedTabWeight = FontWeight.SemiBold,
                        tabHeight = 44.dp,
                        tabSpacing = 0.dp,
                        tabIcons = true,
                        newList = null,
                        newListHeight = 0.dp,
                        trackPadding = 4.dp,
                        trackHeight = 0.dp,
                        trackShape = RoundedCornerShape(14.dp),
                        selectionShape = RoundedCornerShape(10.dp),
                    )
            }
    }
}

/** `cardStyle`: Native and Soft a plain surface, Ledger a ruled box, Tint a wash of the card's colour, Compact bordered. */
@Immutable
public data class CardMetrics(
    public val shape: Shape,
    public val fill: Color,
    /** Tint lays the card's colour over [fill] at this alpha. */
    public val accentWashAlpha: Float,
    /** A 1 dp border, or none. */
    public val border: Color?,
)

/** `glassPill` and `chipStyle`: capsules (Compact's rounded rectangles); selected chips carry their colour. */
@Immutable
public data class ChipMetrics(
    public val shape: Shape,
    public val horizontalPadding: Dp,
    public val verticalPadding: Dp,
    /** Unselected fill. */
    public val fill: Color,
    /** A selected chip is its colour (or the accent) at this alpha. */
    public val selectedAlpha: Float,
    /** Ledger's unselected 1 dp border. */
    public val border: Color?,
)

/** `accentButton`: the full-width call to action. The theme's accent fills with `onAccentFill`; other colours take white. */
@Immutable
public data class AccentButtonMetrics(
    public val text: TextToken,
    public val verticalPadding: Dp,
    public val shape: Shape,
)

/** The add bar at the foot of a list. */
@Immutable
public data class AddBarMetrics(
    public val height: Dp,
    public val shape: Shape,
    /** Null: no fill (Ledger, which draws [topRule] instead). */
    public val fill: Color?,
    public val topRule: Color?,
    /** Compact's 1 dp border. */
    public val border: Color?,
    public val outerHorizontalPadding: Dp,
    public val outerTopPadding: Dp,
    public val outerBottomPadding: Dp,
    public val innerLeadingPadding: Dp,
    public val innerTrailingPadding: Dp,
    /** The leading plus, in the list's base colour (Ledger: textSecondary). */
    public val plus: TextToken,
    public val text: TextToken,
    /** Camera and barcode buttons, glyph 17 in textSecondary. */
    public val iconButtonWidth: Dp,
    public val iconButtonHeight: Dp,
    /** Tint, Soft and Compact fill the mic; Native and Ledger keep a plain icon. Red while recording. */
    public val micFilled: Boolean,
    /** Tint fills it with the list's base colour and draws `onTile`; the others accentFill and onAccentFill. */
    public val micFillIsListColor: Boolean,
    public val micSize: Dp,
    public val micShape: Shape,
)

/** The top of the Lists screen in each style. */
public enum class HomeHeader {
    /** Native: "{n} items to get across {m} lists" under the large title. */
    LARGE_TITLE_SUMMARY,

    /** Ledger: the open count, huge, beside "items to get / across m lists". */
    BIG_COUNT,

    /** Tint: "Clearlist" and "{n} items left across {m} lists". */
    BRAND_TITLE,

    /** Soft: a greeting, "Your lists" and a summary card. */
    GREETING,

    /** Compact: the quick-add field. */
    QUICK_ADD,
}

/** The Lists screen and its rows. */
@Immutable
public data class HomeMetrics(
    public val header: HomeHeader,
    /** The title in the toolbar's leading corner (Ledger "Clearlist", Compact "Lists"), or none. */
    public val toolbarTitle: TextToken?,
    /** How far rows sit from the screen's edges. */
    public val sideInset: Dp,
    /** Native's inset-grouped list; the others draw their own rows on a plain list. */
    public val groupedList: Boolean,
    public val sectionTitleTop: Dp,
    public val sectionTitleBottom: Dp,
    public val rowMinHeight: Dp,
    public val rowHorizontalPadding: Dp,
    public val rowVerticalPadding: Dp,
    /** Space above and below each row (Tint's separate cards). */
    public val rowGap: Dp,
    /** The list marker's size (tile, dot or square); 0 for none. */
    public val markerSize: Dp,
    public val name: TextToken,
    /** The open count at the trailing edge, or none (Tint and Soft say it in words). */
    public val count: TextToken?,
    /** Whether the bottom tab bar holds New list (Ledger, Tint, Soft); Native has its own button, Compact its header. */
    public val newListInTabBar: Boolean,
)

/** The top of a list's screen in each style. */
public enum class ListDetailHeader {
    TITLE_AND_SUMMARY,
    TITLE_AND_PEOPLE,
    MARKER_AND_TITLE,
    PROGRESS_AND_TITLE,
    PEOPLE_AND_PROGRESS,
}

/** Behind a list's screen. */
public enum class ListDetailBackground {
    /** Native: pure white or black. */
    PLAIN,

    /** The style's canvas. */
    CANVAS,

    /** Tint: the list's wash, with the items on a surface sheet (top radius 28, inset 12). */
    LIST_WASH,
}

/** A list's screen. */
@Immutable
public data class ListDetailMetrics(
    public val header: ListDetailHeader,
    /** Null: the title is in the navigation bar (Compact). */
    public val title: TextToken?,
    /** Native sets the title in the list's `title` colour. */
    public val titleInListColor: Boolean,
    public val headerHorizontalPadding: Dp,
    public val headerTopPadding: Dp,
    public val headerBottomPadding: Dp,
    public val background: ListDetailBackground,
    public val rowSideInset: Dp,
    public val sectionTitleInset: Dp,
    /** Hairlines between rows (Native, Ledger, Tint). */
    public val rowSeparators: Boolean,
    /** Soft sets each section's rows in one card, this far from the edges. */
    public val groupedCardInset: Dp?,
) {
    public companion object {
        /** Tint's items sheet (ViewsListDetailView.swift:2319-2329). */
        public val TintSheetRadius: Dp = 28.dp
        public val TintSheetInset: Dp = 12.dp
    }
}

/** An item's row. */
@Immutable
public data class ItemRowMetrics(
    public val minHeight: Dp,
    public val spacing: Dp,
    public val verticalPadding: Dp,
    /** The picture's size ([ItemPicture][com.mwbm.clearlist.core.designsystem.component.ItemPicture]); 45% opacity once collected. */
    public val pictureSize: Float,
    public val name: TextToken,
    public val quantity: TextToken,
)

/** The checkbox: a circle, Ledger's square or Compact's rounded square. */
@Immutable
public data class CheckboxMetrics(
    public val size: Dp,
    /** Null: a circle. */
    public val cornerRadius: Dp?,
    /** Unchecked: textTertiary at this alpha. */
    public val uncheckedStrokeAlpha: Float,
    public val strokeWidth: Dp,
    /** The tick on the list's base colour, half the box's size, bold. */
    public val checkmark: Color,
    public val hitWidth: Dp,
    public val hitHeight: Dp,
)

/** Which bottom bar a style draws. */
public enum class TabBarKind {
    /** Native: the platform's own. */
    SYSTEM,

    /** Underlined text tabs on the left, a New list capsule on the right. */
    LEDGER,

    /** A full-width New list capsule above small centred tabs. */
    TINT,

    /** A pill of two tabs beside a round New list button. */
    SOFT,

    /** A segmented track of icon-and-label tabs, no New list. */
    COMPACT,
}

/** The bottom tab bar (Lists, Analytics), on the canvas. */
@Immutable
public data class TabBarMetrics(
    public val kind: TabBarKind,
    public val horizontalPadding: Dp,
    /** Ledger, Soft and Compact pad top and bottom; Tint pads only the top. */
    public val verticalPadding: Dp,
    /** An unselected tab's text. */
    public val tab: TextToken,
    public val selectedTabWeight: FontWeight,
    /** 0: as tall as its text and padding. */
    public val tabHeight: Dp,
    public val tabSpacing: Dp,
    public val tabIcons: Boolean,
    /** The New list button's text (Soft: its plus), or none. */
    public val newList: TextToken?,
    public val newListHeight: Dp,
    public val trackPadding: Dp,
    public val trackHeight: Dp,
    public val trackShape: Shape?,
    public val selectionShape: Shape?,
)

/** A section's title. */
@Immutable
public data class SectionTitleMetrics(
    public val text: TextToken,
    public val uppercase: Boolean,
    /** Ledger's 1 dp rule under the title, [ruleGap] below it. */
    public val rule: Color?,
    public val ruleGap: Dp,
    /** The trailing detail ("13 open", "0 / 8"). */
    public val detail: TextToken,
)

/** How a style marks a list's colour. */
public enum class ListMarkerKind {
    /** The list's icon on a rounded tile (Native, Tint). */
    TILE,

    /** A dot (Soft). */
    DOT,

    /** A small rounded square (Compact). */
    SQUARE,

    /** Nothing (Ledger). */
    NONE,
}

@Immutable
public data class ListMarkerMetrics(
    public val kind: ListMarkerKind,
    /** A tile's corner radius as a share of its size. */
    public val tileCornerFactor: Float,
    /** The icon's size as a share of the tile, semibold, in `onTile`. */
    public val iconScale: Float,
    public val dotSize: Dp,
    public val squareSize: Dp,
    public val squareRadius: Dp,
)

/** A screen header's icon button. */
@Immutable
public data class IconButtonMetrics(
    public val size: Dp,
    public val icon: TextToken,
    public val tint: Color,
    /** Native and Soft draw a surface circle behind the icon. */
    public val backing: Color?,
    /** The optional accentFill badge dot. */
    public val badgeSize: Dp,
    public val badgeOffsetX: Dp,
    public val badgeOffsetY: Dp,
)
