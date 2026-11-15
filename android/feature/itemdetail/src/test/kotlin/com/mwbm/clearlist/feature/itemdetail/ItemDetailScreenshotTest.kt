package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.mwbm.clearlist.core.data.LinkPriceCheckRecord
import com.mwbm.clearlist.core.data.LinkPriceFetch
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.LinkPriceCheck
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * Item Details in each style, light and dark, with the iOS style gallery's item, for review beside the iOS captures
 * in docs/ios-reference/components (`item-…` at the medium detent, `emoji-…` with the emoji sheet up, `assign-item-…`
 * from tools/ios_gallery_assign.patch, `due-item-…` from tools/ios_gallery_due.patch):
 * src/test/screenshots/<screen>/<style>-<mode>.png. `check` compares them pixel for pixel. The list behind the sheet
 * is only its background here (the list screen is `:feature:listdetail`'s).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ItemDetailScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    /** iOS `item-<style>-<mode>.png`: "The play that goes wrong", no emoji yet, at the medium detent. */
    @Test
    fun item() =
        compose.captureItem("item", style, dark) {
            ItemDetailSheet(ItemGallery.state(ItemGallery.loml, ItemGallery.play), ItemDetailActions(), {})
        }

    /** iOS `emoji-<style>-<mode>.png`: the emoji sheet over it, the Jetpack picker where iOS shows its emoji keyboard. */
    @Test
    fun emoji() =
        compose.captureItem("emoji", style, dark) {
            ItemDetailSheet(ItemGallery.state(ItemGallery.loml, ItemGallery.play), ItemDetailActions(), {}, initialEmojiPicker = true)
        }

    /**
     * iOS `due-item-<style>-<mode>.png` (tools/ios_gallery_due.patch): the same item due tomorrow at 9, "Due" on and
     * "Due by" with its date and time.
     */
    @Test
    fun dueItem() =
        compose.captureItem("due-item", style, dark) {
            ItemDetailSheet(
                ItemGallery.state(ItemGallery.loml, ItemGallery.play.copy(dueDate = ItemGallery.TOMORROW_AT_NINE)),
                ItemDetailActions(),
                {},
            )
        }

    /**
     * iOS `assign-item-<style>-<mode>.png` (tools/ios_gallery_assign.patch): Item Details on the Example list's "Order
     * the cake", Sam's, with "Who's getting it" at the top of Details.
     */
    @Test
    fun assignItem() =
        compose.captureItem("assign-item", style, dark) {
            ItemDetailSheet(
                ItemGallery.state(ItemGallery.example, ItemGallery.cake, people = ItemGallery.household),
                ItemDetailActions(),
                {},
            )
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/**
 * The sheet's other states in each style, light: raised to large with everything filled in (an emoji, amount,
 * price, notes, Purchase Intelligence, who added and collected it), a photo, a view-only copy, and the delete
 * confirmation. The iOS gallery doesn't seed these, so there is no iOS capture of them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ItemDetailStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private val cheese =
        ItemGallery.state(
            ItemGallery.groceries,
            ItemGallery.cheese,
            remembered = mapOf("cheddar cheese" to "🧀"),
            stats = ItemGallery.cheeseStats,
        )

    /** Large: every section, scrolled to the top. */
    @Test
    fun large() =
        compose.captureItem("item-large", style, dark = false) {
            ItemDetailSheet(cheese, ItemDetailActions(), {}, initialDetent = SheetDetent.Large)
        }

    /** The photo, 200 tall with ✕, at the medium detent. */
    @Test
    fun photo() =
        compose.captureItem("photo", style, dark = false) {
            ItemDetailSheet(cheese.copy(photo = ItemGallery.photo()), ItemDetailActions(), {})
        }

    /** The Link section with a preview card (picture, title and price, M9e §5.1), at the large detent (holiday plan M1; no iOS capture). */
    @Test
    fun link() =
        compose.captureItem("link", style, dark = false) {
            val link = "https://www.johnlewis.com/kettle/p1"
            val state =
                ItemGallery
                    .state(ItemGallery.groceries, ItemGallery.cheese.copy(link = link), remembered = mapOf("cheddar cheese" to "🧀"))
                    .copy(
                        linkPreview =
                            LinkPreview(
                                title = "Le Creuset Signature Stainless Steel Kettle",
                                price = LinkPreview.Price(23_900, "GBP"),
                            ),
                        linkPicture = LinkPicture(ItemGallery.photo().jpeg),
                    )
            ItemDetailSheet(state, ItemDetailActions(), {}, initialDetent = SheetDetent.Large)
        }

    /** The price block after Check Price Now found a drop: Now, the amount less, the arrow, Checked at, and the button (M9e §5.2-§5.3; iOS `price-check-down`). */
    @Test
    fun priceCheckDown() =
        compose.captureItem("price-check-down", style, dark = false) {
            val baseline = LinkPriceBaseline(24_999, "GBP", kettleAdded, LinkPriceBaseline.key(KETTLE_LINK))
            val state = priceCheck(baseline, 19_999, LinkPriceCheck.Comparison.Lower(5_000, baseline), saved = false)
            ItemDetailSheet(state, ItemDetailActions(), {}, initialDetent = SheetDetent.Large)
        }

    /** The first check of an item that had no starting price: the price is saved and the result says so (iOS `price-check-first`). */
    @Test
    fun priceCheckFirst() =
        compose.captureItem("price-check-first", style, dark = false) {
            ItemDetailSheet(firstPriceCheck(), ItemDetailActions(), {}, initialDetent = SheetDetent.Large)
        }

    /** The pencil right after the name, the pair centred (F1; iOS capture `item-name-pencil`), at the medium detent. */
    @Test
    fun namePencil() =
        compose.captureItem("item-name-pencil", style, dark = false) {
            ItemDetailSheet(cheese, ItemDetailActions(), {})
        }

    /** A view-only copy's item: nothing to change, no Delete Item. */
    @Test
    fun viewer() =
        compose.captureItem("viewer", style, dark = false) {
            val viewer = ItemGallery.groceries.copy(shareRole = com.mwbm.clearlist.core.model.ShareRole.VIEWER)
            ItemDetailSheet(cheese.copy(list = viewer), ItemDetailActions(), {}, initialDetent = SheetDetent.Large)
        }

    /** Delete Item tapped: `Delete "Cheddar Cheese"?`. */
    @Test
    fun delete() =
        compose.captureItem("delete", style, dark = false) {
            ItemDetailSheet(cheese, ItemDetailActions(), {}, initialDetent = SheetDetent.Large, initialDeleteConfirm = true)
        }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf<Any>(it) }
    }
}

