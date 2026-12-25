package com.mwbm.clearlist.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.BuildConfig
import com.mwbm.clearlist.MainActivity
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ReceiptPhoto
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.dao.ReceiptDao
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.StartScreen
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import com.mwbm.clearlist.feature.receipts.ReceiptTextRecognizer
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.Inject
import com.mwbm.clearlist.R as AppR
import com.mwbm.clearlist.core.designsystem.R as DesignR
import com.mwbm.clearlist.feature.analytics.R as AnalyticsR
import com.mwbm.clearlist.feature.home.R as HomeR
import com.mwbm.clearlist.feature.listdetail.R as ListR
import com.mwbm.clearlist.feature.receipts.R as ReceiptsR
import com.mwbm.clearlist.feature.shopping.R as ShoppingR

/** Scan List's photos for the screen checks: every photo picked opens (Robolectric has no photo library). */
internal val openingImages: ReceiptImages =
    object : ReceiptImages {
        override suspend fun load(uri: Uri): Bitmap = createBitmap(8, 8)

        override fun photo(bitmap: Bitmap): ReceiptPhoto = error("Scan List reads the text itself")
    }

/** Every photo reads as a short shopping list (Robolectric has no ML Kit), Milk's emoji the gallery's (none chosen here). */
internal val listRecognizer =
    ReceiptTextRecognizer { listOf("- milk", "• Bread", "2) bananas", "Greek yoghurt").map { OcrFragment(it, 1f, null) } }

/**
 * The app's main screens on its Hilt graph, seeded the same way every time and reached as a person reaches them: Home,
 * a list, Item Details, Settings, shopping mode and Analytics. The screen checks that run over all of them extend this:
 * right to left in the ar-XB pseudo-locale (M14b), font scale 2.0, touch targets and TalkBack's labels (M14a). Words
 * are looked up in the app's resources rather than written here, so the screens are found in any locale, pseudo-locales
 * included; the seeded data's own words (list and item names) are the same in every locale, as on a phone.
 */
