package com.mwbm.clearlist.feature.itemdetail

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.LinkPriceCheckRecord
import com.mwbm.clearlist.core.data.LinkPriceFetch
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.featureslogic.LinkPriceCheck
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.LinkPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * Item Details' Link section on screen (ViewsItemLinkSection.swift): the add button, the editor with its error, a valid
 * link stored, Open Link into a Custom Tab (captured as Robolectric records the started activity), the menu's Edit, Copy
 * and Remove, the preview card, and what a viewer gets.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class LinkSectionScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val calls = mutableListOf<String>()
    private var actions = ItemDetailActions(setLink = { calls += "link $it" })
    private val kettle = "https://www.johnlewis.com/kettle/p123"
    private var state by mutableStateOf(ItemGallery.state(ItemGallery.loml, ItemGallery.play))

    private fun show() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(),
                    LocalItemDetailZone provides ItemGallery.ZONE,
                    LocalPhotoImageLoader provides ItemGallery.immediateLoader(LocalContext.current),
                ) {
                    ItemDetailSheet(state, actions, onDismiss = {}, initialDetent = SheetDetent.Large)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun withLink(
        link: String? = kettle,
        list: ClearList = ItemGallery.loml,
        preview: LinkPreview? = null,
    ) {
        state = ItemGallery.state(list, ItemGallery.play.copy(link = link)).copy(linkPreview = preview)
    }

    private fun tag(tag: String) = compose.onNodeWithTag(tag)

    /** iOS `testTypedLinkMakesAnItemNamedAfterItsHostWithALinkChip`'s details half, and the section's states. */
    @Test
    fun `add, invalid, valid, open and remove`() {
        show()
        tag("item-link-add").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Paste or type a link").assertIsDisplayed()
        tag("item-link-paste").assertIsDisplayed()
        tag("item-link-error").assertDoesNotExist()
        // Invalid: the error shows and nothing is stored.
        tag("item-link-field").performTextInput("kettle")
        tag("item-link-field").performImeAction()
        tag("item-link-error").assertIsDisplayed()
        compose.onNodeWithText("Enter a link starting with https://").assertIsDisplayed()
        assertEquals(emptyList<String>(), calls)
        // Valid: stored normalised (a scheme is added), and the editor closes.
        tag("item-link-field").performTextReplacement("example.com/kettle")
        tag("item-link-field").performImeAction()
        assertEquals(listOf("link https://example.com/kettle"), calls)
        tag("item-link-error").assertDoesNotExist()
        tag("item-link-field").assertDoesNotExist()
    }

    @Test
    fun `a typed link without a scheme is stored with https`() {
        show()
        tag("item-link-add").performScrollTo().performClick()
        tag("item-link-field").performTextInput("example.com/kettle")
        tag("item-link-field").performImeAction()
        assertEquals(listOf("link https://example.com/kettle"), calls)
    }

    @Test
    fun `an emptied field removes the link`() {
        withLink()
        show()
        tag("item-link-menu").performScrollTo().performClick()
        compose.onNodeWithText("Edit Link").performClick()
        // The draft starts as the link; clearing it and committing removes it.
        tag("item-link-field").performTextReplacement("")
        tag("item-link-field").performImeAction()
        assertEquals(listOf("link null"), calls)
    }

    @Test
    fun `a pasted link is committed, an invalid one fills the field and shows the error`() {
        show()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        tag("item-link-add").performScrollTo().performClick()
        clipboard.setPrimaryClip(ClipData.newPlainText("", "not a link"))
        tag("item-link-paste").performClick()
        compose.waitForIdle()
        tag("item-link-error").assertIsDisplayed()
        assertEquals(emptyList<String>(), calls)
        clipboard.setPrimaryClip(ClipData.newPlainText("", " https://Example.com/kettle "))
        tag("item-link-paste").performClick()
        compose.waitForIdle()
        assertEquals(listOf("link https://example.com/kettle"), calls)
    }

    @Test
    fun `open launches a Custom Tab, and the menu removes the link with no confirmation`() {
        withLink()
        show()
        compose.onNodeWithText("johnlewis.com").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(kettle).assertIsDisplayed()
        tag("item-link-open").assert(hasContentDescription("Open Link")).performClick()
        val started = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Uri.parse(kettle), started.data)
        tag("item-link-menu").assert(hasContentDescription("Link Options")).performClick()
        compose.onNodeWithText("Edit Link").assertIsDisplayed()
        compose.onNodeWithText("Copy Link").assertIsDisplayed()
        compose.onNodeWithText("Remove Link").performClick()
        assertEquals(listOf("link null"), calls)
    }

    @Test
    fun `copy link puts the link on the clipboard`() {
        withLink()
        show()
        tag("item-link-menu").performScrollTo().performClick()
        compose.onNodeWithText("Copy Link").performClick()
        compose.waitForIdle()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            kettle,
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
    }

    @Test
    fun `the preview card shows the title and price, and opens the page`() {
        withLink(preview = LinkPreview(title = "Le Creuset Signature Kettle", price = LinkPreview.Price(23_900, "GBP")))
        show()
        tag("item-link-preview").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Le Creuset Signature Kettle").assertIsDisplayed()
        // The price shows again (M9e §5.1, the owner's choice of 14 November), in the card's text.
        compose.onNodeWithText("£239.00").assertIsDisplayed()
        tag("item-link-preview").performClick()
        assertEquals(Uri.parse(kettle), checkNotNull(shadowOf(app).nextStartedActivity).data)
    }

    @Test
    fun `the preview card makes room for its picture, 160 dp tall, when it has one`() {
        val preview = LinkPreview(title = "Le Creuset Signature Kettle")
        withLink(preview = preview)
        show()
        val without =
            tag("item-link-preview")
                .performScrollTo()
                .fetchSemanticsNode()
                .size.height
        state = state.copy(linkPicture = LinkPicture(ItemGallery.photo().jpeg))
        compose.waitForIdle()
        val with =
            tag("item-link-preview")
                .performScrollTo()
                .fetchSemanticsNode()
                .size.height
        val picture = 160 * compose.density.density
        assertTrue("$with vs $without", with - without >= picture.toInt())
    }

    @Test
    fun `a failed preview shows nothing`() {
        withLink()
        show()
        tag("item-link-open").performScrollTo().assertIsDisplayed()
        tag("item-link-preview").assertDoesNotExist()
    }

    @Test
    fun `a viewer sees the section only with a link, and can open and copy it`() {
        val viewing = ItemGallery.loml.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER)
        withLink(link = null, list = viewing)
        show()
        compose.onNodeWithText("LINK").assertDoesNotExist()
        tag("item-link-add").assertDoesNotExist()

        withLink(list = viewing)
        compose.waitForIdle()
        compose.onNodeWithText("LINK").performScrollTo().assertIsDisplayed()
        tag("item-link-open").assertIsDisplayed()
        tag("item-link-menu").performClick()
        compose.onNodeWithText("Copy Link").assertIsDisplayed()
        compose.onNodeWithText("Edit Link").assertDoesNotExist()
        compose.onNodeWithText("Remove Link").assertDoesNotExist()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    // The price block (M9e §5.2-§5.5; iOS testCheckPriceNowShowsTheDropSinceTheLinkWasAdded and ...SavesTheFirstPriceWhenNoneWasSaved)

    private val added = Instant.parse("2026-10-03T09:41:00Z")
    private val checked = Instant.parse("2026-11-15T14:05:00Z")
    private val baseline = LinkPriceBaseline(23_900, "GBP", added, LinkPriceBaseline.key(kettle))

    private fun price(minor: Long?) = minor?.let { LinkPreview.Price(it, "GBP") }

    private fun record(
        fetch: LinkPriceFetch,
        cooldown: Boolean = fetch is LinkPriceFetch.Preview,
    ) = LinkPriceCheckRecord(checked, fetch, cooldown)

    private fun answered(minor: Long?) = record(LinkPriceFetch.Preview(LinkPreview(title = "Kettle", price = price(minor)), checked))

    private fun block(
        baseline: LinkPriceBaseline? = this.baseline,
        record: LinkPriceCheckRecord? = null,
        comparison: LinkPriceCheck.Comparison? = null,
        saved: Boolean = false,
        checking: Boolean = false,
        canCheck: Boolean = true,
        until: Instant? = null,
    ) = LinkPriceUi(baseline, record, comparison, saved, checking, until, canCheck)

    private fun withPrice(
        ui: LinkPriceUi?,
        list: ClearList = ItemGallery.loml,
    ) {
        state = ItemGallery.state(list, ItemGallery.play.copy(link = kettle)).copy(linkPrice = ui)
        compose.waitForIdle()
    }

    private fun checkedLabel() = tag("item-link-price-result").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()

    @Test
    fun `check price now shows the drop since the link was added`() {
        actions = ItemDetailActions(checkPrice = { calls += "check" })
        withPrice(block())
        show()
        // Before: the starting price line and the button.
        tag("item-link-price-baseline").performScrollTo().assertTextEquals("Price when added: £239.00 on 3 Oct 2026")
        tag("item-link-price-result").assertDoesNotExist()
        tag("item-link-check-price")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf("check"), calls)
        // After: Now £199.00, £40.00 less, checked at 14:05 (London), as one node; the button waits out the cooldown.
        val until = Instant.now().plusSeconds(60)
        withPrice(block(record = answered(19_900), comparison = LinkPriceCheck.Comparison.Lower(4_000, baseline), until = until))
        tag("item-link-price-baseline").assertDoesNotExist()
        tag("item-link-price-result").performScrollTo().assertIsDisplayed()
        for (line in listOf("Now £199.00", "£40.00 less than when added", "Checked at 14:05")) {
            tag("item-link-price-result").assertTextContains(line)
        }
        assertEquals("Now £199.00. £40.00 less than when added. Checked at 14:05", checkedLabel())
        tag("item-link-price-result").assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        tag("item-link-check-price").assertIsNotEnabled()
        // 61 s later the cooldown is over.
        compose.mainClock.advanceTimeBy(61_000)
        compose.waitForIdle()
        tag("item-link-check-price").assertIsEnabled()
    }

    @Test
    fun `check price now saves the first price when none was saved`() {
        withPrice(block(baseline = null))
        show()
        tag("item-link-price-baseline").assertDoesNotExist()
        tag("item-link-check-price").performScrollTo().assertIsDisplayed()
        val saved = baseline.copy(amountMinor = 24_900)
        withPrice(block(saved, answered(24_900), LinkPriceCheck.Comparison.Same(saved), saved = true))
        tag("item-link-price-result").performScrollTo().assertTextContains("Now £249.00")
        tag("item-link-price-result").assertTextContains("Saved as the starting price.")
        // Reopened (no longer the presentation that saved it), the same record compares as the same.
        withPrice(block(saved, answered(24_900), LinkPriceCheck.Comparison.Same(saved)))
        tag("item-link-price-result").assertTextContains("Same as when added")
    }

    @Test
    fun `each answer of a check reads as designed on screen`() {
        withPrice(block(record = answered(25_100), comparison = LinkPriceCheck.Comparison.Higher(1_200, baseline)))
        show()
        tag("item-link-price-result").performScrollTo().assertTextContains("£12.00 more than when added")
        val euro = LinkPreview.Price(22_900, "EUR")
        val other = record(LinkPriceFetch.Preview(LinkPreview(title = "Kettle", price = euro), checked))
        withPrice(block(record = other, comparison = LinkPriceCheck.Comparison.OtherCurrency(baseline)))
        tag("item-link-price-result").assertTextContains("Now €229.00")
        tag("item-link-price-result").assertTextContains("The price was in GBP when added, so it can't be compared.")
        withPrice(block(record = answered(null), comparison = LinkPriceCheck.Comparison.NoPrice(baseline)))
        tag("item-link-price-result").assertTextContains("No price found on the page.")
        tag("item-link-price-result").assertTextContains("It was £239.00 when added on 3 Oct 2026.")
        // A failure is one plain line with the same tag, and the button stays (or waits, after an unavailable page).
        withPrice(block(record = record(LinkPriceFetch.Unavailable, cooldown = true), until = Instant.now().plusSeconds(60)))
        tag("item-link-price-result").assertTextEquals("Couldn't check the price. Try again later.")
        tag("item-link-check-price").assertIsNotEnabled()
        withPrice(block(record = record(LinkPriceFetch.Offline)))
        tag("item-link-price-result").assertTextEquals("You're offline. Try again when you're connected.")
        tag("item-link-check-price").assertIsEnabled()
        withPrice(block(record = record(LinkPriceFetch.RateLimited(checked.plusSeconds(121)))))
        tag("item-link-price-result").assertTextEquals("Too many checks. Try again in 3 min.")
        tag("item-link-check-price").assertIsEnabled()
    }

    @Test
    fun `a viewer's check says no starting price was saved`() {
        val viewing = ItemGallery.loml.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER)
        withPrice(block(baseline = null, record = answered(19_900), comparison = LinkPriceCheck.Comparison.FirstPrice), viewing)
        show()
        tag("item-link-price-result").performScrollTo().assertTextContains("Now £199.00")
        tag("item-link-price-result").assertTextContains("No starting price was saved for this link.")
        // A viewer can check, as anyone can.
        tag("item-link-check-price").assertIsEnabled()
    }

    @Test
    fun `a running check shows Checking price and nothing to tap`() {
        compose.mainClock.autoAdvance = false
        withPrice(block(checking = true))
        show()
        // The spinner never settles, so time moves by hand.
        compose.mainClock.advanceTimeBy(500)
        tag("item-link-price-checking").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Checking price…").assertIsDisplayed()
        tag("item-link-check-price").assertDoesNotExist()
    }

    @Test
    fun `the block shows only with a baseline or a way to check, and not while the link is edited`() {
        // Signed out, with a baseline: just the line. Nothing to show: no block at all (the view model gives none).
        withPrice(block(canCheck = false))
        show()
        tag("item-link-price-baseline").performScrollTo().assertIsDisplayed()
        tag("item-link-check-price").assertDoesNotExist()
        withPrice(null)
        tag("item-link-price-baseline").assertDoesNotExist()
        tag("item-link-check-price").assertDoesNotExist()
        // Editing the link hides the block (the editor replaces the link row).
        withPrice(block())
        tag("item-link-menu").performScrollTo().performClick()
        compose.onNodeWithText("Edit Link").performClick()
        tag("item-link-field").assertIsDisplayed()
        tag("item-link-check-price").assertDoesNotExist()
        tag("item-link-price-baseline").assertDoesNotExist()
    }

    /** iOS `LinkPriceTests.resultTextsReadAsDesigned`, in en-GB and UTC. */
    @Test
    fun `result texts read as designed`() {
        val gb = Locale.UK
        val zone = ZoneOffset.UTC
        val resources = app.resources
        val at = Instant.parse("2026-10-03T14:05:00Z")

        fun lines(
            comparison: LinkPriceCheck.Comparison,
            price: LinkPreview.Price?,
            editable: Boolean = true,
            saved: Boolean = false,
        ) = LinkPriceText.lines(resources, comparison, price, editable, saved, gb, zone)
        assertEquals("Price when added: £239.00 on 3 Oct 2026", LinkPriceText.baselineLine(resources, baseline, gb, zone))
        assertEquals("Checked at 14:05", LinkPriceText.checkedAt(resources, at, gb, zone))
        // Times are the app's (TripText.time, as the weather strip's "Updated 14:05"): "00:17" in en-GB, 12 or 24 hour as the
        // locale has it unless the device says otherwise.
        val afterMidnight = Instant.parse("2026-10-04T00:17:00Z")
        assertEquals("Checked at 00:17", LinkPriceText.checkedAt(resources, afterMidnight, gb, zone))
        assertEquals("Checked at 00:17", LinkPriceText.checkedAt(resources, afterMidnight, gb, zone, use24Hour = true))
        assertEquals("Checked at 12:17 am", LinkPriceText.checkedAt(resources, afterMidnight, gb, zone, use24Hour = false))
        for (locale in listOf(Locale.UK, Locale.US, Locale.GERMANY, Locale.JAPAN)) {
            for (use24Hour in listOf(null, true, false)) {
                assertEquals(
                    "$locale $use24Hour",
                    TripText.time(afterMidnight, zone, locale, use24Hour),
                    LinkPriceText.time(afterMidnight, locale, zone, use24Hour),
                )
            }
        }
        assertEquals("Checked at 23:05", LinkPriceText.checkedAt(resources, at, gb, java.time.ZoneId.of("Asia/Tokyo")))
        assertEquals(
            LinkPriceText.Lines("Now £199.00", "£40.00 less than when added", LinkPriceText.Mark.DOWN),
            lines(LinkPriceCheck.Comparison.Lower(4_000, baseline), price(19_900)),
        )
        assertEquals(
            LinkPriceText.Lines("Now £251.00", "£12.00 more than when added", LinkPriceText.Mark.UP),
            lines(LinkPriceCheck.Comparison.Higher(1_200, baseline), price(25_100)),
        )
        assertEquals(
            LinkPriceText.Lines("Now £239.00", "Same as when added", null),
            lines(LinkPriceCheck.Comparison.Same(baseline), price(23_900)),
        )
        assertEquals("Saved as the starting price.", lines(LinkPriceCheck.Comparison.Same(baseline), price(23_900), saved = true).second)
        assertEquals(
            LinkPriceText.Lines("Now £199.00", "Saved as the starting price.", null),
            lines(LinkPriceCheck.Comparison.FirstPrice, price(19_900)),
        )
        assertEquals(
            "No starting price was saved for this link.",
            lines(LinkPriceCheck.Comparison.FirstPrice, price(19_900), editable = false).second,
        )
        assertEquals(
            LinkPriceText.Lines("Now €229.00", "The price was in GBP when added, so it can't be compared.", null),
            lines(LinkPriceCheck.Comparison.OtherCurrency(baseline), LinkPreview.Price(22_900, "EUR")),
        )
        assertEquals(
            LinkPriceText.Lines("No price found on the page.", "It was £239.00 when added on 3 Oct 2026.", null),
            lines(LinkPriceCheck.Comparison.NoPrice(baseline), null),
        )
        assertEquals(
            LinkPriceText.Lines("No price found on the page.", null, null),
            lines(LinkPriceCheck.Comparison.NoPrice(null), null),
        )
        assertEquals(
            "Now £199.00. £40.00 less than when added",
            lines(LinkPriceCheck.Comparison.Lower(4_000, baseline), price(19_900)).spoken,
        )
        // The announcement is the result's whole text (iOS `announcement`), and a sentence that ends with a full stop isn't
        // given a second one.
        val checkedAt = LinkPriceText.checkedAt(resources, at, gb, zone)
        assertEquals(
            "Now £199.00. £40.00 less than when added. Checked at 14:05",
            LinkPriceText.announcement(lines(LinkPriceCheck.Comparison.Lower(4_000, baseline), price(19_900)), checkedAt),
        )
        assertEquals(
            "No price found on the page. Checked at 14:05",
            LinkPriceText.announcement(lines(LinkPriceCheck.Comparison.NoPrice(null), null), checkedAt),
        )
        assertEquals(
            "No price found on the page. It was £239.00 when added on 3 Oct 2026.",
            lines(LinkPriceCheck.Comparison.NoPrice(baseline), null).spoken,
        )
        assertEquals(
            "Now £199.00. Saved as the starting price. Checked at 14:05",
            LinkPriceText.announcement(lines(LinkPriceCheck.Comparison.FirstPrice, price(19_900)), checkedAt),
        )
        // Failures, with the minutes rounded up and at least one.
        val now = at

        fun failure(fetch: LinkPriceFetch) = LinkPriceText.failure(resources, fetch, now)
        assertEquals("Couldn't check the price. Try again later.", failure(LinkPriceFetch.Unavailable))
        assertEquals("You're offline. Try again when you're connected.", failure(LinkPriceFetch.Offline))
        assertEquals("Too many checks. Try again in 1 min.", failure(LinkPriceFetch.RateLimited(now.plusSeconds(10))))
        assertEquals("Too many checks. Try again in 3 min.", failure(LinkPriceFetch.RateLimited(now.plusSeconds(121))))
        assertEquals("Too many checks. Try again in 1 min.", failure(LinkPriceFetch.RateLimited(now.minusSeconds(5))))
        assertNull(failure(LinkPriceFetch.Preview(LinkPreview(title = "Kettle"), now)))
    }
}
