package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.data.inbox.InboxCaptureKeyFlag
import com.mwbm.clearlist.core.data.inbox.InboxDeviceId
import com.mwbm.clearlist.core.data.inbox.InboxListChoices
import com.mwbm.clearlist.core.data.inbox.InboxRetrySchedule
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.featureslogic.CookAlert
import com.mwbm.clearlist.core.featureslogic.LeaveNotices
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.ReceiptMaintenance
import com.mwbm.clearlist.core.featureslogic.SuggestionTally
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.TemperatureUnit
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.testing.iossources.IosSources
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Reads the iOS app's Swift files (`ios/Clearlist/`, in this repository) and
 * checks the settings against them: every `clearlist.*` key iOS uses is either
 * an [AppSetting], kept by another Android type, or has no Android
 * counterpart for a stated reason; and every `@AppStorage` default iOS
 * declares is the [AppSetting.default]. A key added on iOS fails this test
 * until it is placed here.
 */
class IosSettingsSourcesTest {
    private val sources: Map<String, String> by lazy {
        val directory =
            IosSources.inputDir()
        val files = directory.listFiles { file -> file.extension == "swift" }.orEmpty()
        assertTrue(files.size > 100, "the iOS app's Swift files are at $directory")
        files.associate { it.name to it.readText() }
    }

