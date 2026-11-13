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
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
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
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.model.ClearList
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
    private val actions = ItemDetailActions(setLink = { calls += "link $it" })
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
    fun `the preview card shows the title and no price, and opens the page`() {
        withLink(preview = LinkPreview(title = "Le Creuset Signature Kettle", price = LinkPreview.Price(23_900, "GBP")))
        show()
        tag("item-link-preview").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Le Creuset Signature Kettle").assertIsDisplayed()
        compose.onNodeWithText("£239.00").assertDoesNotExist()
        compose.onNodeWithText("239", substring = true).assertDoesNotExist()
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
}
