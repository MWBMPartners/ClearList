package com.mwbm.clearlist.feature.newlist

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.core.model.AccentColors
import com.mwbm.clearlist.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * How the New List sheet behaves under touch and TalkBack, over the real form rules: iOS's identifiers
 * (`new-list-name`, `create-list`, `kind-{id}`, inventory §6), the field focused at once, Create off until there's a
 * name, the kind following the name until one is picked, colours, templates, the suggested budget, Cancel, and large
 * text. Includes the sheet half of StylesAndKindsUITests `testNewListSuggestsAKindFromItsName` and of ClearlistUITests
 * `testLargeTextDarkModeCreationAndSettingsRemainUsable`.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class NewListSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(NewListSamples.opened)

    /** The view model's actions on the real form, recording what was asked. */
    private val actions =
        NewListActions(
            onCancel = { calls += "cancel" },
            typeName = { state = state.copy(form = state.form.typing(it)) },
            pickKind = {
                calls += "kind ${it.id}"
                state = state.copy(form = state.form.picking(it))
            },
            pickColor = {
                calls += "colour $it"
                state = state.copy(form = state.form.pickingColor(it))
            },
            chooseTemplate = { state = state.copy(form = state.form.choosing(it)) },
            typeBudget = { state = state.copy(form = state.form.withBudgetText(it)) },
            useSuggestedBudget = { state = state.copy(form = state.form.usingSuggestedBudget(state.suggestedBudget!!)) },
            create = { calls += "create ${state.form.trimmedName}" },
        )

    private fun show(
        initial: NewListState = NewListSamples.opened,
        style: ClearlistStyle = ClearlistStyle.NATIVE,
        dark: Boolean = false,
        fontScale: Float? = null,
        actions: NewListActions = this.actions,
    ) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = style, darkMode = dark) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                    NewListFrame(state, actions)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun kind(id: String) = compose.onNodeWithTag("kind-$id")

    private fun hasEditableText(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

    private fun isButton() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @Test
    fun `the name field is focused as the sheet opens, and Create waits for a name`() {
        show()
        compose.onNodeWithTag(NEW_LIST_NAME_TAG).assertIsFocused()
        val create = compose.onNodeWithTag(CREATE_LIST_TAG)
        create.assertIsNotEnabled().assertTextContains("Create List")
        create.performClick()
        assertTrue(calls.none { it.startsWith("create") })

        compose.onNodeWithTag(NEW_LIST_NAME_TAG).performTextInput("   ")
        create.assertIsNotEnabled()
        compose.onNodeWithTag(NEW_LIST_NAME_TAG).performTextInput("Tea")
        create.assertIsEnabled().performClick()
        assertEquals(listOf("create Tea"), calls)
    }

    /** F3 §4: the keyboard's Go creates the list, as Create does, once there's a name; on a Trip it only closes the keyboard. */
    @Test
    fun `Go on the keyboard creates the list, and a trip's Return leaves Where and When to fill`() {
        show()
        val name = compose.onNodeWithTag(NEW_LIST_NAME_TAG)
        name.performImeAction()
        assertTrue(calls.none { it.startsWith("create") })
        name.performTextInput("Tea")
        name.performImeAction()
        assertEquals(listOf("create Tea"), calls)

        calls.clear()
        kind("trip").performScrollTo().performClick()
        name.performScrollTo().performImeAction()
        assertTrue(calls.none { it.startsWith("create") })
        compose.onNodeWithTag("new-trip-dates").assertIsDisplayed()
        // The button says what it makes (TC9).
        compose.onNodeWithTag(CREATE_LIST_TAG).assertTextContains("Create Trip")
    }

    /**
     * F5 §1 (docs/plans/designs/F5-trip-setup.md), the sheet half of iOS TripSetupUITests `testSeveralPlacesMakeAStopEach`:
     * each place has its row, with its share of the days, and its remove button; the first keeps F2's tags, the second
     * counts from 2; "Add another place" sits under them, and the note says each becomes a stop. F7 §1: the shares are a
     * suggestion, said as one, and a tap on one opens its calendar, where a later day sets that place's own days.
     */
    @Test
    fun `several places show a row each, with their share of the days`() {
        val removed = mutableListOf<Int>()
        val pinned = mutableListOf<Pair<Int, Pair<String, String>>>()
        val rome = Place("Rome", "Italy", 41.9028, 12.4964, null, "Europe/Rome")
        val florence = Place("Florence", "Italy", 43.7696, 11.2558, null, "Europe/Rome")
        val trip = ListKind.all.first { it.id == "trip" }
        show(
            NewListSamples.opened.copy(
                form =
                    NewListSamples.opened.form
                        .picking(trip)
                        .typing("Italy"),
                canFindPlace = true,
                trip = NewListTrip(listOf(rome, florence), DateRangePick("2027-03-01", "2027-03-15")),
            ),
            actions = NewListActions(removeTripPlace = { removed += it }, pinTripDays = { row, days -> pinned += row to days }),
        )
        compose.onNodeWithTag("new-trip-place").performScrollTo().assertTextContains("Rome")
        compose.onNodeWithTag("new-trip-place-days").assertTextContains("Mon 1 – Mon 8 Mar")
        compose.onNodeWithTag("new-trip-place-2").assertTextContains("Florence")
        compose.onNodeWithTag("new-trip-place-days-2").assertTextContains("Mon 8 – Mon 15 Mar")
        compose.onNodeWithTag("new-trip-place-days").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Suggested"))
        compose.onNodeWithTag("new-trip-days-note").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("new-trip-place-remove").assertExists()
        compose
            .onNodeWithTag("new-trip-place-add")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Add another place")
        compose
            .onNodeWithTag("new-trip-places-note")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Each place becomes a stop, with the days shared between them.")
        // Rome's own days: its calendar opens on its share, and one tap on a later day sets them.
        compose.onNodeWithTag("new-trip-place-days").performScrollTo().performClick()
        compose.onNodeWithTag("range-day-2027-03-04").performScrollTo().performClick()
        assertEquals(listOf(0 to ("2027-03-01" to "2027-03-04")), pinned)
        compose.onAllNodesWithTag("range-calendar").assertCountEquals(0)
        state = state.copy(trip = state.trip.copy(pins = mapOf(0 to ("2027-03-01" to "2027-03-04"))))
        compose.waitForIdle()
        compose.onNodeWithTag("new-trip-place-days").assertTextContains("Mon 1 – Thu 4 Mar")
        compose.onNodeWithTag("new-trip-place-days-2").assertTextContains("Thu 4 – Mon 15 Mar")
        compose.onNodeWithTag("new-trip-place-days").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithTag("new-trip-place-remove-2").performScrollTo().performClick()
        assertEquals(listOf(1), removed)

        // One place is the trip's own: no note, and no share under it.
        state = state.copy(trip = NewListTrip(listOf(rome), DateRangePick("2027-03-01", "2027-03-15")))
        compose.waitForIdle()
        compose.onNodeWithTag("new-trip-place").assertTextContains("Rome")
        compose.onAllNodesWithTag("new-trip-places-note").assertCountEquals(0)
        compose.onAllNodesWithTag("new-trip-place-days").assertCountEquals(0)
        compose.onAllNodesWithTag("new-trip-place-2").assertCountEquals(0)
        compose.onNodeWithTag("new-trip-place-add").assertExists()
    }

    @Test
    fun `typing never waits for the form, which comes back late`() {
        // On the emulator the field, fed back from the view model's flow, lost and reordered keys typed quickly
        // ("Sam's wedding" came out "Sam's wedingd"). Here the form takes the text only when the test says.
        val typed = mutableListOf<String>()
        val late =
            NewListActions(
                typeName = { typed += it },
                typeBudget = { typed += "budget $it" },
                chooseTemplate = { state = state.copy(form = state.form.choosing(it)) },
            )
        show(NewListState(NewListSamples.grocery, NewListSamples.templates), actions = late)
        val name = compose.onNodeWithTag(NEW_LIST_NAME_TAG)
        name.performTextInput("Sam")
        name.performTextInput("'s wedding")
        name.assert(hasEditableText("Sam's wedding"))

        // The first key's form, then the last: an older echo doesn't undo what's typed since.
        state = state.copy(form = state.form.typing("Sam"))
        compose.waitForIdle()
        name.assert(hasEditableText("Sam's wedding"))
        state = state.copy(form = state.form.typing("Sam's wedding"))
        kind("wedding").assertIsSelected()
        name.assert(hasEditableText("Sam's wedding"))

        compose.onNode(hasSetTextAction() and hasEditableText("")).performTextInput("8")
        compose.onNode(hasEditableText("8")).performTextInput("0")
        compose.onNode(hasEditableText("80")).assertExists()
        assertEquals(listOf("Sam", "Sam's wedding", "budget 8", "budget 80"), typed)

        // What the form sets itself still fills the fields: a template's name and budget.
        compose.onNode(hasText("Weekly basics") and isButton()).performClick()
        name.assert(hasEditableText("Weekly basics"))
        compose.onNode(hasEditableText("80.00")).assertExists()
    }

    @Test
    fun `new list suggests a kind from its name, and a picked kind sticks`() {
        // StylesAndKindsUITests testNewListSuggestsAKindFromItsName, the sheet's half.
        show()
        kind("groceries").assertIsSelected()
        compose.onNodeWithTag(NEW_LIST_NAME_TAG).performTextInput("Sam's wedding")
        kind("wedding").assertIsSelected()
        kind("groceries").assertIsNotSelected()

        kind("funeral").performScrollTo().performClick()
        kind("funeral").assertIsSelected()
        compose.onNodeWithTag(NEW_LIST_NAME_TAG).performTextInput(" party")
        compose.onNodeWithTag(NEW_LIST_NAME_TAG).assert(hasEditableText("Sam's wedding party"))
        kind("funeral").assertIsSelected()

        compose.onNodeWithTag(CREATE_LIST_TAG).performClick()
        assertEquals(listOf("kind funeral", "create Sam's wedding party"), calls)
    }

    @Test
    fun `every kind is a button TalkBack reads by its name, selected when chosen`() {
        show()
        assertEquals(37, ListKind.all.size)
        for (kind in ListKind.all) {
            compose
                .onNodeWithTag(kindTag(kind))
                .assert(isButton())
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(kind.name))))
        }
    }

    @Test
    fun `the colours are read by name, and the chosen one is selected`() {
        show()
        compose.onNodeWithContentDescription("Emerald").assertIsSelected()
        for (preset in AccentColors.presets.filter { it.label != "Emerald" }) {
            compose.onNodeWithContentDescription(preset.label).assert(isButton()).assertIsNotSelected()
        }
        compose.onNodeWithContentDescription("Indigo").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Indigo").assertIsSelected()
        compose.onNodeWithContentDescription("Emerald").assertIsNotSelected()
        assertEquals(listOf("colour #5856D6"), calls)
        // The colour stays when the kind changes.
        kind("camping").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Indigo").assertIsSelected()
    }

    @Test
    fun `a template chip fills the form and Create reads Create with n Items, until it's tapped again`() {
        show(NewListState(NewListSamples.grocery, NewListSamples.templates))
        compose.onNodeWithText("START FROM A TEMPLATE").assertIsDisplayed()
        val weekly = compose.onNode(hasText("Weekly basics") and isButton(), useUnmergedTree = false)
        weekly.assertIsNotSelected().assertTextContains("2 items")
        compose.onNode(hasText("Party basics") and isButton()).assertTextContains("1 item")

        weekly.performClick()
        weekly.assertIsSelected()
        compose.onNodeWithTag(NEW_LIST_NAME_TAG).assert(hasEditableText("Weekly basics"))
        compose.onNodeWithTag(CREATE_LIST_TAG).assertIsEnabled().assertTextContains("Create with 2 Items")
        compose.onNode(hasEditableText("80.00")).assertExists()

        weekly.performClick()
        weekly.assertIsNotSelected()
        compose.onNodeWithTag(CREATE_LIST_TAG).assertTextContains("Create List")
    }

    @Test
    fun `there's no template section without templates`() {
        show()
        compose.onNodeWithText("START FROM A TEMPLATE").assertDoesNotExist()
        compose.onNodeWithText("TYPE").assertIsDisplayed()
        compose.onNodeWithText("COLOUR").assertExists()
        compose.onNodeWithText("BUDGET (OPTIONAL)").assertExists()
    }

    @Test
    fun `the suggested budget shows while the field is empty and fills it when tapped`() {
        show(NewListState(NewListSamples.grocery, suggestedBudget = 75.0))
        val pill = compose.onNodeWithText("Suggested: £75")
        pill.performScrollTo().assertIsDisplayed().assert(isButton())
        pill.performClick()
        compose.waitForIdle()
        compose.onNode(hasEditableText("75.00")).assertExists()
        compose.onNodeWithText("Suggested: £75").assertDoesNotExist()
        compose.onNodeWithText("Shows your estimated spend against this at the top of the list and in Shopping Mode.").assertExists()
    }

    @Test
    fun `no suggestion without enough receipts`() {
        show()
        compose.onNodeWithText("Suggested", substring = true).assertDoesNotExist()
        compose.onNodeWithText("£").assertExists()
        compose.onNodeWithText("e.g. 80.00").assertExists()
    }

    @Test
    fun `Cancel closes the sheet, and the title is a heading`() {
        show()
        compose.onNode(hasText("New List") and isHeading()).assertIsDisplayed()
        compose.onNode(hasText("Cancel") and isButton()).performClick()
        assertEquals(listOf("cancel"), calls)
    }

    @Test
    fun `with the largest text in dark mode the name and Create stay reachable`() {
        // ClearlistUITests testLargeTextDarkModeCreationAndSettingsRemainUsable, the sheet's half.
        show(dark = true, fontScale = 2f)
        compose.onNodeWithTag(NEW_LIST_NAME_TAG).assertIsDisplayed().performTextInput("Large Text")
        compose
            .onNodeWithTag(CREATE_LIST_TAG)
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf("create Large Text"), calls)
    }
}