    /** Keys and key prefixes another Android type keeps, with that type's own constant where it has one. */
    private val keptElsewhere: Map<String, String> =
        mapOf(
            // AskAppliedLedger, one entry per account: the proposals already applied. (UtilitiesAskCards.swift)
            "clearlist.ask.applied." to "AskAppliedLedger",
            // SharedListSyncEngine queues and journals, one DataStore file per account (SYNC_SPEC §2.1).
            "clearlist.coopQueue." to "SharedListSyncEngine queues (DataStorePreferenceStore.SCOPED_PREFIXES)",
            // ServicesAIScanNotice.swift (DEV-01): the accounts past the one-time AI notice; Android keeps them in SharedPrefsAiScanNoticeStore.
            "clearlist.aiScanNotice." to "SharedPrefsAiScanNoticeStore (per account)",
            // SharedPullCursor, and DisplayNamePrompt's per-user flag.
            DisplayNamePrompt.key("u").removeSuffix("u.displayNamePrompted") to "SharedPullCursor, DisplayNamePrompt",
            PersonalBackup.ledgerKey("scope").removeSuffix("scope.fingerprints") to "PersonalBackup ledger",
            ListAlerts.PENDING_KEY to "ListAlerts",
            ListAlerts.TOKEN_KEY to "ListAlerts",
            ListAlerts.ROTATE_KEY to "ListAlerts, a new token starts a new end-to-end push key",
            PendingItemDelete.KEY to "PendingItemDelete",
            // The list the person picked for a `list.add_items` action (A-05).
            InboxListChoices.KEY to "InboxListChoices",
            // Not settings: the fixed starts of names that ids are made from, the same on both phones (V2 trip hub, `NamedId`).
            "clearlist.stay." to "StayDraft",
            "clearlist.tripcopy." to "TripHubRepository",
            // ServicesCookingEngine.swift: a one-off "open cooking" from a timer's alert or Shortcuts, never synced. Android carries it
            // as the alert's intent extra.
            CookingLauncher.OPEN_KEY to "CookingLauncher.OPEN_KEY, the timer alert's intent extra",
            // UtilitiesCookSession.swift: the start of a cooking timer's notification id, not a setting.
            CookAlert.PREFIX to "CookAlert.PREFIX (alarm id, notification tag)",
            // UtilitiesAppGroup.swift (G9): the step in hand, snapshotted for the Watch; Android sends it in the watch's data item.
            "clearlist.cookingGlance" to "PhoneListsContext.cooking, not stored on the phone",
            // ServicesCookingEngine.swift (G9): a timer alert's step, category and actions. Android's are the buttons' extras.
            "clearlist.cooking.step" to "AlarmManagerCookingAlerts.EXTRA_STEP",
            "clearlist.cooking.timer" to "ClearlistNotifications.COOKING_TIMERS",
            "clearlist.cooking.done" to "AlarmManagerCookingAlerts.CONTROL",
            "clearlist.cooking.next" to "the alert's Next Step button",
            // ServicesCookingEngine.swift: an in-app notification's name, not a setting; Android's is a flow.
            "clearlist.cooking.projectChanged" to "SharedListSyncEngine.listRowChanges",
            // Choosing where an item is saved (V2 phase 4): the choices not finished yet and what the person usually chooses.
            "clearlist.inbox.choices." to "InboxChoiceJournal, per account",
            "clearlist.inbox.learning." to "InboxLearningStore, per account",
            "clearlist.inbox.learnedCard." to "InboxLearningStore.seen, per account",
            "clearlist.inbox.bookingAnswers." to "InboxBookingAnswers, per account",
            // ViewsListPurpose/UtilitiesFilingMemory.swift (A12): rules, what was chosen and what things are kept under. Learning:
            // on this phone only, per account, gone at sign-out and deletion (`removeAccountNotes`).
            "clearlist.filing." to "FilingMemory, per account",
            // ServicesInboxItemActions.swift: what the person saw beside a detail, and what its Undo puts back. Android keeps both in
            // InboxHomesStore (`clearlist.inbox.homes.<account>`), gone at sign-out and deletion.
            "clearlist.inbox.detailSeen." to "InboxHomesStore `InboxHome.held`, per account",
            "clearlist.inbox.detailUndo." to "InboxHomesStore `before`/`after`, per account",
            // ServicesInboxCalendar.swift: the calendar events ClearList added, by action. On this phone only, gone with the inbox's data.
            "clearlist.inbox.calendar." to "InboxCalendarAdditions (`addedKey`), per account",
            // UtilitiesListDetails.swift, ViewsListPurpose.swift: one list's view choice, and whether its purpose was a suggestion.
            // On this phone only, keyed by the list's id: they stay at sign-out, as the list does, and go with it
            // (ServicesListLocalData.swift, ListLocalData.kt).
            "clearlist.listDetails." to "ListExtras.detailRows (the order is kept beside it, under .sort)",
            "clearlist.purpose.suggested." to "ListExtras.purposeWasSuggested",
            // ServicesPantryStore.swift: what was noted at home. On this phone only, per account: hidden at sign-out, gone at deletion.
            "clearlist.pantry." to "PantryStore, per account",
            // UtilitiesItemFactsWire.swift: that the server has the universal columns. About the server, not the person.
            "clearlist.universal.columns" to "SharedListSyncEngine `universal.columns`, device-wide",
            // ServicesInboxOCR.swift: whether captures are read in blocks. An AppSetting outside AppSetting.ALL, off at sign-out.
            AppSetting.INBOX_UNIVERSAL.key to "InboxReadsBlocks",
            // ServicesWhenWhere.swift (v2/uni-ios-when): date reminders and where a capture was made. On this phone only.
            "clearlist.v2.captureLocation" to "CaptureLocationStore.SETTING",
            "clearlist.capturePlaces." to "CaptureLocationStore, per account",
            "clearlist.dateReminders.list." to "DateReminderStore, per list",
            "clearlist.dateReminders.item." to "DateReminderStore, per item",
            "clearlist.dateReminders.since" to "DateReminderStore",
            "clearlist.dateReminders.ledger" to "DateReminderStore",
            "clearlist.dateReminders.hold." to "DateReminderStore, per item (snoozed until, dismissed)",
            // Its notification's category and buttons, not settings: Android's are ReminderAnswerReceiver's intents.
            "clearlist.dateReminder" to "ReminderAnswerReceiver, not a setting",
            "clearlist.reminder.dismiss" to "ReminderAnswerReceiver, not a setting",
            "clearlist.reminder.snooze." to "ReminderAnswerReceiver, not a setting",
            "clearlist.due.date." to "ItemDateReminders.PREFIX (notification id), not a setting",
            NutritionRepository.CACHE_VERSION_KEY to "NutritionRepository",
            ReceiptMaintenance.PRODUCT_KEYS_VERSION_KEY to "ReceiptMaintenance",
            // UtilitiesNowNext.swift (M9a): the leave reminder's notification id is this + the plan id; Android uses it as the alarm
            // id and the notification tag (LeaveNotices.PREFIX).
            LeaveNotices.PREFIX to "LeaveNotices.PREFIX (alarm id, notification tag)",
            // ServicesNowNext.swift (M9a T2b): Android's NowNextNotices keeps the same two ledgers in prefs, with the same keys and JSON.
            NowNextNotices.SCHEDULED_KEY to "NowNextNotices scheduled ledger (iOS leaveScheduled)",
            NowNextNotices.FIRED_KEY to "NowNextNotices fired ledger (iOS leaveFired)",
            // ServicesInboxUploader.swift (A-01): the Smart Inbox's device id, the keys flagged for re-registration, each item's retry
            // time and the smart-filing switch. Android keeps the first three in the sync preferences under the same keys
            // (InboxDeviceId, InboxCaptureKeyFlag, InboxRetrySchedule) and the switch as an internal AppSetting (InboxSmartFiling).
            InboxDeviceId.KEY to "InboxDeviceId, this device's Smart Inbox id (sync-state preferences)",
            InboxCaptureKeyFlag.KEY to "InboxCaptureKeyFlag, accounts whose capture key must be registered again",
            InboxRetrySchedule.KEY to "InboxRetrySchedule, when each waiting item may be sent again",
            InboxSmartFiling.KEY to "InboxSmartFiling, an AppSetting outside AppSetting.ALL until the Smart Inbox settings (A-04)",
            // Notification request identifiers, not stored values.
            ListNotifications.resetId(NO_ID).removeSuffix(NO_ID.toString().uppercase()) to "ListNotifications.resetId",
            ListNotifications.reminderId(NO_ID).removeSuffix(NO_ID.toString().uppercase()) to "ListNotifications.reminderId",
            ListNotifications.DUE_PREFIX to "ListNotifications.dueId",
            // ServicesWeatherService.swift:467-469: until when the weather function said it can't answer (a 503's
            // retryAfter). Device state, not a setting: never backed up, not cleared on sign-out (M4 design §5).
            WeatherStore.GATE_KEY to "WeatherStore gate (ServiceGate, sync-state preferences)",
            // UtilitiesSuggestionTally.swift (F8 §3): this device's suggestion counts, under the same key on Android (an internal
            // setting outside AppSetting.ALL, read and written only through SuggestionTallyStore).
            SuggestionTally.KEY to "SuggestionTallyStore, this device's suggestion counts",
            // ServicesTripAILocalApply.swift (AI trips I1): the applied ledger `clearlist.trip-ai.<account>.<trip>.applied`; the scan reads
            // the prefix up to its hyphen. Android keeps it under the same key (TripAiLedger, sync-state preferences).
            TripAiLedger.PREFIX.trimEnd('.').substringBefore('-') to "TripAiLedger, applied AI plans per account and trip",
        )

