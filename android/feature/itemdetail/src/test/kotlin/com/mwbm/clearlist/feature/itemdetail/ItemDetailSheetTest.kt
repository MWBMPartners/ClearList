package com.mwbm.clearlist.feature.itemdetail

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.core.app.ActivityOptionsCompat
import androidx.emoji2.emojipicker.EmojiPickerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.testing.screenshot.MainLooper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Item Details under touch and TalkBack: the emoji tile (`item-emoji`, "Add Emoji"/"Change Emoji" with its emoji or
 * "None") and the emoji sheet, the name, stepper, unit and aisle menus, price and notes fields, the photo picker and
 * Remove Photo, Info, Delete Item with its confirmation, Done, a view-only copy and the item going. The sheets draw in
 * place, as Robolectric never lets a text field in a dialog window settle.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class ItemDetailSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions =
        ItemDetailActions(
            setName = { calls += "name $it" },
            setEmoji = { calls += "emoji $it" },
            removeEmoji = { calls += "remove emoji" },
            addPhoto = { calls += "photo $it" },
            removePhoto = { calls += "remove photo" },
            increaseQuantity = { calls += "plus" },
            decreaseQuantity = { calls += "minus" },
            setUnit = { calls += "unit $it" },
            setCategory = { calls += "category ${it.raw}" },
            setPriceText = { calls += "price $it" },
            setNotes = { calls += "notes $it" },
            assign = { calls += "assign ${it?.name}" },
            setDue = { calls += "due $it" },
            setDueDate = { calls += "due date $it" },
            setDueTime = { hour, minute -> calls += "due time $hour:$minute" },
            delete = { calls += "delete" },
            dismissed = { calls += "dismissed" },
        )
    private var state by mutableStateOf(ItemGallery.state(ItemGallery.loml, ItemGallery.play))
    private var closed = 0
    private val launched = mutableListOf<Any?>()
    private val picked = Uri.parse("content://media/picker/0/42")

    /** The system photo picker: records what was asked for and answers with [picked]. */
    private val photoPicker =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        launched += input
                        dispatchResult(requestCode, picked)
                    }
                }
        }

    /** A stand-in for the emoji picker, offering 🎂 and 🐄. */
    private val emojiPicker =
        EmojiPicker { modifier, onPick ->
            Row(modifier) { listOf("🎂", "🐄").forEach { BasicText(it, Modifier.clickable { onPick(it) }) } }
        }

    /** The sheet's window, to find the emoji picker's views in. */
    private var view: View? = null

    private fun show(
        detent: SheetDetent = SheetDetent.Large,
        picker: EmojiPicker = emojiPicker,
        startsRenaming: Boolean = false,
        deleteWithUndo: ((ListItem) -> Unit)? = null,
    ) {
        compose.setContent {
            view = LocalView.current
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(),
                    LocalEmojiPicker provides picker,
                    LocalActivityResultRegistryOwner provides photoPicker,
                    LocalItemDetailZone provides ItemGallery.ZONE,
                    LocalPhotoImageLoader provides ItemGallery.immediateLoader(LocalContext.current),
                ) {
                    ItemDetailSheet(
                        state,
                        actions,
                        onDismiss = { closed++ },
                        initialDetent = detent,
                        startsRenaming = startsRenaming,
                        onDeleteWithUndo = deleteWithUndo,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private val emoji get() = compose.onNodeWithTag(ITEM_EMOJI_TAG)

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun hasStateDescription(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    private fun gone(text: String) = assertTrue("$text still shows", compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty())

    // Header and emoji

    @Test
    fun `the emoji tile is item-emoji, Add Emoji with None, then Change Emoji with the emoji`() {
        show()
        emoji.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Add Emoji")))
        emoji.assert(hasStateDescription("None")).assert(hasRole(Role.Button)).assertIsEnabled()

        state = ItemGallery.state(ItemGallery.loml, ItemGallery.play.copy(emoji = "🎭"))
        compose.waitForIdle()
        emoji.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Change Emoji")))
        emoji.assert(hasStateDescription("🎭"))
    }

    @Test
    fun `an emoji the app once gave the item by itself reads as none`() {
        // 📦 was the app's own placeholder: hidden, so the tile offers to add one.
        state = ItemGallery.state(ItemGallery.loml, ItemGallery.play.copy(emoji = "📦"))
        show()
        emoji.assert(hasStateDescription("None"))
    }

    @Test
    fun `the emoji sheet says what a pick does, and a pick sets it and closes the sheet`() {
        show()
        emoji.performClick()
        compose.onNodeWithText("Emoji").assertIsDisplayed()
        compose.onNodeWithText("Pick any emoji from the keyboard. ClearList uses it for this item from now on.").assertIsDisplayed()
        gone("Remove Emoji")

        compose.onNodeWithText("🎂").performClick()
        compose.waitForIdle()
        assertEquals(listOf("emoji 🎂"), calls)
        gone("Pick any emoji from the keyboard. ClearList uses it for this item from now on.")
    }

    @Test
    fun `Remove Emoji shows only with an emoji, takes it off and closes the sheet`() {
        state = ItemGallery.state(ItemGallery.loml, ItemGallery.play.copy(emoji = "🎭"))
        show()
        emoji.performClick()
        compose.onNodeWithText("Remove Emoji").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        assertEquals(listOf("remove emoji"), calls)
        gone("Remove Emoji")
    }

    @Test
    fun `Cancel closes the emoji sheet without a change`() {
        show()
        emoji.performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        gone("Pick any emoji from the keyboard. ClearList uses it for this item from now on.")
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `the Jetpack emoji picker's pick reaches the item`() {
        show(picker = SystemEmojiPicker)
        emoji.performClick()
        compose.waitForIdle()
        val picker = checkNotNull(findView(checkNotNull(view).rootView) { it is EmojiPickerView })

        // The first emoji in the grid (the smileys, as nothing was used yet), once the picker has loaded its emoji
        // off the main thread and laid out its grid.
        fun cell() = findView(picker) { it.javaClass.simpleName == "EmojiView" && it.isShown }
        compose.waitUntil(10_000) {
            MainLooper.idle()
            cell() != null
        }
        val cell = checkNotNull(cell())
        compose.runOnUiThread { cell.performClick() }
        compose.waitForIdle()
        assertEquals(1, calls.size)
        assertTrue(calls.single(), calls.single().startsWith("emoji ") && calls.single().length > "emoji ".length)
    }

    /** The sheet's text fields in order: the name, the price, the notes. */
    private fun field(index: Int) = compose.onAllNodes(hasSetTextAction())[index]

    @Test
    fun `the name is edited as typed, with its placeholder when empty`() {
        show()
        compose.onNode(hasSetTextAction() and hasText("The play that goes wrong")).assertIsDisplayed()
        field(0).performTextReplacement("Cinema")
        field(0).performTextReplacement("")
        compose.onNodeWithText("Item name").assertIsDisplayed()
        assertEquals(listOf("name Cinema", "name "), calls)
    }

    private fun selection(length: Int) = SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, length))

    /** iOS `ClearlistUITests.testThePencilBesideTheNameFocusesAndSelectsIt` (F1): `item-name-edit`, "Rename". */
    @Test
    fun testThePencilBesideTheNameFocusesAndSelectsIt() {
        show()
        val pencil = compose.onNodeWithTag(ITEM_NAME_EDIT_TAG)
        pencil
            .assertContentDescriptionEquals("Rename")
            .assert(hasRole(Role.Button))
            .assertIsDisplayed()
            .performClick()
        compose.waitForIdle()
        val name = compose.onNode(hasSetTextAction() and hasText("The play that goes wrong"))
        name.assertIsFocused().assert(selection("The play that goes wrong".length))
        // Typing replaces the whole name.
        name.performTextInput("Cinema")
        assertEquals(listOf("name Cinema"), calls)
    }

    /** The name and its pencil sit together, centred: the pencil is just right of the name, not at the row's far edge. */
    @Test
    fun `the pencil sits right after the name, the pair centred`() {
        show()
        val density = compose.density.density
        val row = compose.onNodeWithTag(ITEM_EMOJI_TAG).fetchSemanticsNode().boundsInRoot
        val name = compose.onNode(hasSetTextAction() and hasText("The play that goes wrong")).fetchSemanticsNode().boundsInRoot
        val pencil = compose.onNodeWithTag(ITEM_NAME_EDIT_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue("the pencil follows the name closely: ${pencil.left} vs ${name.right}", pencil.left - name.right < 24f * density)
        val centre = (name.left + pencil.right) / 2f
        assertEquals("the pair is centred under the emoji", row.center.x, centre, 2f * density)
    }

    /** The sheet opens for rename (Rename from the list): the name focused and all of it selected. */
    @Test
    fun `opening for rename focuses the name and selects all of it`() {
        show(startsRenaming = true)
        val name = compose.onNode(hasSetTextAction() and hasText("The play that goes wrong"))
        name.assertIsFocused().assert(selection("The play that goes wrong".length))
    }

    @Test
    fun `an ordinary opening leaves the name unfocused`() {
        show()
        compose.onNode(hasSetTextAction() and hasText("The play that goes wrong")).assertIsNotFocused()
    }

    /** iOS hides the pencil when the item is read-only (ViewsItemDetailSheet.swift:270). */
    @Test
    fun `a view-only copy has no pencil`() {
        state = ItemGallery.state(ItemGallery.groceries.copy(shareRole = ShareRole.VIEWER), ItemGallery.cheese)
        show()
        assertTrue(compose.onAllNodesWithTag(ITEM_NAME_EDIT_TAG).fetchSemanticsNodes().isEmpty())
        gone("Rename")
    }

    // Details

    @Test
    fun `the stepper's buttons read Decrease and Increase Quantity, and minus is off at nothing`() {
        show()
        compose.onNodeWithContentDescription("Increase Quantity").assert(hasRole(Role.Button)).performClick()
        compose.onNodeWithContentDescription("Decrease Quantity").assertIsEnabled().performClick()
        assertEquals(listOf("plus", "minus"), calls)

        state = ItemGallery.state(ItemGallery.loml, ItemGallery.play.copy(quantity = 0.0))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Decrease Quantity").assertIsNotEnabled()
        compose.onNodeWithText("0").assertIsDisplayed()
    }

    @Test
    fun `the unit and category menus show the choice, open their options, and pick one`() {
        show()
        compose.onNodeWithText("Each").assert(hasRole(Role.DropdownList)).performClick()
        compose.onNodeWithText("Kilogram").performClick()
        compose.onNodeWithText("📦  Other").assert(hasRole(Role.DropdownList)).performClick()
        compose.onNodeWithText("🥛  Dairy & Eggs").performClick()
        assertEquals(listOf("unit kg", "category ${AisleCategory.DAIRY.raw}"), calls)
    }

    @Test
    fun `an unknown unit is kept as the first choice`() {
        state = ItemGallery.state(ItemGallery.loml, ItemGallery.play.copy(unit = "pints"))
        show()
        compose.onNodeWithText("pints").performClick()
        compose.onNodeWithText("Each").performClick()
        assertEquals(listOf("unit each"), calls)
    }

    @Test
    fun `the price opens with two decimals and every change goes to the view model`() {
        state = ItemGallery.state(ItemGallery.groceries, ItemGallery.cheese)
        show()
        compose.onNodeWithText("£").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("4.50")).assertIsDisplayed()
        field(1).performTextReplacement("3")
        field(1).performTextReplacement("")
        compose.onNodeWithText("0.00").assertIsDisplayed()
        assertEquals(listOf("price 3", "price "), calls)
    }

    @Test
    fun `notes show their placeholder when empty and are edited as typed`() {
        show()
        compose.onNodeWithText("Add a note…").performScrollTo().assertIsDisplayed()
        field(2).performTextInput("Front row")
        assertEquals(listOf("notes Front row"), calls)
    }

    @Test
    fun `section titles are headings, and Info says when it was added, collected and by whom`() {
        state = ItemGallery.state(ItemGallery.groceries, ItemGallery.cheese, stats = ItemGallery.cheeseStats)
        show()
        for (title in listOf("DETAILS", "PRICE HISTORY", "NOTES", "INFO")) {
            compose.onNode(hasText(title) and isHeading()).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("Average Price").performScrollTo()
        compose.onNodeWithText("£4.12").assertIsDisplayed()
        compose.onNodeWithText("£3.75 – £4.50").assertIsDisplayed()
        compose.onNodeWithText("Aldi").assertIsDisplayed()
        compose.onNodeWithText("10 days").assertIsDisplayed()
        compose.onNodeWithText("25 Oct 2026 at 9:41").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Collected").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("28 Oct 2026 at 9:21").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Added By").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Aleesha").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `without receipts there is no Price History, and an item nobody collected has no Collected row`() {
        show()
        gone("PRICE HISTORY")
        gone("Collected")
        gone("Added By")
        compose.onNodeWithText("Created").performScrollTo().assertIsDisplayed()
    }

    // Photo

    @Test
    fun `Add Photo opens the system photo picker for images, and the photo picked goes to the item`() {
        show()
        compose.onNodeWithText("Add Photo").performClick()
        compose.waitForIdle()
        val request = launched.single() as PickVisualMediaRequest
        assertEquals(ActivityResultContracts.PickVisualMedia.ImageOnly, request.mediaType)
        assertEquals(listOf("photo $picked"), calls)
    }

    @Test
    fun `a photo shows with Remove Photo instead of Add Photo`() {
        state = ItemGallery.state(ItemGallery.groceries, ItemGallery.cheese, photo = ItemGallery.photo())
        show()
        gone("Add Photo")
        compose.onNodeWithContentDescription("Remove Photo").assert(hasRole(Role.Button)).performClick()
        assertEquals(listOf("remove photo"), calls)
    }

    // Delete, Done, view-only, gone

    @Test
    fun `Delete Item asks first, then deletes and closes the sheet`() {
        show()
        compose.onNodeWithText("Delete Item").performScrollTo().performClick()
        compose.onNodeWithText("Delete “The play that goes wrong”?").assertIsDisplayed()
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        assertTrue(calls.isEmpty())

        compose.onNodeWithText("Delete Item").performScrollTo().performClick()
        compose.onNode(hasText("Delete Item") and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        assertEquals(listOf("delete", "dismissed"), calls)
        assertEquals(1, closed)
    }

    /** FL2-L4: where the list has an Undo, Delete Item goes the swipe's way: at once, no question, the sheet closing. */
    @Test
    fun `with the list's Undo, Delete Item deletes at once without asking and closes the sheet`() {
        show(deleteWithUndo = { calls += "undo-delete ${it.name}" })
        compose.onNodeWithText("Delete Item").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("undo-delete The play that goes wrong", "dismissed"), calls)
        assertEquals(1, closed)
        assertTrue(compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
    }

    /** FL2-L3: the price field is "Estimated Price" to TalkBack, not "0.00". */
    @Test
    fun `the price field is named Estimated Price`() {
        show()
        compose.onNode(hasSetTextAction() and hasContentDescription("Estimated Price")).performScrollTo().assertExists()
    }

    @Test
    fun `Done closes the sheet once, telling the view model`() {
        show(SheetDetent.Medium)
        compose.onNodeWithText("Item Details").assert(isHeading())
        compose.onNodeWithText("Done").assert(hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        assertEquals(listOf("dismissed"), calls)
        assertEquals(1, closed)
    }

    // Who's getting it (M9a)

    private fun menuItem(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isPopup()))

    @Test
    fun `Who's getting it is item-assignee, reads whose it is, and gives it to whoever is picked`() {
        state = ItemGallery.state(ItemGallery.example, ItemGallery.cake, people = ItemGallery.household)
        show()

        val row = compose.onNodeWithTag("item-assignee")
        row.performScrollTo().assert(hasRole(Role.DropdownList)).assertIsEnabled()
        // The label, then the menu reading whose it is (iOS's two elements).
        compose.onNodeWithText("Who's Getting It").assertIsDisplayed()
        row.assert(hasText("Sam"))
        row.performClick()
        menuItem("You").assertIsDisplayed()
        menuItem("Jo").assertIsDisplayed()
        menuItem("Sam").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        menuItem("Nobody").performClick()
        assertEquals(listOf("assign null"), calls)

        row.performClick()
        menuItem("Jo").performClick()
        assertEquals("assign Jo", calls.last())
    }

    @Test
    fun `nobody yet offers everyone but Nobody, and no one to give it to hides the row`() {
        state = ItemGallery.state(ItemGallery.example, ItemGallery.cake.copy(assignedTo = null), people = ItemGallery.household)
        show()
        compose.onNodeWithTag("item-assignee").performScrollTo()
        compose.onNodeWithText("Nobody yet", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("item-assignee").performClick()
        menuItem("You").performClick()
        assertEquals(listOf("assign You"), calls)
        compose.onNodeWithTag("item-assignee").performClick()
        assertTrue(compose.onAllNodes(hasText("Nobody") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())

        state = ItemGallery.state(ItemGallery.example, ItemGallery.cake)
        compose.waitForIdle()
        gone("Who's Getting It")
    }

    @Test
    fun `Due is item-due-toggle, a switch reading off, and switching it on asks for a date`() {
        show()
        val toggle = compose.onNodeWithTag(ITEM_DUE_TOGGLE_TAG)
        toggle
            .performScrollTo()
            .assert(hasRole(Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assert(hasText("Due"))
            .assertIsEnabled()
        gone("Due By")
        toggle.performClick()
        assertEquals(listOf("due true"), calls)
    }

    @Test
    fun `with a due date the switch reads on and Due by shows its date and time, each opening Android's picker`() {
        // Tomorrow at 9 in London, as the iOS gallery's due-item-*.png has it.
        state = ItemGallery.state(ItemGallery.loml, ItemGallery.play.copy(dueDate = ItemGallery.TOMORROW_AT_NINE))
        show()
        compose
            .onNodeWithTag(ITEM_DUE_TOGGLE_TAG)
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose.onNodeWithText("Due By").assertIsDisplayed()
        val date = compose.onNode(hasText("29 Oct 2026") and hasRole(Role.Button))
        val time = compose.onNode(hasText("09:00") and hasRole(Role.Button))
        date.assertIsDisplayed().assertIsEnabled()
        time.assertIsDisplayed().assertIsEnabled()

        // The day picked keeps the time; the same day changes nothing.
        date.performClick()
        compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()
        assertTrue(calls.isEmpty())
        date.performClick()
        // Android's picker reads each day out in full (today's with "Today" before it, so on the day this runs too).
        compose.onNode(hasText("Friday, 30 October 2026", substring = true) and hasAnyAncestor(isDialog())).performClick()
        compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("due date 2026-10-30"), calls)
        assertTrue(compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())

        // The time picker opens at the item's time; Cancel leaves it.
        time.performClick()
        compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(1, calls.size)
        time.performClick()
        compose.onNode(hasText("OK") and hasAnyAncestor(isDialog())).performClick()
        assertEquals("due time 9:0", calls.last())

        compose.onNodeWithTag(ITEM_DUE_TOGGLE_TAG).performClick()
        assertEquals("due false", calls.last())
    }

    @Test
    fun `a view-only copy's due date shows but can't be changed`() {
        val viewer = ItemGallery.groceries.copy(shareRole = ShareRole.VIEWER)
        state = ItemGallery.state(viewer, ItemGallery.cheese.copy(dueDate = ItemGallery.TOMORROW_AT_NINE))
        show()
        compose
            .onNodeWithTag(ITEM_DUE_TOGGLE_TAG)
            .performScrollTo()
            .assertIsNotEnabled()
            .performClick()
        compose.onNode(hasText("29 Oct 2026") and hasRole(Role.Button)).assertIsNotEnabled().performClick()
        assertTrue(compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `a view-only copy's item can't be changed and has no Delete Item`() {
        state = ItemGallery.state(ItemGallery.groceries.copy(shareRole = ShareRole.VIEWER), ItemGallery.cheese)
        show()
        emoji.assertIsNotEnabled()
        compose.onNodeWithContentDescription("Increase Quantity").assertIsNotEnabled()
        compose.onNodeWithText("Cheddar Cheese").assertIsNotEnabled()
        gone("Delete Item")
    }

    @Test
    fun `the sheet closes by itself once the item has gone`() {
        show()
        state = state.copy(item = null, isGone = true)
        compose.waitForIdle()
        assertEquals(1, closed)
        assertEquals(listOf("dismissed"), calls)
    }

    private fun findView(
        root: View,
        test: (View) -> Boolean,
    ): View? {
        if (test(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) findView(root.getChildAt(i), test)?.let { return it }
        return null
    }
}