abstract class MainScreensTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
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

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var items: ListItemDao

    @Inject lateinit var receipts: ReceiptDao

    @Inject lateinit var groups: GroupRepository

    /** The app's clock: the receipts Analytics shows are seeded by it. */
    @Inject lateinit var clock: Clock

    protected val context: Context = ApplicationProvider.getApplicationContext()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The screens every check covers, each opened by [open]. */
    enum class Screen(
        val file: String,
    ) {
        HOME("home"),
        LIST("list"),
        ITEM_DETAILS("item-details"),
        SETTINGS("settings"),
        SHOPPING("shopping"),
        ANALYTICS("analytics"),

        /** Groceries' Scan text with camera: Scan List's sources. */
        SCAN_TEXT("scan-text"),

        /**
         * Scan List with a photo's lines to choose from: the photo picker is answered with a photo, which reads as the
         * test's own recogniser has it (the subclass binds one; Robolectric has no ML Kit).
         */
        SCAN_TEXT_PREVIEW("scan-text-preview"),

        /** ClearList V2's Home tab, its Needs attention section's own screen and Customise Home. */
        V2_HOME("v2-home"),

        /** V2's Lists tab: V1's screen over the three tabs, with New list in the bar. */
        V2_LISTS("v2-lists"),
        V2_SECTION("v2-home-section"),
        V2_CUSTOMISE("v2-customise-home"),

        /** V2's Groups tab, with a group. */
        V2_GROUPS("v2-groups"),

        /** Analytics as V2 shows it: Insights, pushed from Settings. */
        V2_INSIGHTS("v2-insights"),
        ;

        /** Offered in debug builds only. */
        val isV2: Boolean get() = name.startsWith("V2_")
    }

    @Before
    fun inject() {
        hilt.inject()
    }

    /** The word [id] says in the app's locale (a pseudo-locale's accented or mirrored English in one). */
    protected fun word(
        @StringRes id: Int,
        vararg arguments: Any,
    ): String = context.getString(id, *arguments)

    /** Waits for [condition], running the main looper meanwhile: saved settings and Room results resume there. */
    protected fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            MainLooper.idle()
            condition()
        }

    /** Clicks [this] as TalkBack does, without a touch: no ripple is left drawn for a screenshot. */
    private fun SemanticsNodeInteraction.tap() = performSemanticsAction(SemanticsActions.OnClick)

    /** The Activity's layout direction (`View.LAYOUT_DIRECTION_*`). */
    protected fun layoutDirection(): Int {
        var direction = -1
        scenario!!.onActivity { direction = it.window.decorView.layoutDirection }
        return direction
    }

    private fun shows(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** Seeds the lists (and, for Analytics, receipts), starts the app on Home in [style] and goes to [screen]. */
    protected fun open(
        screen: Screen,
        style: AppStyle = AppStyle.NATIVE,
    ) {
        // The V2 switch does nothing in a release build.
        if (screen.isV2) assumeTrue(BuildConfig.DEBUG)
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.APP_STYLE, style)
            if (screen.isV2) {
                settings.set(AppSetting.V2_SHELL, true)
                settings.set(AppSetting.V2_START_SCREEN, StartScreen.HOME)
            }
        }
        // Robolectric's device has no camera unless it's given one: the add bar's Scan text with camera needs one.
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        val groceries = seedLists()
        if (screen == Screen.ANALYTICS || screen == Screen.V2_INSIGHTS) seedReceipts()
        if (screen.isV2) seedV2(groceries)
        // Home has drawn the seeded lists. V2 opens on its own Home, where the seeded work needs attention.
        waitFor { if (screen.isV2) tagged("home-more-attention") else shows(hasText(WEEKEND.name)) }
        when (screen) {
            Screen.HOME -> Unit
            Screen.LIST -> openList(groceries)
            Screen.ITEM_DETAILS -> {
                openList(groceries)
                compose.onNode(hasText("Bread") and hasClickAction()).performScrollTo().tap()
                waitFor { shows(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "item-emoji")) }
            }
            Screen.SETTINGS -> {
                compose.onNode(hasContentDescription(word(HomeR.string.home_settings)) and hasClickAction()).tap()
                waitFor { shows(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "style-native")) }
            }
            Screen.SHOPPING -> {
                openList(groceries)
                // The only grocery list: shopping mode opens at once, with no Start Shopping sheet (F3 §2).
                compose.onNode(hasText(word(ListR.string.start_shopping)) and hasClickAction()).tap()
                waitFor { shows(hasContentDescription(word(ShoppingR.string.shopping_mode_close))) }
            }
            Screen.SCAN_TEXT, Screen.SCAN_TEXT_PREVIEW -> {
                openList(groceries)
                compose.onNode(hasContentDescription(word(DesignR.string.add_bar_camera)) and hasClickAction()).tap()
                waitFor { shows(hasText(word(ReceiptsR.string.ocr_pick_title))) }
                if (screen == Screen.SCAN_TEXT_PREVIEW) {
                    compose.onNode(hasText(word(ReceiptsR.string.ocr_choose_library)) and hasClickAction()).tap()
                    compose.waitForIdle()
                    scenario!!.onActivity { activity ->
                        val shadow = shadowOf(activity)
                        val picker = checkNotNull(shadow.nextStartedActivityForResult) { "the photo picker didn't open" }
                        shadow.receiveResult(
                            picker.intent,
                            Activity.RESULT_OK,
                            Intent().setData(Uri.parse("content://media/picker/0/list.jpg")),
                        )
                    }
                    waitFor { shows(hasText(word(ReceiptsR.string.ocr_deselect_all))) }
                }
            }
            Screen.V2_HOME -> Unit
            Screen.V2_LISTS -> {
                compose
                    .onNode(hasText(word(AppR.string.tab_lists)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                    .tap()
                waitFor { shows(hasText(CHORES.name, substring = true)) }
            }
            Screen.V2_SECTION -> {
                compose.onNodeWithTag("home-more-attention").performScrollTo().tap()
                waitFor { !tagged("home-customise") }
            }
            Screen.V2_CUSTOMISE -> {
                compose.onNodeWithTag("home-customise").performScrollTo().tap()
                waitFor { tagged("home-reset") }
            }
            Screen.V2_GROUPS -> {
                compose
                    .onNode(hasText(word(AppR.string.tab_groups)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                    .tap()
                waitFor { tagged("groups-row-$GROUP") }
            }
            Screen.V2_INSIGHTS -> {
                compose.onNodeWithTag("home-settings").tap()
                waitFor { tagged("settings-insights") }
                compose.onNodeWithTag("settings-insights").performScrollTo().tap()
                // The sections' names are there before the receipts are read.
                waitFor { shows(hasText(word(AnalyticsR.string.overview_this_month))) }
            }
            Screen.ANALYTICS -> {
                compose.onNode(hasContentDescription(word(HomeR.string.home_settings)) and hasClickAction()).tap()
                waitFor { tagged("settings-insights") }
                compose.onNodeWithTag("settings-insights").performScrollTo().tap()
                waitFor { compose.onAllNodesWithTag("analytics-section-categories").fetchSemanticsNodes().isNotEmpty() }
                // Categories: its chart and legend are drawn from the receipts alone (Overview names this month).
                compose.onNodeWithTag("analytics-section-categories").performScrollTo().tap()
                waitFor { shows(hasText("Produce", substring = true)) }
            }
        }
        // Sheets slide up, the tab's capsule and the section picker's scroll animate: let them all come to rest.
        compose.mainClock.advanceTimeBy(SETTLE_MILLIS)
        compose.waitForIdle()
        MainLooper.idle()
        compose.waitForIdle()
    }

    private fun tagged(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /**
     * What V2's Home and Groups show beyond the lists: three overdue items (so Needs attention has a "more"), one due
     * today, and a group holding Weekend away.
     */
    private fun seedV2(groceries: UUID) {
        val today = clock.instant().truncatedTo(ChronoUnit.DAYS)
        val yesterday = today.minus(Duration.ofHours(12))
        runBlocking {
            items.upsertAll(
                listOf(
                    item("Book the ferry", AisleCategory.OTHER, 10).copy(dueDate = yesterday),
                    item("Renew the passport", AisleCategory.OTHER, 11).copy(dueDate = yesterday.minusSeconds(3_600)),
                    item("Pay the deposit", AisleCategory.OTHER, 12).copy(dueDate = yesterday.minusSeconds(7_200)),
                    item("Water the plants", AisleCategory.OTHER, 13).copy(dueDate = clock.instant()),
                ).map { it.toEntity(CHORES.id, "") },
            )
            val group = checkNotNull(groups.createGroup(GROUP, "🏖️", "#FF9500"))
            val all = lists.allLists().map { it.toDomain() }
            groups.addList(group, all.first { it.id == WEEKEND.id })
            check(all.any { it.id == groceries })
        }
    }

    private fun openList(id: UUID) {
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=$id"))) }
        compose.waitForIdle()
        waitFor { shows(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "add-item")) && shows(hasText("Bread")) }
    }

    /** Groceries (seeded at launch) with five items, Milk collected; a trip and a to-do list beside it. */
    private fun seedLists(): UUID {
        waitFor { runBlocking { lists.allLists() }.any { it.toDomain().listType == ListType.GROCERY } }
        val groceries = runBlocking { lists.allLists() }.map { it.toDomain() }.first { it.listType == ListType.GROCERY && !it.isArchived }
        runBlocking {
            items.upsertAll(
                listOf(
                    item("Milk", AisleCategory.DAIRY, 0, checked = true),
                    item("Bread", AisleCategory.BAKERY, 1),
                    item("Bananas", AisleCategory.PRODUCE, 2, quantity = 6.0),
                    item("Eggs", AisleCategory.DAIRY, 3, notes = "Free range"),
                    item("Tomatoes", AisleCategory.PRODUCE, 4),
                ).map { it.toEntity(groceries.id, "") },
            )
            for ((list, names) in listOf(WEEKEND to listOf("Passport", "Charger", "Sun cream"), CHORES to listOf("Vacuum", "Mop floors"))) {
                lists.upsert(list.toEntity())
                items.upsertAll(names.mapIndexed { index, name -> item(name, AisleCategory.OTHER, index).toEntity(list.id, "") })
            }
        }
        return groceries.id
    }

    private fun seedReceipts() {
        val now = clock.instant()
        val tesco =
            Receipt(
                id = UUID.fromString("00000000-0000-4000-8000-0000000000a1"),
                storeName = "Tesco",
                receiptDate = now.minusSeconds(2 * 3_600L),
                total = 12.40,
                items =
                    listOf(
                        ReceiptItem(name = "Bananas", category = AisleCategory.PRODUCE, quantity = 6, unitPrice = 0.20, totalPrice = 1.20),
                        ReceiptItem(name = "Milk", category = AisleCategory.DAIRY, unitPrice = 1.45),
                        ReceiptItem(name = "Sourdough", category = AisleCategory.BAKERY, unitPrice = 3.25),
                        ReceiptItem(name = "Chicken Thighs", category = AisleCategory.MEAT_SEAFOOD, unitPrice = 6.50),
                    ),
            )
        runBlocking { receipts.save(tesco.toEntity(), tesco.itemEntities()) }
    }

    private fun item(
        name: String,
        category: AisleCategory,
        order: Int,
        checked: Boolean = false,
        quantity: Double = 1.0,
        notes: String? = null,
    ) = ListItem(
        name = name,
        category = category,
        sortOrder = order,
        quantity = quantity,
        notes = notes,
        isChecked = checked,
        checkedAt = if (checked) SEEDED else null,
        createdAt = SEEDED,
    )

    companion object {
        /**
         * The app's clock moved back to 29 October 2026, the week the screenshots were recorded, and running from there: a
         * list's seasonal Quick Add chips follow the month (Toffee Apples, Sweets and Pumpkin in October; Pumpkin Pie,
         * Sweet Potatoes and Turkey in November), so the screenshot tests bind it (`ClockModule`) to draw the same every
         * month.
         */
        fun recordedMonth(): Clock = Clock.offset(Clock.systemUTC(), Duration.between(Instant.now(), RECORDED))

        private val RECORDED: Instant = Instant.parse("2026-10-29T12:00:00Z")

        private const val SETTLE_MILLIS = 3_000L

        private const val GROUP = "Family holiday"

        /** When the seeded lists and items were made: a fixed time, so the screens that show one draw the same. */
        private val SEEDED: Instant = Instant.parse("2026-10-01T12:00:00Z")

        private val WEEKEND =
            ClearList(
                id = UUID.fromString("00000000-0000-4000-8000-0000000000b1"),
                name = "Weekend away",
                listType = ListType.PACKING,
                accentColorHex = "#5856D6",
                createdAt = SEEDED,
                updatedAt = SEEDED,
            )
        private val CHORES =
            ClearList(
                id = UUID.fromString("00000000-0000-4000-8000-0000000000b2"),
                name = "Chores",
                listType = ListType.TODO,
                accentColorHex = "#FF9500",
                createdAt = SEEDED,
                updatedAt = SEEDED,
            )
    }
}