    /** iOS keys with no Android counterpart, and why. */
    private val iosOnly: Map<String, String> =
        mapOf(
            // ServicesInboxNotify.swift:119-120: the tap handoff through UserDefaults; Android routes the push's extras to the shell (A-05).
            "clearlist.openInbox" to "inbox push tap handoff (ShellViewModel request)",
            "clearlist.openInboxImportID" to "inbox push tap handoff (ShellViewModel request)",
            // UtilitiesInboxUITestSeed.swift (v2/inbox-ios): rows for iOS's UI tests; Android's screen tests stand in a host.
            "clearlist.uiTestSeedDestinations" to "iOS UI test seed",
            "clearlist.uiTestSeedNewThing" to "iOS UI test seed",
            // ServicesListAlerts.swift:135-137 (P1-L7, S2-22): the APNs token a forced sign-out left with the old account, kept to
            // be re-keyed. Android's FCM token is re-registered by the push service on every sign-in, so it keeps no such note.
            "clearlist.listAlerts.tokenLeftBehind" to "APNs token left behind by a forced sign-out",
            "clearlist.listAlerts.unregisteredToken" to "APNs token an unregister already removed (so the sign-out does not mark it again)",
            // ServicesAccountLifecycle.swift:76-121: moving data from before account scopes, which Android never had.
            "clearlist.accountOwnershipMigrationComplete" to "pre-scope migration",
            "clearlist.legacyPersonalBackupOwner" to "pre-scope migration",
            "clearlist.coopQueue.itemJournal" to "pre-scope queue, migrated",
            "clearlist.coopQueue.listMetadata" to "pre-scope queue, migrated",
            // ServicesClaudeReceiptService.swift:47-54: an old plain copy moved into the Keychain; Android stores it encrypted only.
            "clearlist.anthropicAPIKey" to "legacy plain copy of the Keychain item",
            // ClearlistApp.swift:57-61: which SwiftData/CloudKit container fallback opened.
            "clearlist.cloudKitStoreFailure" to "CloudKit container fallback",
            "clearlist.localStoreFailure" to "SwiftData container fallback",
            // ServicesReceiptMaintenance.swift:15, :90: deleting stored receipt photos (Android never stores them); a UI-test seed.
            "clearlist.receiptPhotosCleared" to "receipt photos are never stored on Android",
            "clearlist.uiTestSeedReceipts" to "iOS UI-test launch flag",
            // ServicesAskUITestService.swift: Ask answered from canned replies, for the iOS UI tests.
            "clearlist.uiTestAsk" to "iOS UI-test launch flag",
            "clearlist.uiTestAskOutage" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedRepeats" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedLinkPreview" to "iOS UI-test launch flag",
            // UtilitiesUITestSeeds.swift:22, :122, :134 (M4): canned place search and weather for XCUITest, and the
            // weather seed's defaults suite.
            "clearlist.uiTestSeedPlaces" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedWeather" to "iOS UI-test launch flag",
            "clearlist.uitest.weather" to "iOS UI-test defaults suite",
            // UtilitiesCrossOut.swift:35-38: the double-tap window widened for XCUITest (CrossOutUITests); Compose's own
            // double-tap timeout serves Android's tests.
            "clearlist.uiTestTapWindow" to "iOS UI-test launch flag",
            // UtilitiesUITestSeeds.swift (M6): the trip's plans get places and travel times come from a stub, for XCUITest.
            "clearlist.uiTestSeedTravel" to "iOS UI-test launch flag",
            // ServicesTripSeed.swift:23 (M5): a seeded trip for XCUITest.
            "clearlist.uiTestSeedLists" to "iOS UI-test launch flag",
            "clearlist.uiTestLinkedList" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedTrip" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedTripHub" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedTripOver" to "iOS UI-test launch flag",
            // ServicesTripSeed.swift:206 (AI trips I2): a seeded trip whose stops hold AI suggestions, for XCUITest; Android seeds the state in-process.
            "clearlist.uiTestSeedTripAI" to "iOS UI-test launch flag",
            // UtilitiesUITestSeeds.swift (M9b T7a): the seeded trip's stop in a far-away zone (or with none), for the iOS zone-note
            // UI tests. Android's zone tests set the device zone and the stop's place in-process (TripZoneScreenTest), so there is no
            // launch flag to port. (The weather seed's "stale" value and the travel seed's "none"/"stale" values are in the same flags.)
            "clearlist.uiTestSeedTripZone" to "iOS UI-test launch flag",
            // M9b T6 (UtilitiesBookingUITestSeed.swift): canned booking replies and a queued shared booking for the iOS UI tests.
            // Android's tests script the backend in-process (BookingImportRoomTest), so there is no launch flag to port.
            "clearlist.uiTestSeedBooking" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedBookingInbox" to "iOS UI-test launch flag",
            // ServicesTripSeed.swift:27 (M9c §A8.2): the votes seed for XCUITest (a shared "Spring tour", ideas with other people's
            // votes, `SharedVotes` seeded in memory). Android has no launch seed for it: its votes screens are driven in Compose tests
            // over a fake source (`TripVotesScreenTest`), and `SharedVotes.seedForUiTests` is for instrumented tests only.
            "clearlist.uiTestSeedVotes" to "iOS UI-test launch flag",
            // ServicesLinkPreviewService.swift `UITestLinkPriceReplies` (M9e §11.3): stubbed link-preview replies for the iOS price
            // check UI tests. Android's tests stub `LinkPreviews`' fetch in-process (LinkPreviewsTest, the item-detail tests), so
            // there is no launch flag to port.
            "clearlist.uiTestLinkPriceReplies" to "iOS UI-test launch flag",
            // ViewsTripDayView.swift:465-472 (F4 §1): the now-and-next card's clock pinned to a minute of today for the iOS UI
            // tests (ItineraryFirstUITests). Android's tests set the clock in-process (ItineraryFirstScreenTest, NowNextScreenTest),
            // so there is no launch flag to port.
            "clearlist.uiTestNowNextClock" to "iOS UI-test launch flag",
            // ServicesTripTreeSync.swift:376 (M5): not a stored key but the text a re-adopted id is hashed from, which Android's
            // TripTreeSync.readoptedId hashes too.
            "clearlist.readopt." to "the seed of re-adopted ids, not a key",
            // UtilitiesAppGroup.swift:623-631: the App Group inbox; Android's widget, share target and shortcuts run in-process (PLAN §2.3).
            "clearlist.sharedLists" to "App Group inbox",
            "clearlist.importQueue" to "App Group inbox",
            "clearlist.widgetData" to "App Group inbox",
            "clearlist.toggleQueue" to "App Group inbox",
            "clearlist.travelImportQueue" to "App Group inbox",
            // M9b T4b: a shared booking waits here on iOS; Android's share intent opens the import screen directly.
            "clearlist.bookingImportQueue" to "App Group inbox",
            "clearlist.spendingSummary" to "App Group inbox",
            "clearlist.groceryListID" to "App Group inbox",
            "clearlist.createListQueue" to "App Group inbox",
            "clearlist.aiExport" to "App Group inbox",
            // ServicesReceiptPhotoDetector.swift:72-74; ViewsSettingsView.swift:40: Find Receipts in Photos is iPhone-only
            // (owner decision 2026-11-06, PLAN §6.3).
            "clearlist.autoDetectReceipts" to "Find Receipts in Photos, iPhone-only",
            "clearlist.dismissedReceiptPhotos" to "Find Receipts in Photos, iPhone-only",
            "clearlist.lastReceiptDetectionDate" to "Find Receipts in Photos, iPhone-only",
            "clearlist.receiptDismissalCount" to "Find Receipts in Photos, iPhone-only",
            // UtilitiesAppGroup.swift (M9a): the widget's snapshot of upcoming plans in the App Group; Android's widget reads
            // NowNextFeed in-process (PLAN §2.3).
            "clearlist.tripNowNext" to "App Group snapshot, not ported",
            // Widgets P2 (docs/widgets/DESIGN.md section 4.1): App Group snapshots and queues; Android's widgets read Room in-process.
            "clearlist.widgetStyle" to "App Group snapshot, not ported",
            "clearlist.widgetGroups" to "App Group snapshot, not ported",
            "clearlist.widgetInbox" to "App Group snapshot, not ported",
            "clearlist.widgetNotices" to "App Group snapshot, not ported",
            "clearlist.reviewQueue" to "App Group inbox",
            // Watch Phase 3 (docs/widgets/DESIGN.md W32, W33): the phone's App Group queues for a Watch's adds and reviews, and the
            // fingerprint and time of the last complication transfer. Android's phone applies a watch's add or review in-process
            // (StoreWatchAdds, CompanionReviews), and Wear OS has no complication transfer to ration.
            "clearlist.watchAddQueue" to "App Group inbox",
            "clearlist.watchReviewQueue" to "App Group inbox",
            "clearlist.watch.complicationFingerprint" to "WatchConnectivity complication transfer, not on Wear OS",
            "clearlist.watch.complicationSentAt" to "WatchConnectivity complication transfer, not on Wear OS",
            // The list a link opened gets its request handed off by HomeView; Android binds it to the list in clearlist.openListAction.
            "clearlist.listActionHandOff" to "UserDefaults hand-off, not ported",
            // ServicesTripSeed.swift, ViewsLeavePromptCard.swift (M9a T2b): iOS UI-test launch flags.
            "clearlist.uiTestSeedTripToday" to "iOS UI-test launch flag",
            "clearlist.uiTestLeavePrompt" to "iOS UI-test launch flag",
            "clearlist.uiTestOpenTripDay" to "iOS UI-test launch flag",
            // ViewsDayMapSheet.swift (M9a T3): swaps MapKit for a plain surface; Android's tests provide RouteSchematic through
            // LocalDayMapRenderer instead, so no launch flag.
            "clearlist.uiTestMapStub" to "iOS UI-test launch flag",
            // ViewsStopDetailsSheet.swift (F8 §4): widens the stop confirmation's Undo window; Android's test drives the clock.
            "clearlist.uiTestUndoWindow" to "iOS UI-test launch flag",
            // Smart Inbox (docs/universal-inbox; ServicesInboxOutbox, ServicesInboxApplier, ViewsInboxSettingsSection): the answers to a
            // trip question and the unsent acknowledgements are the iOS applier's; Android's decide them with the applier (A-03).
            "clearlist.inbox.pendingAcks." to "Smart Inbox applier, not on Android yet (A-03)",
            "clearlist.inbox.tripChoices" to "Smart Inbox applier, not on Android yet (A-03)",
            "clearlist.inbox.appliedLedger." to "Smart Inbox applier, not on Android yet (A-03)",
            "clearlist.inbox.reconcileReports." to "Smart Inbox reconciliation, not on Android yet (A-05)",
            // AppIntentsSaveToClearListIntent.swift (S2-06): the Save to ClearList intent's capture and its "open Settings" request,
            // both read from the App Group when the app opens. Android's shortcuts run in-process (PLAN §2.3); its port decides them (A-05).
            "clearlist.inbox.captureRequest" to "Save to ClearList intent, not on Android yet (A-05)",
            "clearlist.openSettingsRequest" to "Save to ClearList intent, not on Android yet (A-05)",
            // ServicesInboxUploader.swift: a notification name; Android reports a rejected key through InboxUploader's onKeyRejected hook
            // (and the flag that survives a restart), not a broadcast.
            "clearlist.inboxCaptureKeyRejected" to "notification name",
            "clearlist.uiTestSeedInbox" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedInboxNothingFound" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedInboxFailsOnceEmpty" to "iOS UI-test launch flag",
            "clearlist.uiTestSeedCalendar" to "iOS UI-test launch flag",
            // ViewsAskEntry.swift:88 (G4): the Siri intent's words, left for the app to put in the Ask field. Android's launcher
            // shortcut opens `clearlist://ask`, so its request never leaves the process.
            "clearlist.ask.open" to "clearlist://ask (ShellViewModel request)",
            "clearlist.ask.draft" to "clearlist://ask (ShellViewModel request)",
            // Notification names (NotificationCenter), not stored values.
            "clearlist.nowNextRefreshRequested" to "notification name",
            "clearlist.appGroupQueueFailure" to "notification name",
            "clearlist.deviceDidShake" to "notification name",
            "clearlist.companionInboxChanged" to "notification name",
            "clearlist.supabaseSessionRefreshed" to "notification name",
        )

