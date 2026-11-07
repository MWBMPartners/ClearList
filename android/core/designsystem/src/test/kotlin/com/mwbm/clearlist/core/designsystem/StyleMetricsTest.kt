package com.mwbm.clearlist.core.designsystem

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Each style's shapes and layout against the iOS views that draw them: radii (UtilitiesStyle.swift:348-444,
 * UtilitiesTheme.swift:31), cards and chips (UtilitiesTheme.swift:76-170, UtilitiesGlass.swift), the add bar
 * (ViewsListDetailView.swift:2404-2509), Lists (ViewsHomeView.swift, ViewsComponentsListCard.swift), a list's
 * screen (ViewsListDetailView.swift:1710-1890), rows and checkboxes (ViewsComponentsItemRow.swift), the tab bar,
 * section titles, markers and header buttons (ViewsComponentsStyleKit.swift).
 */
class StyleMetricsTest {
    /** "capsule", "r12" (corner radius in dp) or "none". */
    private fun shapeRadius(shape: Shape?): String =
        when (shape) {
            null -> "none"
            StyleMetrics.Capsule -> "capsule"
            else -> {
                val corners = shape as CornerBasedShape
                val radius = corners.topStart.toPx(Size(1000f, 1000f), Density(1f))
                assertEquals(radius, corners.bottomEnd.toPx(Size(1000f, 1000f), Density(1f)))
                "r${radius.toInt()}"
            }
        }

    private fun Dp.n() = value

    private fun Color?.h() = this?.hex() ?: "none"

    private fun FontWeight.n() = weight

