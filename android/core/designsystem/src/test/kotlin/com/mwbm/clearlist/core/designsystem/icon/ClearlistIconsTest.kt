package com.mwbm.clearlist.core.designsystem.icon

import android.content.Context
import android.graphics.drawable.VectorDrawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.ListIcon
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.iosSource
import com.mwbm.clearlist.core.model.ListType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** SF Symbol names → Android drawables (inventory §3.12; tools/generate_icons.py). */
@RunWith(AndroidJUnit4::class)
class ClearlistIconsTest {
    /** Port of ListIconTests `everyIconExists`: every icon a list can show has a drawable. */
    @Test
    fun `every icon a list can show exists`() {
        val names = ListIcon.byEmoji.values.toSet() + ListType.entries.map { ListIcon.fallback(it) } + ListKind.all.map { it.symbol }
        val missing = names.filter { ClearlistIcons.forSymbol(it) == null }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `list kinds keep distinct icons`() {
        // iOS ListKindTests `everyKindIsDistinct` gives each kind its own symbol; Android keeps them apart too.
        val drawables = ListKind.all.map { ClearlistIcons.forSymbol(it.symbol) }
        assertEquals(ListKind.all.size, drawables.toSet().size)
    }

    @Test
    fun `a list's icon is its kind's, else its emoji's, else its type's`() {
        assertEquals(R.drawable.ic_sym_shopping_cart, ClearlistIcons.forList("🛒", ListType.GENERAL))
        assertEquals(R.drawable.ic_sym_favorite, ClearlistIcons.forList("❤️", ListType.TODO))
        assertEquals(R.drawable.ic_sym_favorite, ClearlistIcons.forList("💕", ListType.TODO))
        assertEquals(R.drawable.ic_sym_luggage, ClearlistIcons.forList("🦄", ListType.PACKING))
        assertEquals(R.drawable.ic_sym_assignment, ClearlistIcons.forList("", ListType.GENERAL))
    }

    /**
     * Every SF Symbol an iOS screen names directly (`systemName:`, `systemImage:`, `systemImageName:`, `icon:`)
     * has a drawable or a stated reason it has none, so a symbol added on iOS fails here until Android maps it.
     */
    @Test
    fun `every symbol the iOS screens name is drawn`() {
        val pattern = Regex("""(?:systemName|systemImage|systemImageName|icon):\s*"([a-z0-9.]+)"""")
        val named =
            listOf("Clearlist", "ClearlistWidget", "ClearlistShare")
                .flatMap { target -> iosSource("$target/").walk().filter { it.extension == "swift" }.toList() }
                .flatMap { file -> pattern.findAll(file.readText()).map { it.groupValues[1] }.toList() }
                .toSet()
        assertTrue("found only ${named.size} symbols", named.size > 100)
        val unmapped = named.filter { ClearlistIcons.forSymbol(it) == null && it !in ClearlistIcons.notDrawn }
        assertEquals(emptyList<String>(), unmapped.sorted())
    }

    @Test
    fun `the apple logo isn't drawn, as sign in with apple is iPhone-only`() {
        assertNull(ClearlistIcons.forSymbol("apple.logo"))
        assertTrue(ClearlistIcons.notDrawn.getValue("apple.logo").contains("Sign in with Apple"))
        // 266 with M7's, 270 with M8's two (arrow.left.arrow.right, repeat) and M9c's two (hand.thumbsup, hand.thumbsup.fill),
        // 275 with M9b's five (bus.fill, ferry.fill, bed.double.fill, ticket.fill, calendar.badge.plus), 276 with M9a's one
        // (arrow.triangle.turn.up.right.diamond.fill), 277 with M9.10's None capsule and menu entry (minus.circle),
        // 278 with the AI trip itineraries' exclamationmark.circle, 280 with the Smart Inbox capture menu's folder and
        // doc.viewfinder (S2-07), 285 with the list groups' five (arrow.uturn.backward.circle, clock.badge.checkmark,
        // folder.badge.plus, folder.badge.minus, rectangle.badge.plus), 292 with V2 Home's seven (house.fill, eye.slash,
        // clock.badge.exclamationmark, checkmark.seal, moon.zzz, questionmark.circle, slider.horizontal.below.rectangle),
        // 293 with V2 projects' Add Link (link.badge.plus), then cooking's and recipes' own (book.closed is in both), and
        // applewatch, checkmark.square.fill and square, which the iOS screens now name, and 310 with Ask ClearList's two.
        // 314 with V2 lists' four: tray.full, arrow.right.square, line.3.horizontal.decrease.circle and text.badge.checkmark.
        // 315 with the Receipts section's receipt.
        assertEquals(315, ClearlistIcons.symbols.size)
    }

    @Test
    fun `every drawable inflates`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (symbol in ClearlistIcons.symbols) {
            val drawable = context.getDrawable(ClearlistIcons.forSymbol(symbol)!!)
            assertNotNull(symbol, drawable)
            assertTrue(symbol, drawable is VectorDrawable)
            assertEquals(symbol, 24f * context.resources.displayMetrics.density, drawable!!.intrinsicWidth.toFloat(), 1f)
        }
    }
}