    /** iOS's project page keys (ViewsProjectPage.swift), in `ios/` once v2/projects-ios is merged. */
    private val projectKeys: Set<String>
        get() = setOf(AppSetting.V2_PROJECT_SUGGESTIONS_HIDDEN.key, AppSetting.V2_PROJECT_RESTORE_DISMISSED.key)

    /**
     * Settings Android keeps that iOS has no key for: iOS opens a group by writing the group's id to `clearlist.openListID`, where
     * Android's group page is its own route (docs/widgets/DESIGN.md W21), so `clearlist://group` leaves its request here; the inbox's push-tap request is ShellViewModel's, so `clearlist://inbox` leaves its own flag.
     */
    private val androidOnly: Set<String> =
        setOf("clearlist.openGroupID", "clearlist.openInboxLink") + projectKeys + inboxChoiceKeys +
            // iOS's Pictures Next to Items (ServicesItemIcons.swift), in `ios/` once the item pictures are merged.
            AppSetting.ITEM_PICTURES.key

    /** iOS's choice journal and learner (ServicesInboxDestinationAPI.swift), in `ios/` once v2/inbox-ios is merged. */
    private val inboxChoiceKeys: Set<String>
        get() = setOf("clearlist.inbox.choices.", "clearlist.inbox.learning.", "clearlist.uiTestSeedDestinations")

