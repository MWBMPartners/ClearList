package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.tiles.QuickSettingsTiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Quick Settings tiles (docs/widgets/DESIGN.md W23): the label, the subtitle (null while locked, W13 and W25), unavailable
 * with no list, and the link a tap sends.
 */
@RunWith(AndroidJUnit4::class)
class QuickSettingsTilesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val groceries = WidgetListSnapshot.SAMPLE.copy(id = "11111111-1111-4111-8111-111111111111", isReadOnly = false)
    private val chores =
        groceries.copy(
            id = "22222222-2222-4222-8222-222222222222",
            name = "Chores",
            isPinned = false,
            listType = "todo",
            items = listOf(item("a")),
        )

    private fun item(id: String) = WidgetItemSnapshot(id, id, "", 1.0, "each", isChecked = false)

    private fun data(
        vararg lists: WidgetListSnapshot,
        grocery: String = groceries.id,
    ) = WidgetData(lists.toList(), grocery)

    @Test
    fun `add item names the list and links to its add bar`() {
        val tile = QuickSettingsTiles.add(data(groceries, chores), locked = false, label = "Add Item", noList = "Open ClearList")
        assertEquals("Add Item", tile.label)
        assertEquals("Groceries", tile.subtitle)
        assertTrue(tile.available)
        assertEquals("clearlist://add?list=${groceries.id}", tile.link)
    }

    @Test
    fun `start shopping names the grocery list and links to shopping`() {
        val tile = QuickSettingsTiles.shop(data(chores, groceries), locked = false, label = "Start Shopping", noList = "Open ClearList")
        assertEquals("Start Shopping", tile.label)
        assertEquals("Groceries", tile.subtitle)
        assertEquals("clearlist://shop?list=${groceries.id}", tile.link)
    }

    @Test
    fun `a locked device shows no list name`() {
        val add = QuickSettingsTiles.add(data(groceries), locked = true, label = "Add Item", noList = "Open ClearList")
        val shop = QuickSettingsTiles.shop(data(groceries), locked = true, label = "Start Shopping", noList = "Open ClearList")
        assertNull(add.subtitle)
        assertNull(shop.subtitle)
        // Still works: a tap asks to unlock first.
        assertTrue(add.available && shop.available)
        val noList = QuickSettingsTiles.add(WidgetData.EMPTY, locked = true, label = "Add Item", noList = "Open ClearList")
        assertNull(noList.subtitle)
    }

    @Test
    fun `with no list a tile is unavailable and says to open the app`() {
        val add = QuickSettingsTiles.add(WidgetData.EMPTY, locked = false, label = "Add Item", noList = "Open ClearList")
        assertFalse(add.available)
        assertEquals("Open ClearList", add.subtitle)
        assertNull(add.link)
        // View-only lists are never offered; no grocery list means no shopping.
        val viewOnly = groceries.copy(isReadOnly = true)
        assertFalse(QuickSettingsTiles.add(data(viewOnly), false, "Add Item", "Open ClearList").available)
        assertFalse(QuickSettingsTiles.shop(data(chores, grocery = ""), false, "Start Shopping", "Open ClearList").available)
    }

    @Test
    fun `a tap sends the link to the app alone`() {
        val intent = QuickSettingsTiles.intent(context, "clearlist://add?list=${groceries.id}")
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("clearlist://add?list=${groceries.id}", intent.dataString)
        assertEquals(context.packageName, intent.`package`)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `both tiles are declared with the system permission and their icons resolve`() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        for (name in listOf(".tiles.AddItemTileService", ".tiles.StartShoppingTileService")) {
            val declaration = manifest.substringAfter("android:name=\"$name\"").substringBefore("</service>")
            assertTrue(name, declaration.contains("android.permission.BIND_QUICK_SETTINGS_TILE"))
            assertTrue(name, declaration.contains("android.service.quicksettings.action.QS_TILE"))
        }
        for (icon in listOf(R.drawable.ic_qs_add, R.drawable.ic_qs_cart)) assertNotNull(context.resources.getDrawable(icon, null))
    }
}
