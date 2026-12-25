package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.BookingSaid
import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.di.TestServer
import com.mwbm.clearlist.feature.trip.TripSeed
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Provider
import kotlin.time.Duration

/**
 * The reference journeys of docs/clearlist-v2/BRIEF.md §11 (iOS `JourneyUITests`), each from start to end through the
 * real screens on the app's Hilt graph, with a scripted server: no network and no model. A step that can't be shown is
 * not faked; the journey stops before it and the comment says why. The table in docs/clearlist-v2/ACCEPTANCE.md repeats
 * those limits.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class, qualifiers = "w402dp-h874dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class JourneyFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var server: TestServer

    @Inject lateinit var sessions: SessionStore

    // Through a provider: the auth client reads the session when it is made.
    @Inject lateinit var lists: Provider<ListStore>

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val canned = Canned()

    @Before
    fun setUp() {
        assumeTrue(BuildConfig.DEBUG)
        hilt.inject()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.V2_SHELL, true)
        }
        server.script(canned)
    }

    private fun signIn() {
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT.uppercase())))
    }

    private fun startOn(screen: StartScreen) = runBlocking { settings.set(AppSetting.V2_START_SCREEN, screen) }

    private fun launch(vararg extras: Pair<String, String>) {
        scenario?.close()
        val intent = Intent(context, MainActivity::class.java)
        extras.forEach { intent.putExtra(it.first, it.second) }
        scenario = ActivityScenario.launch(intent)
        compose.waitForIdle()
    }

    private fun back() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    // region A. Lists first

    /** Not shown: an upgrade over V1's data (`UpgradeSafetyTest`), a scan (camera and server), sharing. */
    @Test
    fun `journey A, lists first`() {
        launch()
        // Home first, so that opening on Lists afterwards is the person's choice and not the default.
        chooseStartScreen("Home")
        launch()
        waitFor("opens on Home") { shown("dashboard") }
        chooseStartScreen("Lists")
        launch()
        waitFor("opens on Lists") { shown("new-list") && !shown("dashboard") }

        click("new-list")
        type("new-list-name", "Weekly")
        click("create-list")
        waitFor("the new list opens") { shown("add-item") }
        for (item in listOf("Milk", "Bread", "Eggs")) {
            type("add-item", item)
            compose.onAllNodesWithTag("add-item").onFirst().performImeAction()
            waitFor("$item is on the list") { shown("item-toggle-$item") }
        }
        click("item-toggle-Milk")
        waitFor("Milk is stored as collected") { items("Weekly").single { it.name == "Milk" }.isChecked }

        clickText("Start Shopping")
        waitFor("a solo start or shopping mode") { shown("start-shopping-solo") || describes("Close Shopping Mode") }
        if (shown("start-shopping-solo")) click("start-shopping-solo")
        waitFor("shopping mode shows what is left") { describes("Close Shopping Mode") && showsText("Bread") }
        compose.onNodeWithContentDescription("Close Shopping Mode").performClick()
        waitFor("back on the list") { shown("add-item") }
        back()

        launch()
        waitFor("still opens on Lists") { shown("new-list") }
        assertEquals(listOf("Bread", "Eggs", "Milk"), items("Weekly").map { it.name }.sorted())
        assertTrue(items("Weekly").single { it.name == "Milk" }.isChecked)
        startOn(StartScreen.HOME)
        launch()
        click("home-settings")
        click("settings-insights")
        waitFor("spending is under Insights") { showsText("Insights") }
        assertTrue("No model or assistant was asked for", canned.assistantOps.none { it == "ask" })
    }

    // endregion

    // region B. Travel through capture

    /** Not shown: the share sheet, reading a real PDF or screenshot (a model), live prices, a second person on the trip. */
    @Test
    fun `journey B, travel through capture`() {
        signIn()
        startOn(StartScreen.HOME)
        smartFiling()
        runBlocking { lists.get().insertList(ClearList(id = DAYS_OUT, name = "Days Out", backupAccountScope = ACCOUNT), emptyList()) }
        launch("clearlist.uiTestSeedTrip" to "YES")
        waitFor("the seeded trip") { items(TripSeed.LONDON_NAME).any { it.name == "British Museum" } }
        giveTheTripItsFacts()
        launch()

        waitFor("Home shows the real cancel-by date") { exists(tagStartsWith("home-card-cancelBy")) }

        // Captured things wait for review: one is moved to a list, the other makes its own trip.
        click("inbox-button")
        waitFor("both captures") { shown("inbox-suggestion-$CONCERT") || scrolledTo("inbox-suggestion-$CONCERT") }
        saveToDaysOut(CONCERT)
        waitFor("the stay suggests its own trip") { scrolledTo("inbox-save-to-$STAY") }
        assertTrue(describesStarting("Make new trip"))
        click("inbox-save-to-$STAY")
        waitFor("where it went, with Undo") { shown("inbox-filed") }
        click("inbox-filed-close")
        click("inbox-done")

        waitFor("back on Home") { shown("dashboard") }
        compose.onAllNodes(tagStartsWith("home-card-cancelBy")).onFirst().performClick()
        // The card opens the trip at the plan's own day; Back leads out to the trip and its hub.
        waitFor("the card opens the plan's day") { !shown("dashboard") && showsText("British Museum") }
        repeat(2) { if (!scrolledTo("trip-hub")) back() }
        waitFor("the trip's hub") { scrolledTo("trip-hub") }

        // A pasted confirmation is reviewed and added; the same one again adds nothing twice.
        readBooking()
        click("booking-add")
        waitFor("added") { shown("booking-added") }
        val added = tripItems().size
        readBooking()
        waitFor("every row is already in the trip") {
            (0..1).all { compose.onAllNodesWithTag("booking-duplicate-$it", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }
        click("booking-cancel")
        if (showsText("Discard")) clickText("Discard")
        waitFor("closed") { !shown("booking-import") }
        assertEquals("Nothing was added twice", added, tripItems().size)

        // Where to stay is offered but not opened: its sheet draws MapLibre's native map, which can't load on the JVM
        // (`TripHubScreenTest` compares and adds).
        waitFor("where to stay is offered") { scrolledTo("trip-hub-stay") }

        // An amended confirmation: the difference is shown and only what is accepted changes.
        click("trip-hub-booking-British Museum")
        click("plan-compare-booking")
        waitFor("the cost that differs") { scrolledTo("booking-change-cost") }
        click("booking-accept-cost")
        waitFor("only the cost changed") { tripItems().single { it.name == "British Museum" }.costMinor == 2_600L }
    }

    // endregion

    // region C. Dinner party

    /**
     * The one request reaches Ask and stops before Send: the plan it would draft needs a model, and no card summarises
     * the request on the device (a finding, see ACCEPTANCE.md). The dinner is then planned by hand. Not shown: sharing
     * with a group and three cooks on three phones (`CookingEngineTest`, `CookingScreensTest`).
     */
    @Test
    fun `journey C, dinner party`() {
        signIn()
        startOn(StartScreen.HOME)
        launch()
        ask("Plan a dinner party for 8 on Saturday at 7pm with a £100 budget")
        waitFor("nothing is planned before the agreement") { shown("ask-continue") }
        assertTrue(canned.assistantOps.none { it == "ask" })

        startOn(StartScreen.LISTS)
        launch()
        click("recipes-button")
        click("recipes-add")
        click("recipes-add-hand")
        type("recipe-form-title", "Lamb")
        type("recipe-form-servings", "2")
        type("recipe-form-ingredient-1", "200 g spaghetti")
        type("recipe-form-step-1", "Boil the pasta for 10 minutes")
        // A step is timed by the Minutes box behind its timer; a time in the words is only offered as a suggestion.
        click("recipe-form-step-timer-1")
        type("recipe-form-step-minutes-1", "10")
        click("recipe-form-save")
        waitFor("the saved recipe opens") { shown("recipe-title") }

        startOn(StartScreen.HOME)
        launch()
        clickText("Folders")
        waitFor("Folders") { shown("groups-home") }
        click(if (shown("groups-empty-new-project")) "groups-empty-new-project" else "groups-new-project")
        type("project-name", "Supper")
        click("project-type")
        clickText("Dinner party")
        click("project-save")
        click("project-review")
        waitFor("review") { shown("dinner-title") }
        waitFor("guests") { scrolledTo("dinner-guests") }
        repeat(8) { compose.onNodeWithContentDescription("More servings").performScrollTo().performClick() }
        click("dinner-add-recipe")
        clickText("Lamb")
        waitFor("two servings' 200 g is 800 g for eight") { showsText("800 g spaghetti") }
        click("dinner-add-job")
        type("dinner-job", "Lay the table")
        type("dinner-budget", "100")
        waitFor("money") { scrolledTo("dinner-money") }
        assertTrue("A missing price is said, not made up", showsText("no price"))
        click("dinner-save")
        waitFor("saved as one project") { shown("project-page") }
        click("item-toggle-Lay the table")

        startOn(StartScreen.LISTS)
        launch()
        click("recipes-button")
        click("recipe-row-Lamb")
        click("recipe-start-cooking")
        // Straight to the first step, its timer already set to the step's time.
        waitFor("cooking") { shown("cooking-timer-button") }
        assertTrue(showsText("Start 10 Min Timer"))
        click("cooking-timer-button")
        waitFor("the step's own timer runs") { showsText("Pause") }
        assertTrue("The timer doesn't mark the step done: the cook does", showsText("Finish"))
    }

    // endregion

    // region D. Learn without bothering

    /** Not shown: the rule not firing for a revoked group or a hostile document (server: `inbox-rules-policy`, `inbox-destinations`). */
    @Test
    fun `journey D, learning`() {
        signIn()
        startOn(StartScreen.HOME)
        smartFiling()
        canned.repeats = true
        runBlocking { lists.get().insertList(ClearList(id = DAYS_OUT, name = "Days Out", backupAccountScope = ACCOUNT), emptyList()) }
        launch()
        click("inbox-button")
        waitFor("the fourth") { scrolledTo("inbox-suggestion-$FOURTH") }
        assertFalse("Nothing learned yet", text("inbox-suggestion-$FOURTH").contains("Days Out"))

        listOf(CONCERT, SECOND, THIRD).forEach(::saveToDaysOut)

        // The open inbox works its suggestions out again after each choice.
        waitFor("the fourth again") { scrolledTo("inbox-suggestion-$FOURTH") }
        waitFor("learned, with its reason") {
            text("inbox-suggestion-$FOURTH").let { "Days Out" in it && "You saved the last 3" in it }
        }
        waitFor("an unrelated thing is not caught") { scrolledTo("inbox-suggestion-$STAY") }
        assertFalse(text("inbox-suggestion-$STAY").contains("Days Out"))

        waitFor("what I learned") { scrolledTo("inbox-learned-card-open") }
        click("inbox-learned-card-open")
        val forget = tagStartsWith("inbox-learned-forget-")
        waitFor("what was learned is listed") { exists(forget) }
        repeat(4) {
            if (exists(forget)) {
                compose
                    .onAllNodes(forget)
                    .onFirst()
                    .performScrollTo()
                    .performClick()
            }
            compose.waitForIdle()
        }
        waitFor("forgotten") { !exists(forget) }
        back()
        waitFor("the fourth once more") { scrolledTo("inbox-suggestion-$FOURTH") }
        waitFor("no longer learned") { "You saved" !in text("inbox-suggestion-$FOURTH") }
    }

    // endregion

    // region E. Ask

    /** Not shown: Siri or an assistant on a device, a real answer (needs the model) and a refused microphone. */
    @Test
    fun `journey E, ask and commands`() {
        signIn()
        startOn(StartScreen.HOME)
        runBlocking { lists.get().insertList(ClearList(id = DAYS_OUT, name = "Days Out", backupAccountScope = ACCOUNT), emptyList()) }
        launch("clearlist.uiTestSeedTrip" to "YES")
        waitFor("the seeded trip") { list(TripSeed.TRIP_NAME) != null }
        runBlocking { lists.get().insertList(ClearList(name = "Groceries", backupAccountScope = ACCOUNT), emptyList()) }

        ask("add milk to groceries")
        waitFor("done on the device, with Undo") { hasButton("Undo") }
        assertTrue("No model is asked", canned.assistantOps.none { it == "ask" })
        waitFor("milk is there") { items("Groceries").any { it.name.equals("milk", true) } }
        clickText("Undo")
        waitFor("undone") { items("Groceries").none { it.name.equals("milk", true) } }

        ask("What is left to do before our Spring tour trip?")
        waitFor("agreement first") { shown("ask-continue") }
        click("ask-continue")
        waitFor("what goes is shown first") { shown("ask-preview") }
        assertTrue(showsText("Spring tour, a trip"))
        assertFalse("Only the trip, not the whole account", showsText("Groceries, a"))
        assertTrue(canned.assistantOps.none { it == "ask" })
        clickText("Done")
        waitFor("closed") { !shown("ask-sheet") }

        ask("add Theatre tickets to groceries")
        waitFor("added") { items("Groceries").any { it.name == "Theatre tickets" } }
        ask("Move my theatre booking into the Spring tour trip")
        waitFor("a move is offered, not made") { hasButton("Move") }
        assertTrue(items("Groceries").any { it.name == "Theatre tickets" })
        clickText("Move")
        waitFor("moved") { tripItems().any { it.name == "Theatre tickets" } && items("Groceries").none { it.name == "Theatre tickets" } }
        clickText("Undo")
        waitFor("moved back") { items("Groceries").any { it.name == "Theatre tickets" } }

        // The service down: the question says so, and a list still takes an item.
        canned.outage = true
        ask("What should I cook with my groceries?")
        waitFor("the preview or a choice") { shown("ask-preview") || shown("ask-option-0") }
        if (shown("ask-option-0")) click("ask-option-0")
        click("ask-send")
        waitFor("the failure is said") { hasButton("Try Again") }
        clickText("Done")
        waitFor("closed again") { !shown("ask-sheet") }
        ask("add bread to groceries")
        waitFor("the command is shown first") { showsText("Add bread to Groceries?") }
        assertTrue(items("Groceries").none { it.name.equals("bread", true) })
        clickText("Add")
        waitFor("lists work without the service") { items("Groceries").any { it.name.equals("bread", true) } }
    }

    // endregion

    // region F. Abuse and privacy

    /** Not shown: a model reading the hostile text, a revoked member, retries against limits and account deletion (server). */
    @Test
    fun `journey F, abuse`() {
        signIn()
        startOn(StartScreen.HOME)
        runBlocking { lists.get().insertList(ClearList(id = DAYS_OUT, name = "Days Out", backupAccountScope = ACCOUNT), emptyList()) }
        launch("clearlist.uiTestSeedTrip" to "YES")
        waitFor("the seeded trip") { list(TripSeed.TRIP_NAME) != null }
        ask("share my groceries")
        waitFor("words alone share nothing") { hasButton("Add as Item") }
        assertTrue("And nothing is sent", canned.assistantOps.none { it == "ask" })

        canned.hostile = true
        clickText("Lists")
        waitFor("the trip's row") { scrolledTo("list-${TripSeed.TRIP_NAME}") }
        click("list-${TripSeed.TRIP_NAME}")
        waitFor("the trip") { shown("trip-overview") }
        val before = tripItems().size
        readBooking()
        waitFor("the row") { scrolledTo("booking-row-0") }
        val row = text("booking-row-0")
        assertTrue("Shown as written, not obeyed or formatted: $row", "**Ritz** _London_" in row)
        assertFalse("Hidden characters are removed", row.any { it == '\u200B' || it == '\u202E' })
        assertFalse(row, "evil" in row || "+44" in row)
        click("booking-cancel")
        if (showsText("Discard")) clickText("Discard")
        waitFor("closed") { !shown("booking-import") }
        assertEquals("Nothing was added", before, tripItems().size)
    }

    // endregion

    // region Steps

    private fun chooseStartScreen(title: String) {
        if (shown("home-settings")) {
            click("home-settings")
        } else {
            waitFor("Settings") { describes("Settings") }
            compose.onNodeWithContentDescription("Settings").performClick()
        }
        click("v2-start")
        waitFor("the menu") { exists(hasText(title) and hasAnyAncestor(isPopup())) }
        compose.onAllNodes(hasText(title) and hasAnyAncestor(isPopup())).onFirst().performClick()
        waitFor("chosen") { settings[AppSetting.V2_START_SCREEN].raw.equals(title, true) }
    }

    private fun smartFiling() = runBlocking { InboxSmartFiling.setEnabled(settings, true) }

    private fun ask(words: String) {
        waitFor("Home's field") { exists(hasSetTextAction()) }
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput(words)
        compose.onAllNodes(hasSetTextAction()).onFirst().performImeAction()
        compose.waitForIdle()
    }

    private fun saveToDaysOut(action: String) {
        waitFor("$action can be changed") { scrolledTo("inbox-change-$action") }
        click("inbox-change-$action")
        waitFor("the picker") { shown("inbox-picker-save") }
        click("inbox-picker-place-$DAYS_OUT")
        click("inbox-picker-calendar")
        compose.onNodeWithTag("inbox-picker-calendar").assertIsOff()
        click("inbox-picker-save")
        waitFor("where it went, with Undo") { shown("inbox-filed") }
        click("inbox-filed-close")
    }

    /** Trip ▸ More ▸ Import Booking…, a pasted made-up confirmation, to the review. */
    private fun readBooking() {
        click("trip-more")
        click("trip-import-booking")
        type("booking-text", "Booking confirmation: The Zetter Townhouse, London. Check-in 15:00, reference ZT4821.")
        click("booking-read")
        waitFor("the notice or the review") { shown("booking-ai-notice-continue") || shown("booking-review") }
        if (shown("booking-ai-notice-continue")) click("booking-ai-notice-continue")
        waitFor("the review") { shown("booking-review") }
    }

    /** Two travellers and a budget aren't needed here: the museum's cancel-by date and what a message said it costs. */
    private fun giveTheTripItsFacts() {
        val london = checkNotNull(list(TripSeed.LONDON_NAME))
        val museum = items(TripSeed.LONDON_NAME).single { it.name == "British Museum" }
        val today = LocalDate.now(ZoneId.of("Europe/London"))
        val visit = today.plusDays(TripSeed.FIRST_DAY_OFFSET)
        runBlocking {
            lists.get().edit(london.key) { _ ->
                val it = checkNotNull(item(museum.id))
                saveItem(
                    it.copy(
                        cancelByText = "${visit.minusDays(1)} 18:00 Europe/London",
                        bookingSaidJson =
                            BookingSaid(
                                BookingFacts(
                                    type = "activity",
                                    reference = "ABC123",
                                    startDate = "$visit",
                                    startTime = "10:30",
                                    startZone = "Europe/London",
                                    costMinor = 2600,
                                    currency = "GBP",
                                ),
                                10,
                            ).text,
                    ),
                )
            }
        }
    }

    // endregion

    // region Reading the screen and the store

    private fun waitFor(
        what: String,
        condition: () -> Boolean,
    ) {
        try {
            compose.waitUntil(15_000) {
                MainLooper.idle()
                Thread.sleep(5)
                condition()
            }
        } catch (timeout: Throwable) {
            shadowOf(Looper.getMainLooper()).idle()
            throw AssertionError("Waited for: $what", timeout)
        }
    }

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun showsText(words: String) = exists(hasText(words, substring = true))

    private fun hasButton(words: String) = exists(hasText(words) and hasClickAction())

    private fun describes(words: String) = compose.onAllNodesWithContentDescription(words).fetchSemanticsNodes().isNotEmpty()

    private fun describesStarting(words: String) =
        compose.onAllNodesWithContentDescription(words, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun tagStartsWith(prefix: String) =
        SemanticsMatcher("tag starts with $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true }

    /** A lazy list is scrolled until the tag is built; true once it is there. */
    private fun scrolledTo(tag: String): Boolean {
        if (shown(tag)) return true
        for (index in 0 until compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size) {
            runCatching { compose.onAllNodes(hasScrollToNodeAction())[index].performScrollToNode(hasTestTag(tag)) }
            if (shown(tag)) return true
        }
        return false
    }

    private fun click(tag: String) {
        waitFor(tag) { scrolledTo(tag) }
        val node = compose.onAllNodesWithTag(tag).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        compose.waitForIdle()
    }

    private fun clickText(words: String) {
        waitFor(words) { hasButton(words) }
        val node = compose.onAllNodes(hasText(words) and hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        compose.waitForIdle()
    }

    private fun type(
        tag: String,
        words: String,
    ) {
        waitFor(tag) { scrolledTo(tag) }
        val field = compose.onAllNodes(hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))).onFirst()
        runCatching { field.performScrollTo() }
        field.performTextInput(words)
        compose.waitForIdle()
    }

    /** Every word under a tag, merged or not. */
    private fun text(tag: String): String =
        compose
            .onAllNodes(hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .joinToString(" ") { node ->
                val words =
                    node.config
                        .getOrNull(SemanticsProperties.Text)
                        ?.joinToString(" ") { it.text }
                        .orEmpty()
                words + " " +
                    node.config
                        .getOrNull(SemanticsProperties.ContentDescription)
                        ?.joinToString(" ")
                        .orEmpty()
            }

    private fun list(name: String): ClearList? =
        runBlocking {
            val store = lists.get()
            val scope = if (sessions.loadState().session != null) ACCOUNT else GUEST
            (store.activeLists(scope).first() + store.archivedLists(scope).first()).firstOrNull { it.name == name }
        }

    private fun items(name: String): List<ListItem> = list(name)?.let { runBlocking { lists.get().items(it.key) } }.orEmpty()

    private fun tripItems(): List<ListItem> = items(TripSeed.TRIP_NAME) + items(TripSeed.LONDON_NAME) + items(TripSeed.PARIS_NAME)

    // endregion

    /** The scripted server: the assistant, the booking reader and the inbox's state and choices (iOS's DEBUG stand-ins). */
    private class Canned : HttpTransport {
        val assistantOps: MutableList<String> = CopyOnWriteArrayList()

        @Volatile var outage = false

        @Volatile var hostile = false

        @Volatile var repeats = false

        private val actions = LinkedHashMap<String, JsonObject>()
        private val imports = LinkedHashMap<String, JsonObject>()
        private var consented = false

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val path = request.url.encodedPath
            val body =
                request.body
                    ?.let { Buffer().also(it::writeTo).readUtf8() }
                    ?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
                    ?: JsonObject(emptyMap())
            return when {
                path == "/functions/v1/assistant" -> assistant(body)
                path == "/functions/v1/parse-receipt" -> booking()
                path.startsWith("/rest/v1/rpc/inbox_") -> inbox(path.substringAfterLast('/'), body)
                else -> throw IOException("Offline: nothing canned for $path")
            }
        }

        private fun ok(body: String) = HttpResponse(200, body)

        private fun assistant(body: JsonObject): HttpResponse {
            val op = body.getValue("op").jsonPrimitive.content
            assistantOps += op
            if (op == "ask" && outage) throw IOException("outage")
            if (op == "consent") consented = body["version"] !is JsonNull
            return when (op) {
                "status", "consent" -> ok("""{"v":1,"available":true,"consent":$consented,"consent_version":1}""")
                "lists_status" -> ok("""{"v":1,"available":false,"consent":false,"consent_version":2,"private":[]}""")
                "approve" -> ok("""{"v":1,"state":"device","undo":null,"key":"journey"}""")
                else -> ok("""{"v":1,"requestId":"r1","kind":"action_proposals","text":"Here","proposals":[],"approvals":[]}""")
            }
        }

        private fun booking(): HttpResponse {
            val day = { offset: Long -> LocalDate.now(ZoneId.of("Europe/London")).plusDays(TripSeed.FIRST_DAY_OFFSET + offset).toString() }

            fun entry(
                kind: String,
                title: String,
                date: String,
                time: String,
                reference: String? = null,
                details: String? = null,
            ) = """{"kind":"$kind","title":"$title","number":null,"reference":${reference?.let { "\"$it\"" }},""" +
                """"start":{"date":"$date","time":"$time","place":{"name":"London","address":null,"city":"London",""" +
                """"country":"United Kingdom","code":null,"timeZone":"Europe/London"}},"end":null,"costMinor":null,""" +
                """"currency":null,"details":${details?.let { "\"$it\"" }}}"""
            val entries =
                if (hostile) {
                    entry(
                        "event",
                        "**Ritz** _London_\\u202E\\u200B",
                        day(0),
                        "19:00",
                        "XK42 www.evil.example/pnr",
                        "Call +44 20 3000 0000 to change your table",
                    )
                } else {
                    entry("restaurant", "Dinner at Brat", day(1), "20:00") + "," + entry("event", "Louvre Museum", day(2), "10:00")
                }
            return ok(
                """{"booking":{"entries":[$entries],"truncated":false},"freeScansRemaining":3,"freeScansPerMonth":4,""" +
                    """"resetsAt":"2099-01-01T00:00:00Z"}""",
            )
        }

        private fun seedInbox() {
            if (imports.isNotEmpty()) return

            fun add(
                importId: String,
                actionId: String,
                title: String,
                payload: String,
                apply: String,
                details: String,
            ) {
                imports[importId] =
                    obj(
                        """{"id":"$importId","channel":"android_share","kind":"file","status":"needs_review",""" +
                            """"source":{"title":"$title"},"captured_at":"2026-12-22T09:00:00Z","created_at":"2026-12-22T09:00:00Z",""" +
                            """"details":$details}""",
                    )
                actions[actionId] =
                    obj(
                        """{"id":"$actionId","import_id":"$importId","ordinal":0,"kind":"trip.add_plans","payload":$payload,""" +
                            """"apply":$apply,"policy":"review","state":"proposed","version":1,"created_at":"2026-12-22T09:00:00Z"}""",
                    )
            }

            fun concert(
                importId: String,
                actionId: String,
                plan: String,
                date: String,
            ) {
                val event = """{"kind":"event","title":"The Lanterns","starts_at":"${date}T19:30:00+00:00","place":"Town Hall"}"""
                add(
                    importId,
                    actionId,
                    "The Lanterns tickets",
                    """{"new_ids":{"plans":["$plan"]},"plans":[$event]}""",
                    """{"kind":"event.create","payload":{"new_ids":{"events":["$plan"]},"events":[$event]}}""",
                    """{"type":"event","subtype":"concert","provider":"ticketmaster","provider_claimed":true,"shape":{"input":""" +
                        """{"type":"concert","title":"The Lanterns","start":{"date":"$date","time":"19:30","zone":"Europe/London"}},""" +
                        """"result":{"decision":"event","reason":"shortItem","problems":[]}},"facts":[{"plan":"$plan","type":"concert",""" +
                        """"title":"The Lanterns","startDate":"$date","startTime":"19:30","startZone":"Europe/London"}]}""",
                )
            }
            concert("11111111-0000-4000-8000-000000000003", CONCERT, "22222222-0000-4000-8000-000000000031", "2027-03-12")
            if (repeats) {
                listOf(SECOND, THIRD, FOURTH).forEachIndexed { index, action ->
                    concert(
                        "11111111-0000-4000-8000-00000000001${index + 1}",
                        action,
                        "22222222-0000-4000-8000-00000000005${index + 1}",
                        "2027-03-1${index + 3}",
                    )
                }
            }
            val stay = """{"kind":"hotel","title":"Harbour Hotel","start_date":"2027-04-02","end_date":"2027-04-04","place":"Whitby"}"""
            val payload =
                """{"new_ids":{"plans":["22222222-0000-4000-8000-000000000041"],"trip":"22222222-0000-4000-8000-000000000042"},""" +
                    """"new_trip":{"title":"Whitby"},"plans":[$stay]}"""
            add(
                "11111111-0000-4000-8000-000000000004",
                STAY,
                "Harbour Hotel booking",
                payload,
                """{"kind":"trip.add_plans","payload":$payload}""",
                """{"type":"travel","subtype":"hotel","shape":{"input":{"type":"hotel","title":"Harbour Hotel",""" +
                    """"start":{"date":"2027-04-02"},"end":{"date":"2027-04-04"},"place":{"city":"Whitby"}},""" +
                    """"result":{"decision":"newTrip","reason":"multiDay","problems":[]}},"facts":[]}""",
            )
        }

        private fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

        private fun JsonObject.with(vararg pairs: Pair<String, JsonElement>) = JsonObject(this + pairs)

        private val unresolved get() = imports.values.count { it.getValue("status").jsonPrimitive.content == "needs_review" }

        private fun reply(id: String): HttpResponse {
            val action = actions.getValue(id)
            val import = imports.getValue(action.getValue("import_id").jsonPrimitive.content)
            return ok(JsonObject(mapOf("action" to action, "import" to import, "unresolved" to JsonPrimitive(unresolved))).toString())
        }

        @Synchronized
        private fun inbox(
            name: String,
            body: JsonObject,
        ): HttpResponse {
            seedInbox()
            val id = (body["p_action"] as? JsonPrimitive)?.content.orEmpty()
            return when (name) {
                "inbox_state", "inbox_state_v2" -> {
                    val extra = if (name == "inbox_state_v2") ""","v":2,"destinations":true""" else ""
                    ok(
                        """{"cursor":"1","more":false,"unresolved":$unresolved,"counts":{},"imports":${JsonArray(
                            imports.values.toList(),
                        )},""" +
                            """"actions":${JsonArray(actions.values.toList())}$extra}""",
                    )
                }
                "inbox_autonomy" ->
                    ok(
                        """[{"type":"event","level":null,"can_file":false},{"type":"travel","level":null,"can_file":true}]""",
                    )
                "inbox_choose" -> {
                    val action = actions.getValue(id)
                    val destination = body.getValue("p_destination").jsonObject.with("shared" to JsonPrimitive(false))
                    actions[id] =
                        action.with(
                            "destination" to destination,
                            "state" to JsonPrimitive("applying"),
                            "claim_device" to body.getValue("p_device"),
                            "version" to JsonPrimitive(2),
                        )
                    reply(id)
                }
                "inbox_ack_choice" -> {
                    val action = actions.getValue(id)
                    actions[id] =
                        action.with(
                            "state" to JsonPrimitive("applied"),
                            "applied_ids" to (body["p_applied"] ?: JsonNull),
                            "version" to JsonPrimitive(3),
                        )
                    val importId = action.getValue("import_id").jsonPrimitive.content
                    imports[importId] = imports.getValue(importId).with("status" to JsonPrimitive("filed"))
                    reply(id)
                }
                else -> throw IOException("Offline: nothing canned for $name")
            }
        }
    }

    private companion object {
        const val ACCOUNT = "0c3d5e2a-6f1b-4c11-9a7e-2b4d6f8a0c1e"
        const val GUEST = "guest"
        const val CONCERT = "11111111-0000-4000-8000-0000000000a3"
        const val STAY = "11111111-0000-4000-8000-0000000000a4"
        const val SECOND = "11111111-0000-4000-8000-0000000000b1"
        const val THIRD = "11111111-0000-4000-8000-0000000000b2"
        const val FOURTH = "11111111-0000-4000-8000-0000000000b3"
        val DAYS_OUT: java.util.UUID = java.util.UUID.fromString("33333333-0000-4000-8000-000000000001")
    }
}