    /** Every `"clearlist.…` literal: a whole key, or the fixed start of one built with `\(…)`. */
    private val iosKeys: Set<String> by lazy {
        sources.values.flatMapTo(sortedSetOf()) { text -> KEY_LITERAL.findAll(text).map { it.groupValues[1] } }
    }

    @Test
    fun `every key iOS uses is accounted for, and nothing else is listed`() {
        val settings = AppSetting.ALL.map { it.key }.toSet()
        val placed = settings + keptElsewhere.keys + iosOnly.keys
        assertEquals(emptySet(), iosKeys - placed, "iOS keys with no Android decision")
        assertEquals(emptySet(), placed - iosKeys - androidOnly, "listed here but not used by iOS")
        assertEquals(emptySet(), settings.intersect(keptElsewhere.keys + iosOnly.keys))
    }

    @Test
    fun `every AppStorage default is the setting's default`() {
        val declarations =
            sources.flatMap { (file, text) ->
                APP_STORAGE.findAll(text).map { match ->
                    val (key, type, literal) = match.destructured
                    Triple("$file: $key", key, stored(literal.trim(), type))
                }
            }
        // 22 keys are declared with @AppStorage, some on several screens; each declaration must agree. Cross Out With
        // (M2) is counted apart: UtilitiesCrossOut.swift names its key, and the list and settings screens declare it once
        // their UI reads it (docs/plans/designs/M2-cross-out.md §4); its default is checked below wherever it's declared.
        // Temperature (M4) likewise: UtilitiesWeather.swift names its key, and the strip and Settings declare it once their
        // UI lands (docs/plans/designs/M4-places-weather.md §4.4-§4.5).
        // The payment a settlement alert opens (M8, `clearlist.openSettlementID`) is counted apart too: ClearlistApp.swift's `AlertRoute`
        // names its key, and the screens' `BalanceSheets` modifier declares it with @AppStorage (ViewsBalancesView.swift, which is in
        // the tree now; the next test pins that declaration); its default is checked below wherever it's declared.
        val declared =
            declarations.map { it.second }.toSet() -
                AppSetting.CROSS_OUT_GESTURE.key - AppSetting.TEMPERATURE_UNIT.key - AppSetting.OPEN_SETTLEMENT_ID.key -
                // The project page's two, counted apart as they arrive with v2/projects-ios; their defaults are checked below.
                projectKeys
        // 23 with Shift Later Plans (M5, ViewsSettingsView.swift); 24 with the bill an alert opens (M7,
        // ViewsListDetailView.swift, `clearlist.openBillID`); 25 with the Settings request the Save to ClearList intent makes
        // (ViewsHomeView.swift, `clearlist.openSettingsRequest`, iOS only above). The invite token is a file
        // (PendingInviteStore.swift), not @AppStorage, so the declared set is one smaller than on main.
        assertEquals(24, declared.size, declarations.joinToString { it.first })
        for ((where, key, literal) in declarations) {
            // A screen Android doesn't have (iOS-only, with its reason above).
            if (key in iosOnly) continue
            val setting = AppSetting.forKey(key) ?: fail("$where isn't a setting")
            assertEquals(literal, setting.encode(setting.default), where)
        }
    }

