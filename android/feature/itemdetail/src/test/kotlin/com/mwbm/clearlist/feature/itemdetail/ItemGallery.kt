package com.mwbm.clearlist.feature.itemdetail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import coil3.ImageLoader
import coil3.request.allowHardware
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ItemStats
import com.mwbm.clearlist.core.featureslogic.ListAssignments
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

/**
 * What the iOS style gallery opens Item Details on (ios/Clearlist/UtilitiesStyleGallery.swift, `-ClearlistGallery
 * item`): "The play that goes wrong", the first item of "Things to do with the LOML", as the iOS captures in
 * docs/ios-reference/components/item-*.png show it. Plus a filled-in grocery item for the states the gallery doesn't
 * seed: an emoji, amount, price, notes, a photo, who added and collected it, and its receipts.
 */
object ItemGallery {
    val NOW: Instant = Instant.parse("2026-10-28T09:41:00Z")
    val ZONE: ZoneId = ZoneId.of("Europe/London")

    /** tools/ios_gallery_due.patch's due dates, from the gallery's morning: tomorrow at 9, today at 8 (overdue) and 19:30. */
    val TOMORROW_AT_NINE: Instant = Instant.parse("2026-10-29T09:00:00Z")
    val TODAY_AT_EIGHT: Instant = Instant.parse("2026-10-28T08:00:00Z")
    val TONIGHT: Instant = Instant.parse("2026-10-28T19:30:00Z")

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    val loml =
        ClearList(
            id = id(2),
            name = "Things to do with the LOML",
            listType = ListType.TODO,
            emoji = "❤️",
            accentColorHex = "#FF2D55",
            createdAt = NOW,
            updatedAt = NOW.minusSeconds(47 * 60),
        )

    /** The gallery adds it first of eight, a minute apart, 47 minutes before the capture. */
    val play = ListItem(id = id(20), name = "The play that goes wrong", sortOrder = 0, createdAt = NOW.minusSeconds((47 + 8) * 60L))

    val groceries =
        ClearList(
            id = id(1),
            name = "Groceries",
            listType = ListType.GROCERY,
            emoji = "🛒",
            accentColorHex = "#34C759",
            isSharedRemotely = true,
            sharedAccountScope = "me",
            shareRole = ShareRole.EDITOR,
            createdAt = NOW,
            updatedAt = NOW,
        )

    /** iOS's own preview item (ViewsItemDetailSheet.swift:649-661), on a shared list: added by Aleesha, collected. */
    val cheese =
        ListItem(
            id = id(30),
            name = "Cheddar Cheese",
            emoji = "🧀",
            quantity = 2.0,
            unit = "each",
            category = AisleCategory.DAIRY,
            notes = "Get the mature kind",
            estimatedPrice = 4.5,
            isChecked = true,
            checkedBy = "Aleesha",
            checkedAt = NOW.minusSeconds(20 * 60),
            addedBy = "Aleesha",
            createdAt = NOW.minusSeconds(3 * 86_400L),
        )

    val cheeseStats =
        ItemStats(
            name = "cheddar cheese",
            emoji = "🧀",
            averagePrice = 4.12,
            minPrice = 3.75,
            maxPrice = 4.5,
            purchaseCount = 6,
            totalSpend = 24.72,
            averageDaysBetween = 9.6,
            averageQuantity = 1.0,
            cheapestStore = "Aldi",
        )

    /**
     * The gallery's "Example" list given out in a household of Sam and Jo (tools/ios_gallery_assign.patch), and Item
     * Details on its "Order the cake", which is Sam's.
     */
    val example =
        ClearList(
            id = id(3),
            name = "Example",
            listType = ListType.GENERAL,
            emoji = "💼",
            accentColorHex = "#007AFF",
            createdAt = NOW,
            updatedAt = NOW.minusSeconds(180 * 86_400L),
        )
    val cake =
        ListItem(
            id = id(71),
            name = "Order the cake",
            category = AisleCategory.BAKERY,
            sortOrder = 1,
            assignedTo = "Sam",
            createdAt = NOW.minusSeconds(180 * 86_400L + 3 * 60),
        )
    val you = AssignablePerson("You", null, ListAssignments.YOU_COLOR, isMe = true)
    val sam = AssignablePerson("Sam", null, "#FF6B6B")
    val jo = AssignablePerson("Jo", null, "#2DD4BF")
    val household: List<AssignablePerson> = listOf(you, sam, jo)

    fun state(
        list: ClearList,
        item: ListItem,
        remembered: Map<String, String> = emptyMap(),
        photo: ItemPhotoImage? = null,
        stats: ItemStats? = null,
        people: List<AssignablePerson> = emptyList(),
    ): ItemDetailState =
        ItemDetailState(
            loaded = true,
            list = list,
            item = item,
            isGone = false,
            photo = photo,
            rememberedEmoji = remembered,
            stats = stats,
            currencyCode = "GBP",
            people = people,
        )

    /** A photo of a shelf: warm to cool, with a few "packs" on it, as a JPEG. */
    fun photo(): ItemPhotoImage {
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawPaint(
            Paint().apply {
                shader = LinearGradient(0f, 0f, 1600f, 1200f, 0xFFF4C27A.toInt(), 0xFF5B7DB1.toInt(), Shader.TileMode.CLAMP)
            },
        )
        val pack = Paint().apply { color = 0xFFFFE08A.toInt() }
        val label = Paint().apply { color = 0xFF2E6B3A.toInt() }
        for (n in 0 until 4) {
            val left = 160f + n * 340f
            canvas.drawRect(left, 420f, left + 260f, 900f, pack)
            canvas.drawRect(left, 560f, left + 260f, 700f, label)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return ItemPhotoImage(out.toByteArray())
    }

    /** Coil, loading and decoding where it's asked, so a photo is drawn by the time the test looks. */
    fun immediateLoader(context: Context): ImageLoader =
        ImageLoader
            .Builder(context)
            .coroutineContext(EmptyCoroutineContext)
            .allowHardware(false)
            .build()
}

/** The screen behind the sheet: the iPhone's status bar (62 pt) and the list's canvas, under the sheet's dim. */
@Composable
fun Behind(
    color: Color,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(color)) { content() }
}

/**
 * Shows [content] and makes sure its window has drawn it (core/designsystem's `setContentForCapture`): Robolectric
 * sometimes leaves a Compose window that opens after another in the same run undrawn, so the view is invalidated and
 * the main looper idled before anything is captured.
 */
fun ComposeContentTestRule.setContentForCapture(content: @Composable () -> Unit) {
    var view: View? = null
    setContent {
        view = LocalView.current
        content()
    }
    runOnUiThread { view?.invalidate() }
    waitForIdle()
}

/** The iPhone 17 Pro the iOS references were captured on, 402 × 874 pt (the sheet reaches its foot), at 1.5×, in en-GB. */
const val SCREENSHOT_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"
