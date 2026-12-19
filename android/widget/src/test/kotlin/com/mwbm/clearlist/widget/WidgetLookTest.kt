package com.mwbm.clearlist.widget

import android.content.Context
import android.os.Build
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistColors
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ListColors
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.theme.LookStyle
import com.mwbm.clearlist.widget.theme.TypefaceKind
import com.mwbm.clearlist.widget.theme.WidgetLook
import com.mwbm.clearlist.widget.theme.WidgetMetrics
import com.mwbm.clearlist.widget.theme.WidgetPalette
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
import com.mwbm.clearlist.widget.theme.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * How a widget's look is decided and drawn (docs/widgets/DESIGN.md W3, W4, W8 and §3): the choice and the app's style give
 * the look, each look's roles are its tokens, and a placed widget with no choice reads as Match App.
 */
@RunWith(AndroidJUnit4::class)
class WidgetLookTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `Match App takes the app's style, and unknown is Native`() {
        for (style in ClearlistStyle.entries) {
            val look = WidgetStyleResolver.look(WidgetStyleChoice.MATCH_APP, style.raw)
            assertEquals(style.name, look.style.name)
        }
        assertEquals(LookStyle.NATIVE, WidgetStyleResolver.look(WidgetStyleChoice.MATCH_APP, "sparkle").style)
        assertEquals(LookStyle.NATIVE, WidgetStyleResolver.look(WidgetStyleChoice.MATCH_APP, null).style)
    }

    @Test
    fun `a fixed style ignores the app's`() {
        assertEquals(LookStyle.LEDGER, WidgetStyleResolver.look(WidgetStyleChoice.LEDGER, "soft").style)
        assertEquals(LookStyle.TINT, WidgetStyleResolver.look(WidgetStyleChoice.TINT, "native").style)
    }

    @Test
    fun `Material You stays itself from Android 12 and is Native below`() {
        assertEquals(LookStyle.MATERIAL_YOU, WidgetStyleResolver.look(WidgetStyleChoice.MATERIAL_YOU, "tint", Build.VERSION_CODES.S).style)
        assertEquals(LookStyle.NATIVE, WidgetStyleResolver.look(WidgetStyleChoice.MATERIAL_YOU, "tint", Build.VERSION_CODES.R).style)
    }

    @Test
    fun `Android always fills, and Ledger's and Compact's counts are monospace`() {
        for (choice in WidgetStyleChoice.entries) {
            val look = WidgetStyleResolver.look(choice, "native")
            assertTrue(look.fills)
            val mono = look.style == LookStyle.LEDGER || look.style == LookStyle.COMPACT
            assertEquals(if (mono) TypefaceKind.MONO_COUNTS else TypefaceKind.SANS, look.typeface)
        }
    }

    @Test
    fun `a saved choice reads back, and none or an unknown one is Match App`() {
        for (choice in WidgetStyleChoice.entries) assertEquals(choice, WidgetStyleChoice.fromRaw(choice.raw))
        assertEquals(WidgetStyleChoice.MATCH_APP, WidgetStyleChoice.fromRaw(null))
        assertEquals(WidgetStyleChoice.MATCH_APP, WidgetStyleChoice.fromRaw("holographic"))
        assertEquals("matchApp", WidgetStyleChoice.MATCH_APP.raw)
        assertEquals("materialYou", WidgetStyleChoice.MATERIAL_YOU.raw)
    }

    @Test
    fun `Native keeps the container it always had, and each style's container is its token`() {
        val teal = "#2DD4BF"
        val native = WidgetPalette.of(LookStyle.NATIVE, teal)
        assertEquals(
            androidx.compose.ui.graphics
                .Color(0xFFEFEFF0),
            native.container.resolve(light()),
        )
        assertEquals(
            androidx.compose.ui.graphics
                .Color(0xFF1C1C1F),
            native.container.resolve(dark()),
        )
        for (style in listOf(ClearlistStyle.LEDGER, ClearlistStyle.SOFT, ClearlistStyle.COMPACT)) {
            val palette = WidgetPalette.of(LookStyle.valueOf(style.name), teal)
            val expected =
                ClearlistColors.of(style, false).let { if (style == ClearlistStyle.COMPACT) it.surface else it.canvas }
            assertEquals(style.name, expected, palette.container.resolve(light()))
        }
        // Tint washes the widget in its list's colour, and its text is white.
        val tint = WidgetPalette.of(LookStyle.TINT, teal)
        assertEquals(ListColors.widgetFill(teal, false), tint.container.resolve(light()))
        assertEquals(ListColors.widgetFill(teal, true), tint.container.resolve(dark()))
        assertEquals(androidx.compose.ui.graphics.Color.White, tint.text.resolve(light()))
    }

    @Test
    fun `each style's roles follow the design`() {
        val teal = "#2DD4BF"
        val native = WidgetPalette.of(LookStyle.NATIVE, teal)
        val ledger = WidgetPalette.of(LookStyle.LEDGER, teal)
        val tint = WidgetPalette.of(LookStyle.TINT, teal)
        val soft = WidgetPalette.of(LookStyle.SOFT, teal)
        val compact = WidgetPalette.of(LookStyle.COMPACT, teal)
        // The list marker: Native and Compact draw a dot, the others none.
        assertTrue(native.marker != null && compact.marker != null)
        assertNull(ledger.marker)
        assertNull(tint.marker)
        assertNull(soft.marker)
        // Header rule: Native, Ledger, Compact; row separators: Ledger and Compact.
        assertTrue(native.headerRule != null && ledger.headerRule != null && compact.headerRule != null)
        assertNull(tint.headerRule)
        assertNull(soft.headerRule)
        assertNull(native.rowSeparator)
        assertTrue(ledger.rowSeparator != null && compact.rowSeparator != null)
        // Soft sits its rows on a panel and draws its ring in the pastel.
        assertTrue(soft.panel != null)
        assertEquals(ListColors.pastel(teal, false), soft.ringProgress.resolve(light()))
        assertEquals(ListColors.pastel(teal, true), soft.ringProgress.resolve(dark()))
        // Ledger's ring is its ink, not the list's colour.
        assertEquals(ClearlistColors.of(ClearlistStyle.LEDGER, false).text, ledger.ringProgress.resolve(light()))
        // Native's ring is the list's base.
        assertEquals(ListColors.of(teal, ClearlistStyle.NATIVE, false).base, native.ringProgress.resolve(light()))
        assertEquals(ListColors.of(teal, ClearlistStyle.NATIVE, true).base, native.ringProgress.resolve(dark()))
        // Tint's secondary text is white at 0.85.
        assertEquals(0.85f, tint.textSecondary.resolve(light()).alpha, 0.001f)
    }

    @Test
    fun `sizes follow the design, and Compact is denser`() {
        val native = WidgetMetrics.of(LookStyle.NATIVE)
        val compact = WidgetMetrics.of(LookStyle.COMPACT)
        assertEquals(82f, native.ringPoints)
        assertEquals(76f, compact.ringPoints)
        assertEquals(4, native.mediumRows)
        assertEquals(5, compact.mediumRows)
        assertEquals(8, native.largeRows)
        assertEquals(12, compact.largeRows)
        assertEquals(
            listOf(7f, 1.5f, 8f, 9f, 5f),
            listOf(
                LookStyle.NATIVE,
                LookStyle.LEDGER,
                LookStyle.TINT,
                LookStyle.SOFT,
                LookStyle.COMPACT,
            ).map { WidgetMetrics.of(it).ringStroke },
        )
        assertFalse(WidgetMetrics.of(LookStyle.LEDGER).roundCaps)
        assertTrue(WidgetMetrics.of(LookStyle.LEDGER).rowSeparators)
    }

    @Test
    fun `Material You is Native in layout and density`() {
        assertEquals(WidgetMetrics.of(LookStyle.NATIVE), WidgetMetrics.of(LookStyle.MATERIAL_YOU))
        assertNotEquals(WidgetMetrics.of(LookStyle.COMPACT), WidgetMetrics.of(LookStyle.MATERIAL_YOU))
    }

    private val sample = WidgetListSnapshot.SAMPLE.copy(isReadOnly = false)
    private val now = Instant.parse("2026-10-30T09:41:00Z")

    @Test
    fun `Compact shows five rows in the medium widget and twelve in the large`() =
        runGlanceAppWidgetUnitTest {
            val many = (1..14).map { sample.items.first().copy(id = "i$it", name = "Thing $it", isChecked = false) }
            val data = WidgetData(listOf(sample.copy(items = many)), groceryId = "")
            val compact = WidgetLook(LookStyle.COMPACT, fills = true, typeface = TypefaceKind.MONO_COUNTS)
            setContext(context)
            setAppWidgetSize(DpSize(364.dp, 170.dp))
            provideComposable { WidgetBody(data, null, now, compact) }
            onNode(hasText("Thing 5")).assertExists()
            onNode(hasText("Thing 6")).assertDoesNotExist()
        }

    @Test
    fun `Compact shows all twelve rows in the large widget, rules between them`() =
        runGlanceAppWidgetUnitTest {
            val many = (1..14).map { sample.items.first().copy(id = "i$it", name = "Thing $it", isChecked = false) }
            val data = WidgetData(listOf(sample.copy(items = many)), groceryId = "")
            val compact = WidgetLook(LookStyle.COMPACT, fills = true, typeface = TypefaceKind.MONO_COUNTS)
            setContext(context)
            setAppWidgetSize(DpSize(364.dp, 382.dp))
            provideComposable { WidgetBody(data, null, now, compact) }
            onNode(hasText("Thing 12")).assertExists()
            onNode(hasText("Thing 13")).assertDoesNotExist()
        }

    @Test
    fun `Native keeps eight rows in the large widget`() =
        runGlanceAppWidgetUnitTest {
            val many = (1..14).map { sample.items.first().copy(id = "i$it", name = "Thing $it", isChecked = false) }
            val data = WidgetData(listOf(sample.copy(items = many)), groceryId = "")
            setContext(context)
            setAppWidgetSize(DpSize(364.dp, 382.dp))
            provideComposable { WidgetBody(data, null, now) }
            onNode(hasText("Thing 8")).assertExists()
            onNode(hasText("Thing 9")).assertDoesNotExist()
        }

    @Test
    fun `Native keeps four medium rows`() =
        runGlanceAppWidgetUnitTest {
            val many = (1..14).map { sample.items.first().copy(id = "i$it", name = "Thing $it", isChecked = false) }
            val data = WidgetData(listOf(sample.copy(items = many)), groceryId = "")
            setContext(context)
            setAppWidgetSize(DpSize(364.dp, 170.dp))
            provideComposable { WidgetBody(data, null, now) }
            onNode(hasText("Thing 4")).assertExists()
            onNode(hasText("Thing 5")).assertDoesNotExist()
        }

    private fun light(): Context = context

    private fun dark(): Context =
        context.createConfigurationContext(
            android.content.res.Configuration(context.resources.configuration).apply {
                uiMode =
                    (
                        uiMode and
                            android.content.res.Configuration.UI_MODE_NIGHT_MASK
                                .inv()
                    ) or
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
            },
        )
}