    /**
     * What M8's data layer keeps in files, not defaults (iOS ServicesSharedBills.swift `dismissedURL`, ServicesFxRates.swift): the
     * declined payments this account dismissed (`Application Support/bill-dismissed.json`, per account, deleted on sign-out) and the
     * ECB's rates (`Library/Caches/fx-rates.json`, public data, kept on sign-out). Android keeps them in `filesDir` and `cacheDir`
     * under the same names; neither is a setting, neither is backed up (backup_rules.xml lists what is). The settlement alert's
     * `clearlist.openSettlementID` is [AppSetting.OPEN_SETTLEMENT_ID] (written before the list's, cleared with the open requests).
     */
    @Test
    fun `M8's files and its settlement key are kept as iOS keeps them`() {
        assertTrue("\"bill-dismissed.json\"" in sources.getValue("ServicesSharedBills.swift"))
        assertTrue("\"fx-rates.json\"" in sources.getValue("ServicesFxRates.swift"))
        assertEquals("bill-dismissed.json", BillDismissed.FILE_NAME)
        assertEquals("fx-rates.json", FxRates.FILE_NAME)
        val route = sources.getValue("ClearlistApp.swift")
        assertTrue("static let openSettlementKey = \"clearlist.openSettlementID\"" in route)
        assertTrue(
            "@AppStorage(\"clearlist.openSettlementID\") private var openSettlementID: String = \"\"" in
                sources.getValue("ViewsBalancesView.swift"),
            "The Balances screens read the key the alert wrote, an empty string when none",
        )
        assertEquals("clearlist.openSettlementID", AppSetting.OPEN_SETTLEMENT_ID.key)
        assertEquals(false, AppSetting.OPEN_SETTLEMENT_ID.backedUp)
        assertEquals("", AppSetting.OPEN_SETTLEMENT_ID.default)
        // The alert's tap writes the payment before the list, and an account change clears it with the others.
        assertTrue(
            route.indexOf("defaults.set(settlementID, forKey: Self.openSettlementKey)") <
                route.indexOf("defaults.set(listID, forKey: Self.openListKey)"),
        )
        assertTrue("defaults.removeObject(forKey: AlertRoute.openSettlementKey)" in sources.getValue("ServicesSupabaseManager.swift"))
    }