    /** The values a table below pins, by name. */
    private fun table(
        style: ClearlistStyle,
        dark: Boolean = false,
    ): Map<String, Any?> {
        val m = ClearlistTokens.of(style, dark).metrics
        return linkedMapOf(
            "radii" to listOf(m.cardRadius.n(), m.fieldRadius.n(), m.chipRadius.n(), m.controlRadius.n()),
            "capitalHeaders" to m.capitalHeaders,
            "systemTabBar" to m.usesSystemTabBar,
            "card" to listOf(shapeRadius(m.card.shape), m.card.fill.h(), m.card.accentWashAlpha, m.card.border.h()),
            "chip" to
                listOf(
                    shapeRadius(m.chip.shape),
                    m.chip.horizontalPadding.n(),
                    m.chip.verticalPadding.n(),
                    m.chip.fill.h(),
                    m.chip.border.h(),
                ),
            "accentButton" to listOf(shapeRadius(m.accentButton.shape), m.accentButton.verticalPadding.n(), m.accentButton.text.size),
            "addBar" to
                listOf(
                    m.addBar.height.n(),
                    shapeRadius(m.addBar.shape),
                    m.addBar.fill.h(),
                    m.addBar.topRule.h(),
                    m.addBar.border.h(),
                    m.addBar.outerHorizontalPadding.n(),
                    m.addBar.innerLeadingPadding.n(),
                    m.addBar.innerTrailingPadding.n(),
                    m.addBar.text.size,
                    m.addBar.micFilled,
                    m.addBar.micFillIsListColor,
                    m.addBar.micSize.n(),
                    shapeRadius(m.addBar.micShape),
                ),
            "home" to
                listOf(
                    m.home.header.name,
                    m.home.toolbarTitle?.let { it.size to it.weight.n() },
                    m.home.sideInset.n(),
                    m.home.groupedList,
                    m.home.sectionTitleTop.n(),
                    m.home.sectionTitleBottom.n(),
                    m.home.rowMinHeight.n(),
                    m.home.rowHorizontalPadding.n(),
                    m.home.rowVerticalPadding.n(),
                    m.home.rowGap.n(),
                    m.home.markerSize.n(),
                    m.home.name.size to
                        m.home.name.weight
                            .n(),
                    m.home.count?.size,
                    m.home.newListInTabBar,
                ),
            "listDetail" to
                listOf(
                    m.listDetail.header.name,
                    m.listDetail.title?.let { Triple(it.size, it.weight.n(), it.tracking) },
                    m.listDetail.titleInListColor,
                    m.listDetail.headerHorizontalPadding.n(),
                    m.listDetail.headerTopPadding.n(),
                    m.listDetail.headerBottomPadding.n(),
                    m.listDetail.background.name,
                    m.listDetail.rowSideInset.n(),
                    m.listDetail.sectionTitleInset.n(),
                    m.listDetail.rowSeparators,
                    m.listDetail.groupedCardInset?.n(),
                ),
            "itemRow" to
                listOf(
                    m.itemRow.minHeight.n(),
                    m.itemRow.spacing.n(),
                    m.itemRow.emojiSize,
                    m.itemRow.name.size to
                        m.itemRow.name.weight
                            .n(),
                    m.itemRow.quantity.size to m.itemRow.quantity.number,
                ),
            "checkbox" to
                listOf(
                    m.checkbox.size.n(),
                    m.checkbox.cornerRadius?.n(),
                    m.checkbox.uncheckedStrokeAlpha,
                    m.checkbox.strokeWidth.n(),
                    m.checkbox.checkmark.h(),
                ),
            "tabBar" to
                listOf(
                    m.tabBar.kind.name,
                    m.tabBar.horizontalPadding.n(),
                    m.tabBar.verticalPadding.n(),
                    m.tabBar.tab.size,
                    m.tabBar.tab.weight
                        .n(),
                    m.tabBar.selectedTabWeight.n(),
                    m.tabBar.tabHeight.n(),
                    m.tabBar.tabSpacing.n(),
                    m.tabBar.tabIcons,
                    m.tabBar.newList?.let { it.size to it.weight.n() },
                    m.tabBar.newListHeight.n(),
                    m.tabBar.trackPadding.n(),
                    m.tabBar.trackHeight.n(),
                    shapeRadius(m.tabBar.trackShape),
                    shapeRadius(m.tabBar.selectionShape),
                ),
            "sectionTitle" to
                listOf(
                    m.sectionTitle.text.size,
                    m.sectionTitle.text.weight
                        .n(),
                    m.sectionTitle.text.tracking,
                    m.sectionTitle.uppercase,
                    m.sectionTitle.rule.h(),
                    m.sectionTitle.ruleGap.n(),
                ),
            "listMarker" to listOf(m.listMarker.kind.name, m.listMarker.tileCornerFactor),
            "iconButton" to listOf(m.iconButton.tint.h(), m.iconButton.backing.h()),
        )
    }

    private fun assertTable(
        style: ClearlistStyle,
        expected: Map<String, Any?>,
    ) {
        val actual = table(style)
        for ((key, value) in expected) assertEquals("${style.raw} $key", value, actual[key])
        assertEquals(expected.keys, actual.keys)
    }

    @Test
    fun `native layout`() =
        assertTable(
            ClearlistStyle.NATIVE,
            mapOf(
                "radii" to listOf(12f, 24f, 16f, 14f),
                "capitalHeaders" to true,
                "systemTabBar" to true,
                "card" to listOf("r12", "#FFFFFF", 0f, "none"),
                "chip" to listOf("capsule", 14f, 8f, "#F2F2F7", "none"),
                "accentButton" to listOf("r28", 16f, 17f),
                "addBar" to listOf(48f, "capsule", "#F2F2F7", "none", "none", 16f, 12f, 6f, 16f, false, false, 44f, "r22"),
                "home" to
                    listOf("LARGE_TITLE_SUMMARY", null, 16f, true, 14f, 6f, 56f, 0f, 0f, 0f, 30f, 17f to 400, 17f, false),
                "listDetail" to
                    listOf("TITLE_AND_SUMMARY", Triple(30f, 700, -0.3f), true, 20f, 4f, 8f, "PLAIN", 20f, 20f, true, null),
                "itemRow" to listOf(48f, 12f, 20f, 17f to 400, 13f to false),
                "checkbox" to listOf(22f, null, 0.55f, 1.6f, "#FFFFFF"),
                "tabBar" to listOf("SYSTEM", 0f, 0f, 0f, 400, 400, 0f, 0f, true, null, 0f, 0f, 0f, "none", "none"),
                "sectionTitle" to listOf(13f, 400, 0.3f, true, "none", 0f),
                "listMarker" to listOf("TILE", 0.27f),
                "iconButton" to listOf("#5856D6", "#FFFFFF"),
            ),
        )