/**
 * The first-price result at the largest font scale (M9e §5.7, §11.4): the block stacks and wraps. Native, light, scrolled to
 * Check Price Now: src/test/screenshots/price-check-first/native-light-font-2.png.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class ItemDetailPriceCheckLargeTextScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun priceCheckFirstAtFontScale2() =
        compose.captureItem(
            "price-check-first",
            ClearlistStyle.NATIVE,
            dark = false,
            file = "native-light-font-2",
            scrollTo = "item-link-check-price",
        ) { ItemDetailSheet(firstPriceCheck(), ItemDetailActions(), {}, initialDetent = SheetDetent.Large) }
}

/**
 * The first-price result right to left (M9e §11.4): the block mirrors, the words stay whole. Native, light, scrolled to Check Price
 * Now: src/test/screenshots/price-check-first/native-light-rtl.png.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SCREENSHOT_QUALIFIERS)
class ItemDetailPriceCheckRightToLeftScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun priceCheckFirstRightToLeft() =
        compose.captureItem(
            "price-check-first",
            ClearlistStyle.NATIVE,
            dark = false,
            file = "native-light-rtl",
            rtl = true,
            scrollTo = "item-link-check-price",
        ) { ItemDetailSheet(firstPriceCheck(), ItemDetailActions(), {}, initialDetent = SheetDetent.Large) }
}

private const val KETTLE_LINK = "https://www.johnlewis.com/kettle/p1"
private val kettleAdded = Instant.parse("2026-10-03T09:41:00Z")

/** Item Details after Check Price Now: the gallery's cheese with the kettle's link, [baseline] and the check's answer [now]. */
private fun priceCheck(
    baseline: LinkPriceBaseline,
    now: Long,
    comparison: LinkPriceCheck.Comparison,
    saved: Boolean,
): ItemDetailState {
    val preview = LinkPreview(title = "Le Creuset Signature Stainless Steel Kettle", price = LinkPreview.Price(now, "GBP"))
    val record = LinkPriceCheckRecord(ItemGallery.NOW, LinkPriceFetch.Preview(preview, ItemGallery.NOW), startsCooldown = true)
    return ItemGallery
        .state(
            ItemGallery.groceries,
            ItemGallery.cheese.copy(link = KETTLE_LINK, linkPrice = baseline),
            remembered = mapOf("cheddar cheese" to "🧀"),
        ).copy(
            linkPreview = preview,
            linkPrice = LinkPriceUi(baseline, record, comparison, saved, checking = false, coolingDownUntil = null, canCheck = true),
        )
}

/** The first check of an item that had no starting price: £249.99 saved as the starting price. */
private fun firstPriceCheck(): ItemDetailState {
    val baseline = LinkPriceBaseline(24_999, "GBP", ItemGallery.NOW, LinkPriceBaseline.key(KETTLE_LINK))
    return priceCheck(baseline, 24_999, LinkPriceCheck.Comparison.Same(baseline), saved = true)
}

/**
 * Draws [sheet] in [style] over a list's background under a phone's status bar, at the gallery's fixed time and in
 * London, and captures the whole window to src/test/screenshots/[screen]/[file].png (<style>-<mode> unless named), right
 * to left when [rtl], scrolled first to the node tagged [scrollTo] when given.
 */
@OptIn(ExperimentalRoborazziApi::class)
private fun ComposeContentTestRule.captureItem(
    screen: String,
    style: ClearlistStyle,
    dark: Boolean,
    file: String = "${style.raw}-${if (dark) "dark" else "light"}",
    rtl: Boolean = false,
    scrollTo: String? = null,
    sheet: @Composable () -> Unit,
) {
    setContentForCapture {
        ClearlistTheme(style = style, darkMode = dark) {
            val loader = ItemGallery.immediateLoader(LocalContext.current)
            CompositionLocalProvider(
                LocalSheetWindow provides inPlaceSheetWindow(62.dp),
                LocalItemDetailZone provides ItemGallery.ZONE,
                LocalPhotoImageLoader provides loader,
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current,
            ) {
                Behind(ClearlistTheme.colors.canvas) { Box(Modifier.fillMaxSize()) { sheet() } }
            }
        }
    }
    if (scrollTo != null) {
        onNodeWithTag(scrollTo).performScrollTo()
        waitForIdle()
    }
    captureScreen("src/test/screenshots/$screen/$file.png")
}