    @Test
    fun `defaults iOS reads in code are the settings' defaults`() {
        // Each: the Swift that sets the fallback, and the default it gives.
        fun swift(
            file: String,
            snippet: String,
        ) = assertTrue(snippet in sources.getValue(file), "$file no longer has `$snippet`")

        swift("UtilitiesStyle.swift", "?? \"\") ?? .native")
        assertEquals("native", AppSetting.APP_STYLE.default.raw)
        swift("UtilitiesCurrency.swift", "return \"GBP\"")
        swift("UtilitiesCurrency.swift", "!code.isEmpty { return code }")
        assertEquals("GBP", AppSetting.CURRENCY_CODE.default)
        swift("UtilitiesAISettings.swift", "defaults?.bool(forKey: masterKey) ?? false")
        swift("UtilitiesAISettings.swift", "defaults.object(forKey: key) as? Bool ?? true")
        assertEquals(false, AppSetting.AI_ENABLED.default)
        assertTrue(AiSettings.PERMISSIONS.all { it.default })
        swift("ViewsNewListSheet.swift", "forKey: \"clearlist.defaultListType\") ?? \"grocery\") ?? .grocery")
        swift("ViewsNewListSheet.swift", "forKey: \"clearlist.defaultAccentHex\") ?? \"\"")
        swift("ServicesLocationService.swift", "UserDefaults.standard.bool(forKey: Self.requestedAlwaysKey)")
        swift("ViewsComponentsAIHintBanner.swift", "AppStorage(wrappedValue: false, dismissKey, store: AIHintBanner.aiSuite)")
        swift("ModelsList.swift", "static let notSeeded = \"none\"")
        // Cross Out With (UtilitiesCrossOut.swift:21, :27): the key, and anything unknown is Double Tap.
        swift("UtilitiesCrossOut.swift", "static let defaultsKey = \"clearlist.crossOutGesture\"")
        swift("UtilitiesCrossOut.swift", "CrossOutGesture(rawValue: raw) ?? .doubleTap")
        swift("UtilitiesCrossOut.swift", "case doubleTap, longPress")
        assertEquals("doubleTap", AppSetting.CROSS_OUT_GESTURE.default.raw)
        assertEquals(listOf("doubleTap", "longPress"), CrossOutGesture.entries.map { it.raw })
        // Temperature (UtilitiesWeather.swift:74-96): the key, the values, and anything unknown is Automatic.
        swift("UtilitiesWeather.swift", "static let defaultsKey = \"clearlist.temperatureUnit\"")
        swift("UtilitiesWeather.swift", "TemperatureUnit(rawValue: raw) ?? .auto")
        swift("UtilitiesWeather.swift", "case auto, celsius, fahrenheit")
        assertEquals("auto", AppSetting.TEMPERATURE_UNIT.default.raw)
        assertEquals(listOf("auto", "celsius", "fahrenheit"), TemperatureUnit.entries.map { it.raw })
        // Default Travel Mode (M6, ViewsTravelGap.swift `TravelGapSlot`; ViewsSettingsView.swift:40): the key, Walk by default, anything unknown is Walk.
        // Its @AppStorage names the key through `TravelDefaults.key`, so the declaration check above doesn't count it.
        swift("ViewsTravelGap.swift", "static let key = \"clearlist.trip.defaultTravelMode\"")
        swift("ViewsTravelGap.swift", "TravelMode.effective(UserDefaults.standard.string(forKey: key), fallback: .walk)")
        swift("ViewsSettingsView.swift", "@AppStorage(TravelDefaults.key) private var defaultTravelMode = TravelMode.walk.rawValue")
        swift("UtilitiesTravelPoint.swift", "case walk, drive, transit")
        assertEquals("walk", AppSetting.DEFAULT_TRAVEL_MODE.default.raw)
        assertEquals(TravelMode.DRIVE, AppSetting.DEFAULT_TRAVEL_MODE.decode("drive"))
        assertEquals(TravelMode.WALK, AppSetting.DEFAULT_TRAVEL_MODE.decode("hover"))
        // Leave Reminders (M9a, ServicesNowNext.swift:25-31): the keys, on by default; the card's dismissal and the day a tap opens are
        // not backed up. The settings names its key through `LeaveReminders.key`, so the declaration check above doesn't count it.
        swift("ServicesNowNext.swift", "static let key = \"clearlist.trip.leaveReminders\"")
        swift("ServicesNowNext.swift", "static let dismissedKey = \"clearlist.trip.leavePromptDismissed\"")
        swift("ServicesNowNext.swift", "static let scheduledKey = \"clearlist.trip.leaveScheduled\"")
        swift("ServicesNowNext.swift", "static let firedKey = \"clearlist.trip.leaveFired\"")
        swift("ServicesNowNext.swift", "static let openTripDayKey = \"clearlist.openTripDay\"")
        swift("ServicesNowNext.swift", "defaults.object(forKey: key) as? Bool ?? true")
        swift("ViewsSettingsView.swift", "@AppStorage(LeaveReminders.key) private var leaveReminders = true")
        swift("ViewsLeavePromptCard.swift", "@AppStorage(LeaveReminders.dismissedKey) private var dismissed = false")
        assertEquals(true, AppSetting.LEAVE_REMINDERS.default)
        assertEquals(false, AppSetting.LEAVE_PROMPT_DISMISSED.default)
        assertEquals("", AppSetting.OPEN_TRIP_DAY.default)
        assertEquals(
            listOf(true, false, false),
            listOf(AppSetting.LEAVE_REMINDERS, AppSetting.LEAVE_PROMPT_DISMISSED, AppSetting.OPEN_TRIP_DAY).map { it.backedUp },
        )
    }

    /** A Swift default literal as the setting would store it. */
    private fun stored(
        literal: String,
        type: String,
    ): StoredValue =
        when {
            literal == "true" || literal == "false" -> StoredValue.Bool(literal.toBoolean())
            literal.startsWith('"') -> StoredValue.Text(literal.removeSurrounding("\""))
            type == "Double" || '.' in literal -> StoredValue.Decimal(literal.toDouble())
            else -> StoredValue.Whole(literal.toInt())
        }

    private companion object {
        val NO_ID = UUID(0, 0)
        val KEY_LITERAL = Regex("\"(clearlist\\.[A-Za-z0-9_.]*)")

        /** `@AppStorage("clearlist.x"[, store: …]) [private] var name[: Type] = literal`, over one or two lines. */
        val APP_STORAGE =
            Regex(
                "@AppStorage\\(\"(clearlist\\.[^\"]+)\"(?:,\\s*store:[^)]+)?\\)\\s*(?:private\\s+)?var\\s+\\w+\\s*" +
                    "(?::\\s*(\\w+))?\\s*=\\s*(true|false|\"[^\"]*\"|-?[0-9.]+)",
            )
    }
}