    @Test
    fun `ledger layout`() =
        assertTable(
            ClearlistStyle.LEDGER,
            mapOf(
                "radii" to listOf(0f, 0f, 0f, 0f),
                "capitalHeaders" to true,
                "systemTabBar" to false,
                "card" to listOf("r0", "#FFFFFF", 0f, "#E4E4E2"),
                "chip" to listOf("capsule", 14f, 8f, "#F2F2F0", "#E4E4E2"),
                "accentButton" to listOf("r28", 16f, 17f),
                "addBar" to listOf(52f, "capsule", "none", "#111111", "none", 24f, 0f, 0f, 16f, false, false, 44f, "r22"),
                "home" to
                    listOf("BIG_COUNT", 15f to 600, 24f, false, 20f, 0f, 0f, 0f, 14f, 0f, 0f, 19f to 500, 19f, true),
                "listDetail" to
                    listOf("TITLE_AND_PEOPLE", Triple(30f, 500, -0.5f), false, 24f, 12f, 4f, "CANVAS", 24f, 24f, true, null),
                "itemRow" to listOf(52f, 12f, 20f, 17f to 400, 13f to false),
                "checkbox" to listOf(20f, 2f, 1f, 1.5f, "#FFFFFF"),
                "tabBar" to listOf("LEDGER", 24f, 6f, 15f, 400, 500, 0f, 24f, false, 15f to 500, 48f, 0f, 0f, "none", "none"),
                "sectionTitle" to listOf(12f, 500, 1.2f, true, "#111111", 8f),
                "listMarker" to listOf("NONE", 0.27f),
                "iconButton" to listOf("#5E5E5E", "none"),
            ),
        )

    @Test
    fun `tint layout`() =
        assertTable(
            ClearlistStyle.TINT,
            mapOf(
                "radii" to listOf(16f, 27f, 16f, 14f),
                "capitalHeaders" to false,
                "systemTabBar" to false,
                "card" to listOf("r16", "#F4F4F6", 0.12f, "none"),
                "chip" to listOf("capsule", 14f, 8f, "#F4F4F6", "none"),
                "accentButton" to listOf("r28", 16f, 17f),
                "addBar" to listOf(54f, "capsule", "#F4F4F6", "none", "none", 16f, 12f, 6f, 16f, true, true, 44f, "r22"),
                "home" to
                    listOf("BRAND_TITLE", null, 16f, false, 14f, 6f, 0f, 16f, 14f, 5f, 40f, 17f to 600, null, true),
                "listDetail" to
                    listOf("MARKER_AND_TITLE", Triple(28f, 700, -0.5f), false, 20f, 4f, 20f, "LIST_WASH", 16f, 16f, true, null),
                "itemRow" to listOf(50f, 12f, 20f, 17f to 400, 13f to false),
                "checkbox" to listOf(22f, null, 0.55f, 1.6f, "#FFFFFF"),
                "tabBar" to listOf("TINT", 16f, 8f, 14f, 500, 600, 40f, 32f, true, 16f to 600, 52f, 0f, 0f, "none", "none"),
                "sectionTitle" to listOf(13f, 600, 0f, false, "none", 0f),
                "listMarker" to listOf("TILE", 0.3f),
                "iconButton" to listOf("#62626C", "none"),
            ),
        )

