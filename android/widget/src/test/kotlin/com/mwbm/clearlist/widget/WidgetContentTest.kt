package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.testing.unit.assertHasRunCallbackClickAction
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.assertHasNoClickAction
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant

/**
 * What the widget draws in each size, as Glance composes it (iOS `SmallWidgetView`, `MediumWidgetView`,
 * `LargeWidgetView`, `WidgetEmptyStateView`; ClearList PR #3's countdown row): its words, and what a tap does.
 */
@RunWith(AndroidJUnit4::class)
class WidgetContentTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val scope = WidgetFixtures.SCOPE
    private val groceries =
        WidgetListSnapshot.SAMPLE.copy(
            id = "0a1b2c3d-0000-4000-8000-000000000001",
            isReadOnly = false,
            accountScope = scope,
        )

    private val small = DpSize(170.dp, 170.dp)
    private val medium = DpSize(364.dp, 170.dp)
    private val large = DpSize(364.dp, 382.dp)

    private fun data(vararg lists: WidgetListSnapshot) = WidgetData(lists.toList(), groceryId = "")

    private fun open(id: String) = Intent(Intent.ACTION_VIEW, "clearlist://list?id=$id".toUri()).setPackage(context.packageName)

    @Test
    fun `the launcher's size picks iOS's family`() {
        assertEquals(ClearlistWidget.Family.SMALL, ClearlistWidget.family(DpSize(110.dp, 110.dp)))
        assertEquals(ClearlistWidget.Family.SMALL, ClearlistWidget.family(DpSize(249.dp, 400.dp)))
        assertEquals(ClearlistWidget.Family.MEDIUM, ClearlistWidget.family(DpSize(250.dp, 110.dp)))
        assertEquals(ClearlistWidget.Family.MEDIUM, ClearlistWidget.family(DpSize(364.dp, 249.dp)))
        assertEquals(ClearlistWidget.Family.LARGE, ClearlistWidget.family(DpSize(250.dp, 250.dp)))
    }

    @Test
    fun `the small widget shows the count left in its ring, the list's emoji and name, and opens the list`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(small)
            provideComposable { WidgetBody(data(groceries), null, now) }
            onNode(hasText("6")).assertExists()
            onNode(hasText("left")).assertExists()
            onNode(hasText("🛒")).assertExists()
            onNode(hasText("Groceries")).assertExists()
            onNode(hasTestTag(WIDGET_TAG)).assertHasStartActivityClickAction(open(groceries.id))
        }

    @Test
    fun `with a budget the small widget shows how much of it the list will spend`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(small)
            provideComposable { WidgetBody(data(groceries.copy(budget = 40.0, estimatedSpend = 34.0)), null, now) }
            onNode(hasText("85%")).assertExists()
            onNode(hasText("budget")).assertExists()
        }

    @Test
    fun `the medium widget lists four items still to get with their amounts`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(medium)
            provideComposable { WidgetBody(data(groceries), null, now) }
            onNode(hasText("6 left")).assertExists()
            listOf("Milk", "Broccoli", "Cheddar", "Orange Juice").forEach { onNode(hasText(it)).assertExists() }
            onNode(hasText("Pasta")).assertDoesNotExist()
            onNode(hasText("Eggs")).assertDoesNotExist()
            onNode(hasText("2 L")).assertExists()
            onNode(hasText("200 g")).assertExists()
            onNode(hasTestTag(WIDGET_TAG)).assertHasStartActivityClickAction(open(groceries.id))
        }

    @Test
    fun `under a countdown a day or more out the medium widget gives one row to the time to go`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(medium)
            val event = now.plus(Duration.ofDays(2).plusHours(14).plusMinutes(30))
            provideComposable { WidgetBody(data(groceries.copy(eventDate = event)), null, now) }
            onNode(hasText("2 days, 14 hrs")).assertExists()
            onNode(hasText("Cheddar")).assertExists()
            onNode(hasText("Orange Juice")).assertDoesNotExist()
        }

    @Test
    fun `in its final day the countdown ticks on the home screen, then says it's time`() {
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(medium)
            provideComposable { WidgetBody(data(groceries.copy(eventDate = now.plus(Duration.ofHours(5)))), null, now) }
            onNode(hasTestTag(COUNTDOWN_TIMER_TAG)).assertExists()
            onNode(hasText("Cheddar")).assertExists()
            onNode(hasText("Orange Juice")).assertDoesNotExist()
        }
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(large)
            provideComposable { WidgetBody(data(groceries.copy(eventDate = now.minusSeconds(600))), null, now) }
            onNode(hasText("It's time!")).assertExists()
            onNode(hasTestTag(COUNTDOWN_TIMER_TAG)).assertDoesNotExist()
        }
    }

    @Test
    fun `a large widget's rows tick their items for the list's account`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(large)
            provideComposable { WidgetBody(data(groceries), null, now) }
            onNode(hasText("6 left")).assertExists()
            // The ones to get first, then the ticked ones.
            listOf("Milk", "Broccoli", "Cheddar", "Orange Juice", "Pasta", "Tomatoes", "Eggs", "Sourdough").forEach {
                onNode(hasText(it)).assertExists()
            }
            onNode(hasTestTag(rowTag("1"))).assertHasRunCallbackClickAction<ToggleItemAction>(
                actionParametersOf(
                    ToggleItemAction.LIST_ID to groceries.id,
                    ToggleItemAction.ITEM_ID to "1",
                    ToggleItemAction.IS_CHECKED to false,
                    ToggleItemAction.ACCOUNT_SCOPE to scope,
                ),
            )
            onNode(hasTestTag(WIDGET_TAG)).assertHasStartActivityClickAction(open(groceries.id))
        }

    /**
     * What's composed. Glance drops a container's children past the tenth only as it draws them, which this test
     * environment doesn't: WidgetScreenshotTest catches rows or the bar lost that way.
     */
    @Test
    fun `the large widget has eight rows and its progress bar, seven under a countdown, and the medium its line`() {
        val items = (1..10).map { WidgetItemSnapshot("$it", "Item $it", "", 1.0, "each", isChecked = false) }
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(large)
            provideComposable { WidgetBody(data(groceries.copy(items = items)), null, now) }
            (1..8).forEach { onNode(hasTestTag(rowTag("$it"))).assertExists() }
            onNode(hasTestTag(rowTag("9"))).assertDoesNotExist()
            onNode(hasTestTag(PROGRESS_TAG)).assertExists()
        }
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(large)
            provideComposable { WidgetBody(data(groceries.copy(items = items, eventDate = now.plusSeconds(60))), null, now) }
            (1..7).forEach { onNode(hasTestTag(rowTag("$it"))).assertExists() }
            onNode(hasTestTag(rowTag("8"))).assertDoesNotExist()
            onNode(hasTestTag(PROGRESS_TAG)).assertExists()
        }
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(medium)
            provideComposable { WidgetBody(data(groceries.copy(items = items, eventDate = now.plusSeconds(60))), null, now) }
            onNode(hasText("Item 3")).assertExists()
            onNode(hasText("Item 4")).assertDoesNotExist()
            onNode(hasTestTag(ACCENT_LINE_TAG)).assertExists()
        }
    }

    @Test
    fun `a view-only list's rows can't be ticked and show a bullet, and it offers no plus`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(large)
            val viewing = groceries.copy(isReadOnly = true, canAdd = false, items = groceries.items.map { it.copy(tick = "refused") })
            provideComposable { WidgetBody(data(viewing), null, now) }
            onNode(hasText("Milk")).assertExists()
            onNode(hasTestTag(rowTag("1"))).assertHasNoClickAction()
            // A bullet on each row that can't be ticked: the six unticked ones the large widget shows (ticked rows have their own glyph).
            onAllNodes(hasTestTag(BULLET_TAG)).assertCountEquals(6)
            onNode(hasTestTag(PLUS_TAG)).assertDoesNotExist()
        }

    private val chores = WidgetFixtures.chores

    @Test
    fun `a large row ticks only where its tick says a tap does something`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(large)
            provideComposable { WidgetBody(data(chores), null, now) }
            // Allowed, and a tick that asks for approval, are buttons.
            onNode(hasTestTag(rowTag("1"))).assertHasRunCallbackClickAction<ToggleItemAction>(
                actionParametersOf(
                    ToggleItemAction.LIST_ID to chores.id,
                    ToggleItemAction.ITEM_ID to "1",
                    ToggleItemAction.IS_CHECKED to false,
                    ToggleItemAction.ACCOUNT_SCOPE to scope,
                ),
            )
            onNode(hasTestTag(rowTag("2"))).assertHasRunCallbackClickAction<ToggleItemAction>(
                actionParametersOf(
                    ToggleItemAction.LIST_ID to chores.id,
                    ToggleItemAction.ITEM_ID to "2",
                    ToggleItemAction.IS_CHECKED to false,
                    ToggleItemAction.ACCOUNT_SCOPE to scope,
                ),
            )
            // A tick waiting for approval has a clock and no tap target; a refused row a bullet and none.
            onNode(hasTestTag(rowTag("3"))).assertHasNoClickAction()
            onNode(hasTestTag(rowTag("4"))).assertHasNoClickAction()
            onNode(hasTestTag(BULLET_TAG)).assertExists()
        }

    @Test
    fun `chips name who it is for and who added it, short`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(large)
            provideComposable { WidgetBody(data(chores), null, now) }
            // "You" for the person's own: the bins and the cat.
            onAllNodes(hasText("You")).assertCountEquals(2)
            onNode(hasText("Mia")).assertExists()
            // The first word, cut to ten characters; the adder after a plus.
            onNode(hasText("Alexandria")).assertExists()
            onNode(hasText("+ Alex")).assertExists()
            onNode(hasText("+ Bartholome")).assertExists()
            onNode(hasText("+ Bartholomew")).assertDoesNotExist()
        }

    @Test
    fun `the medium widget shows the assignee only, and the plus where the person can add`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(medium)
            provideComposable { WidgetBody(data(chores), null, now) }
            onNode(hasText("Mia")).assertExists()
            onNode(hasText("+ Alex")).assertDoesNotExist()
            onNode(hasTestTag(PLUS_TAG)).assertHasStartActivityClickAction(
                Intent(Intent.ACTION_VIEW, "clearlist://add?list=${chores.id}".toUri()).setPackage(context.packageName),
            )
        }

    @Test
    fun `no plus where the person can't add, or where the snapshot doesn't say`() {
        for (canAdd in listOf(false, null)) {
            runGlanceAppWidgetUnitTest {
                setContext(context)
                setAppWidgetSize(medium)
                provideComposable { WidgetBody(data(groceries.copy(canAdd = canAdd)), null, now) }
                onNode(hasTestTag(PLUS_TAG)).assertDoesNotExist()
            }
        }
    }

    @Test
    fun `hidden names are dots, with the counts left, and a screen reader hears no name`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(medium)
            provideComposable { WidgetBody(data(chores), null, now, hide = true) }
            onNode(hasText("Home chores")).assertDoesNotExist()
            onNode(hasText("Take out bins")).assertDoesNotExist()
            onNode(hasText("Mia")).assertDoesNotExist()
            onNode(hasText("🧹")).assertDoesNotExist()
            onAllNodes(hasText(HIDDEN_NAME))[0].assertExists()
            // "5 left" is a count, not a name.
            onNode(hasText("5 left")).assertExists()
        }

    @Test
    fun `the small widget hides its emoji and name too`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(small)
            provideComposable { WidgetBody(data(groceries), null, now, hide = true) }
            onNode(hasText("Groceries")).assertDoesNotExist()
            onNode(hasText("🛒")).assertDoesNotExist()
            onNode(hasText("6")).assertExists()
        }

    @Test
    fun `only a lock screen host hides names`() {
        val keyguard =
            android.os.Bundle().apply {
                putInt(
                    android.appwidget.AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY,
                    android.appwidget.AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD,
                )
            }
        val home =
            android.os.Bundle().apply {
                putInt(
                    android.appwidget.AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY,
                    android.appwidget.AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,
                )
            }
        assertEquals(true, ClearlistWidget.isKeyguardHost(keyguard))
        assertEquals(false, ClearlistWidget.isKeyguardHost(home))
        assertEquals(false, ClearlistWidget.isKeyguardHost(android.os.Bundle()))
    }

    @Test
    fun `everything ticked reads Done, in the ring and in the header`() {
        val done = groceries.copy(items = groceries.items.map { it.copy(isChecked = true) })
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(small)
            provideComposable { WidgetBody(data(done), null, now) }
            onNode(hasText("Done")).assertExists()
        }
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(medium)
            provideComposable { WidgetBody(data(done), null, now) }
            onNode(hasText("Done")).assertExists()
            // The ticked rows are still listed.
            onNode(hasText("Milk")).assertExists()
        }
    }

    @Test
    fun `a list with no items says where to add them`() {
        val empty = groceries.copy(items = emptyList())
        for (size in listOf(small, medium, large)) {
            runGlanceAppWidgetUnitTest {
                setContext(context)
                setAppWidgetSize(size)
                provideComposable { WidgetBody(data(empty), null, now) }
                onNode(hasText("Add items in ClearList")).assertExists()
            }
        }
    }

    @Test
    fun `the chosen list is shown, and the primary list when it's gone`() {
        val party = groceries.copy(id = "0a1b2c3d-0000-4000-8000-000000000002", name = "Party", emoji = "🎉", isPinned = false)
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(small)
            provideComposable { WidgetBody(data(groceries, party), party.id.uppercase(), now) }
            onNode(hasText("Party")).assertExists()
        }
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(small)
            provideComposable { WidgetBody(data(groceries, party), "deleted", now) }
            onNode(hasText("Groceries")).assertExists()
        }
    }

    @Test
    fun `with no lists the widget asks to open the app`() =
        runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(medium)
            provideComposable { WidgetBody(WidgetData.EMPTY, null, now) }
            onNode(hasText("Open ClearList to sync lists")).assertExists()
        }

    private fun spoken(
        budget: Double? = null,
        spend: Double? = null,
        checked: Int = 3,
        total: Int = 8,
    ) = context.spokenSummary(
        groceries.copy(
            name = "Groceries",
            budget = budget,
            estimatedSpend = spend,
            items = (0 until total).map { WidgetItemSnapshot("$it", "Item $it", "🥛", 1.0, "", it < checked) },
        ),
    )

    @Test
    fun `a list reads as one sentence`() {
        assertEquals("Groceries, 3 of 8 collected", spoken())
    }

    @Test
    fun `a budget reads as percent used`() {
        assertEquals("Groceries, 45 percent of budget used", spoken(budget = 200.0, spend = 90.0))
        assertEquals("Groceries, 150 percent of budget used", spoken(budget = 100.0, spend = 150.0))
    }
}