    @Test
    fun `soft layout`() =
        assertTable(
            ClearlistStyle.SOFT,
            mapOf(
                "radii" to listOf(18f, 28f, 17f, 14f),
                "capitalHeaders" to false,
                "systemTabBar" to false,
                "card" to listOf("r18", "#FFFFFF", 0f, "none"),
                "chip" to listOf("capsule", 14f, 8f, "#FFFFFF", "none"),
                "accentButton" to listOf("r28", 16f, 17f),
                "addBar" to listOf(56f, "capsule", "#FFFFFF", "none", "none", 20f, 12f, 6f, 16f, true, false, 44f, "r22"),
                "home" to
                    listOf("GREETING", null, 20f, false, 14f, 6f, 0f, 18f, 16f, 0f, 10f, 17f to 600, null, true),
                "listDetail" to
                    listOf("PROGRESS_AND_TITLE", Triple(28f, 700, -0.5f), false, 20f, 8f, 4f, "CANVAS", 36f, 24f, false, 20f),
                "itemRow" to listOf(50f, 12f, 20f, 16f to 400, 13f to false),
                "checkbox" to listOf(22f, null, 0.55f, 1.6f, "#FFFFFF"),
                "tabBar" to
                    listOf("SOFT", 20f, 6f, 15f, 400, 600, 0f, 0f, false, 22f to 600, 56f, 4f, 56f, "capsule", "capsule"),
                "sectionTitle" to listOf(13f, 600, 0f, false, "none", 0f),
                "listMarker" to listOf("DOT", 0.27f),
                "iconButton" to listOf("#1E1E24", "#FFFFFF"),
            ),
        )

    @Test
    fun `compact layout`() =
        assertTable(
            ClearlistStyle.COMPACT,
            mapOf(
                "radii" to listOf(10f, 12f, 8f, 12f),
                "capitalHeaders" to true,
                "systemTabBar" to false,
                "card" to listOf("r10", "#FFFFFF", 0f, "#E2E2E7"),
                "chip" to listOf("r8", 10f, 6f, "#ECECF0", "none"),
                "accentButton" to listOf("r10", 16f, 17f),
                "addBar" to listOf(52f, "r12", "#FFFFFF", "none", "#E2E2E7", 16f, 12f, 6f, 15f, true, false, 40f, "r9"),
                "home" to
                    listOf("QUICK_ADD", 22f to 700, 8f, false, 14f, 6f, 48f, 12f, 0f, 0f, 8f, 15f to 600, 13f, false),
                "listDetail" to
                    listOf("PEOPLE_AND_PROGRESS", null, false, 20f, 6f, 4f, "CANVAS", 20f, 20f, false, null),
                "itemRow" to listOf(44f, 10f, 17f, 15f to 500, 12f to true),
                "checkbox" to listOf(20f, 5f, 0.55f, 1.6f, "#FFFFFF"),
                "tabBar" to
                    listOf("COMPACT", 16f, 6f, 14f, 600, 600, 44f, 0f, true, null, 0f, 4f, 0f, "r14", "r10"),
                "sectionTitle" to listOf(12f, 600, 0.4f, true, "none", 0f),
                "listMarker" to listOf("SQUARE", 0.27f),
                "iconButton" to listOf("#55555E", "none"),
            ),
        )

    @Test
    fun `dark mode changes colours, never layout`() {
        for (style in ClearlistStyle.entries) {
            val light = ClearlistTokens.of(style, false).metrics
            val dark = ClearlistTokens.of(style, true).metrics
            assertEquals(light.addBar.height, dark.addBar.height)
            assertEquals(light.home, dark.home)
            assertEquals(light.listDetail, dark.listDetail)
            assertEquals(light.itemRow, dark.itemRow)
            assertEquals(light.tabBar, dark.tabBar)
        }
        // Ledger's checkmark is its button text, which flips in dark mode.
        assertEquals(
            "#111111",
            ClearlistTokens
                .of(ClearlistStyle.LEDGER, true)
                .metrics.checkbox.checkmark
                .hex(),
        )
    }
}
