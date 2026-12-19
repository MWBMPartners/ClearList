#!/usr/bin/env python3
"""Writes docs/TEST_PORT_MAP.md: every iOS test case in ios/ClearlistTests and where its Android port lives.

For each iOS case (a Swift Testing `@Test`) it looks for, in order:
  1. a Kotlin test of the same name once case, spaces and punctuation are ignored ("same name": a backticked
     sentence against the camelCase Swift name, or a camelCase Kotlin test);
  2. one that differs only by articles, a plural or "is/are" ("normalised name");
  3. an entry in MANUAL below ("renamed": a port under another name; "n/a": not applicable to Android).
A case with none of these is a real gap. A MANUAL line can put a gap in another risk class or give it a note.

Run it from the repository root (it reads ios/ and android/; no network, no Gradle):

    python3 android/tools/test_port_map.py            # rewrite android/docs/TEST_PORT_MAP.md
    python3 android/tools/test_port_map.py --check    # exit 1 when the file on disk is stale, writing nothing

The output is sorted and carries no dates, so it is the same on every run. It exits 1 as well when a SYNC_SPEC
section 9 test is unaccounted for, or a MANUAL entry names an iOS case or a Kotlin test that doesn't exist.
`android.yml` runs it and then `git diff --exit-code docs/TEST_PORT_MAP.md`.
"""
import glob
import os
import re
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
ANDROID = os.path.join(ROOT, "android")
DOC = os.path.join(ANDROID, "docs", "TEST_PORT_MAP.md")

# --- SYNC_SPEC section 9 (the older hand-kept map; keys are iOS test names in any suite) ------------------------------
SPEC9 = {
    "nonFiniteOrOutOfRangeQuantitiesAreClampedBeforeReachingTheItem": "port:SyncedItemFieldsTest › remote quantities and prices are clamped",
    "pricesMustBeFiniteAndNonNegative": "port:SyncedItemFieldsTest › remote quantities and prices are clamped",
    "nonFiniteNumbersFailAsAnEncodingErrorInsteadOfRaising": "port:SupabaseRestTest › NaN and infinity are refused before anything is sent",
    "modelsAreBroughtWithinTheServersColumns": "port:SyncedItemFieldsTest › items are brought within the server's columns; ListMetadataTest › lists are brought within the server's columns and odd budgets never stop the journal",
    "listRowCoversBothFormerShapesAndKeepsPinAndArchivePersonal": "port:ListMetadataTest › list row keeps pin and archive personal",
    "sharedListsNameWhoAddedTheItem": "port:AttributionAndRowsTest › the added line names who added a shared item only",
    "sharedItemsWithoutANameShowOnlyTheTime": "port:AttributionAndRowsTest › the added line names who added a shared item only",
    "personalListsNeverShowAName": "port:AttributionAndRowsTest › the added line names who added a shared item only",
    "deviceTokensAreLowercaseHex": "port:ListAlertsTest › device tokens are kept verbatim and sent as FCM (Android counterpart: FCM tokens are not hex)",
    "signingOutAndBackIntoSameAccountRejectsOldRefresh": "port:AccountRequestGateTest › signing out and back into the same account rejects the old refresh",
    "requestResumptionRejectsADeletedRetainedList": "port:DataPortsTest › request resumption rejects a repurposed personal copy but allows live edits",
    "deletingOneItemLeavesItsListFetchableSoTheTombstoneIsSent": "port:SharedListSyncEngineOutboundTest › offline work survives a restart and replays metadata, then deletes, then upserts (Android: repositories call itemWillBeDeleted for single items only)",
    "deletingTheWholeListDeliversItsItemsWithTheListAlreadyGone": "port:SharedListSyncEngineSharingTest › deleting a shared list never tombstones items for everyone (Android has no save notification; the rule is enforced by the API)",
    "duplicateListsMergeIntoTheEarliestWithItemsReparentedAndDeduped": "ios:SharedCopyDeduplicator repairs CloudKit-mirrored duplicates; Room stores one row per (scope, id)",
    "removedDuplicatesAreNeverTombstoneCandidates": "ios:SharedCopyDeduplicator (CloudKit)",
    "survivorTakesTheStateTheEngineWasMaintaining": "ios:SharedCopyDeduplicator (CloudKit)",
    "personalListsAndOtherAccountsCopiesAreLeftAlone": "ios:SharedCopyDeduplicator (CloudKit)",
    "survivorOrderIgnoresSubMillisecondDifferencesAndBreaksTiesByContent": "ios:SharedCopyDeduplicator (CloudKit)",
    "theServersExactTimeAloneWouldTieTwoDevicesCopies": "ios:SharedCopyDeduplicator ordering (CloudKit); the sub-second createdAt rule it relies on is ported in AttributionAndRowsTest › a remote insert takes the name and the server's creation time",
    "everyDeviceKeepsTheSameCopyOfARemoteInsert": "ios:SharedCopyDeduplicator (CloudKit)",
    "theAddersOwnCopyStillWinsOverARemoteCopy": "ios:SharedCopyDeduplicator (CloudKit)",
    "mixedEntityInsertsAndUpdatesRouteItemsAndListsWithoutForcedCasts": "ios:SwiftData save observer; Android repositories call the engine directly",
    "anotherContextsSaveCannotScheduleTheConfiguredContextsModels": "ios:SwiftData save observer",
    "stoppingOrReleasingObserverEndsActualSaveDelivery": "ios:SwiftData save observer",
    "deletedIdentifiersRemainAvailableWithoutResolvingDeletedModels": "ios:SwiftData save observer",
    "retainedEditorRejectsDeletedModelsBeforeAndAfterSave": "ios:SwiftData model lifetime; Android models are immutable snapshots re-read from Room",
    "undoOrphanRemainsUsableUntilActuallyDeleted": "ios:SwiftData model lifetime",
    "inboxReceiptSharesTransactionAndSurvivesReload": "ios:App Group inbox (widget/extension writes); Android writes in-process",
    "aStoreWithoutBillsStillTakesNewIDs": "ios:a SwiftData store opened without the Bill model; Room always has the bills table",
    "aStopsAlertOpensItsTrip": "port:HomeContentTest › a stop's open request opens its trip (the alert's own route: the trip bill screens, seams review S1)",
    "cancelTakesBackEveryRowOfAGroupAndUndoBringsThemBack": "port:BalancesViewModelTest › cancel asks first then takes every row back and undo brings them again",
    "aNewExpensesPlacesAreDerivedAsOnAndroid": "port:QuickExpenseTest › a new expense's places are derived as on iOS",
    "settlementGroupFieldsRoundTripThroughSwiftData": "port:BillDaoTest › settlement group fields round trip",
}

# --- Why a case does not apply to Android (shared wording) ------------------------------------------------------------
NA = {
    "appgroup": "iOS App Group inbox and companion queue: widgets, Siri and the Watch write out of process on iOS; Android's callbacks run in-process against the repositories (PLAN §6.3 'App Group inbox'; IOS_FEATURE_INVENTORY §2.1 step 7).",
    "activity": "iOS Live Activity (ActivityKit): Android shows an ongoing notification / Live Update instead (PLAN §6.3 'Live Activity / Dynamic Island'; ACCESSIBILITY.md 'No Android twin').",
    "fold": "iOS FoldLayout (a foldable iPhone's fold, occlusion and camera facing): Android has no fold layout and its scanner uses CameraX's back camera (ledger AND-T29 spot check).",
    "bars": "iOS VerticalBars (the style bars as a rail on the system's edge in landscape): Android has its own style tab bars (ledger AND-T29 spot check).",
    "column": "iOS NavigationSplitView compact-column back rules: Android navigation has no split view with a list column (ledger AND-T29 spot check).",
    "widgetkit": "iOS WidgetKit timeline entries and reload policy: Android's Glance widget redraws at the next boundary instead (NowNextWidgetUpdatesTest).",
    "swiftui": "iOS SwiftUI view or layout behaviour with no Compose counterpart.",
    "fileprot": "iOS file protection class (until first unlock): Android app storage is private and encrypted by the system.",
    "uiseed": "iOS UI-test seed or canned reply: Android's UI tests use their own seeds.",
    "rowtap": "iOS RowTapGate (waits out the double-tap window): Compose's combinedClickable already waits 300 ms, so Android has no gate (STATUS, M2 'No RowTapGate').",
    "queue": "iOS inbox queue acknowledgement and redelivery: Android applies the change directly, so there is no queue to acknowledge (PLAN §6.3 'App Group inbox').",
}

# --- Gap risk class by suite (money, sync, data loss, sharing, parsing, dates, accessibility, other) ---------------------
RISK = {
    "money": "BillEditorForm BillModel BillPresentation BillRuntime CurrencyFormatting ExportService FeatureCurrency SharedBills SharedBillsBalances SyncMergeAndMoney TrackedBasketPrice QuickExpense PaymentLink Round2Shopping",
    "sync": "Cycle1SyncEngine Cycle2Sync SharedOutbox SoleWriterRows ScanAllowance ClaudeReceipt Cycle2Pipeline",
    "data loss": "CompanionInbox ReceiptHistory ListViewSafety Round2AppShell IntentPerform",
    "sharing": "ShareAndCycle ShareSeed Cycle2Collab Cycle3CompanionUX LinkPreview LinkPrice StopAgendaVotes",
    "parsing": "BookingImport Cycle1ShoppingReceipt Cycle1ListDetail Cycle2ListDetail Round2ListDetail ModelLogic",
    "dates": "NowNextService NowNextPresentation Travel TravelMatrix TripDays TripViewModel TripZoneScreen TripCalendarExport DayMap Weather WeatherView NowNextActivity",
    "accessibility": "FlipClock Style LiveActivityPresentation",
}
RISK_ORDER = ["money", "sync", "data loss", "sharing", "parsing", "dates", "accessibility", "other"]
SUITE_RISK = {s: r for r, names in RISK.items() for s in names.split()}

# --- MANUAL: the hand-written part ----------------------------------------------------------------------------------
# "## Suite" is the Swift file without ".swift" and without the trailing "Tests". Then one line per case:
#   iOSCase = P KotlinClass › words of the Kotlin test name   (a port under another name; the words must name one test)
#   iOSCase = N reasonKey, or free text                        (not applicable to Android)
#   iOSCase = G risk | note                                    (a real gap, in another risk class than its suite's, or with a note)
#   * = N reasonKey                                            (every case of the suite without a same-named port)
# A case that matches by name needs no line. A case with no line is a gap of its suite's risk class.
MANUAL = """
## ListGroups
aGroupIsALayoutAtTheTopLevel = P GroupSyncTest › the structure group is five columns, all sent once any is set
theStructureGroupHasFiveColumnsAndGroupIDTravelsInIt = P GroupSyncTest › the structure group is five columns, all sent once any is set
aGroupSortsBeforeItsListsInABackupBatch = P GroupSyncTest › listBatches puts a group before the lists in it
aGroupsListsAreSortedAndLive = P ItemRulesTest › groupHomeSplitsGroupsFromPlainLists
aLeaversItemsAreAdminOnlyWhenUnticked = P ItemRulesTest › canRemoveTruthTable
anUntickedItemIsDeletedByItsAuthorOrAnAdmin = P ItemRulesTest › canRemoveTruthTable
membersDeleteOwnTurnedOffLeavesOnlyAdmins = P ItemRulesTest › canRemoveTruthTable
viewersRemoveNothingAndAddNothing = P ItemRulesTest › canRemoveTruthTable
aPendingTickCountsAsUnticked = P ItemRulesTest › canRemoveTruthTable
aListReadsItsRulesAndDefaultsWhenUnknown = P GroupSyncTest › lists decode with and without the group and rule columns
aRemoteRowCarriesTheGroupAndTheRules = P GroupSyncTest › lists decode with and without the group and rule columns
aRemoteItemCarriesWhoAddedWhoTickedAndTheWaitingTick = P GroupSyncTest › items decode their author, ticker, pending tick and removal stamps
aRolesHigherOfTheTwoWins = P ItemRulesTest › theHigherRoleWins
aLiveRowMeansTheRemovalWasRefused = P ItemRulesTest › aLiveRowInTheRemovalReplyMeansRefused
aRowWithADeletedAtMeansItWasRemoved = P GroupsWireTests › aRemovalAskedBackWithItsDeletedAtTellsRefusedFromRemoved
aRefusedAddIsAnnouncedToItsAuthorOnce = P ItemRulesEngineTest › a not-added tombstone tells the adder once
aTickIsPendingRefusedOrAsSent = P ItemRulesTest › theTickReplyIsPendingOrRefusedOrAccepted
tickTable = P ItemRulesTest › canTickTruthTable
untickAndCrossOutTable = P ItemRulesTest › untickingAndCrossingOutFollowTheTickToggle
addAndClearFollowTheirSwitchesForMembersOnly = P ItemRulesTest › addingFollowsTheAddToggle
tickedItemsFollowMembersCanClear = P ItemRulesTest › clearingNeedsATickedItem
anUnknownAuthorIsOfferedAndTheServerDecides = P ItemRulesTest › anUnknownAuthorIsOfferedTheDeleteAndTheServerDecides
anythingElseIsCustom = P ItemRulesTest › presetsAreComputedAndCustomShowsOtherwise
choresTurnsApprovalOnAndClearingAndDeletingOff = P ItemRulesTest › presetsAreComputedAndCustomShowsOtherwise
everydayIsTheDefaults = P ItemRulesTest › presetsAreComputedAndCustomShowsOtherwise
deletingAGroupKeepsOrDeletesItsLists = P GroupRepositoryTest › deleting a group can keep its lists or delete them
historyEntriesSayWhoAndWhen = P GroupsWireTests › theHistoryPageIsDecodedWithWhoAddedTickedAndRemoved
historyRestoreIsTheAuthorsAndTheAdmins = P GroupsWireTests › theHistoryPageIsDecodedWithWhoAddedTickedAndRemoved
movingBecomesCopyingWhereRemovalIsRefused = P ItemRulesTest › aMoveBecomesACopyWhenTheItemCantBeRemoved
movingInStartsFollowingAndMovingOutKeepsTheRules = P GroupRepositoryTest › a list put in a group starts by following the group's rules and stays out of the server
onlyTopLevelPlainListsMoveIn = P ItemRulesTest › theAddListsPickerOffersOnlyEligibleLists
restoreAndReviewBodiesAreBounded = P GroupsWireTests › theRequestsCarryExactlyTheContractsParameters
rulesRoundTripThroughTheWire = P GroupsWireTests › theRulesReplyIsDecodedWithItsPreset
theBackupSendsAGroupRootWithItsLists = P PersonalBackupTest › the backup sends a group root with its lists, group first
theBulkClearMessageCounts = P ItemRulesEngineTest › a bulk clear posts one cleared row with the count and a tombstone each
theFeedReadsTheNewActionsAndStillDropsUnknownOnes = P ItemRulesEngineTest › the feed reads the new actions and still drops unknown ones
theFootnoteNamesWhatIsRefused = P ItemRulesTest › theFootnoteNamesTheMissingPower
theMoveNoticesSaySoWithoutPromises = P GroupsWireTests › everyRefusalHasItsReasonAndWords
theRulesReplyAndTheRefusalsAreRead = P GroupsWireTests › everyRefusalHasItsReasonAndWords
## MembershipRules
plainListOwnerMakesAdminsAndTransfers = P MembershipRulesTests › plainListOwnerMakesAdminsAndTransfers
## AppGroupInbox
discardingKeepsOnlyTheActiveAccountsOperationsOfThatKind = P WatchOutboxTest › discarding keeps only the active account's toggles
corruptionFailsClosedWithoutOverwritingInbox = P WatchOutboxTest › corruption fails closed without overwriting the queue
migrationCommitsOnceAndKeepsCapturedLegacyOwner = N appgroup
independentWritersDoNotLoseConcurrentUpdates = N appgroup
deletingAnAccountKeepsOtherAccountsPendingChanges = N appgroup
unknownLegacyOwnerRemainsAvailableForExplicitRecoveryWithoutRebinding = N appgroup
## BillEditorForm
refusalsReachTheScreensOfTheirListAndBill = G money | a bill refusal reaching its list's and bill's screens
## BillModel
personalSettlementsFilterByListAndUnlistedNil = P RoomBillStoreTest › settlements are read per list and unlisted ones apart
aPersonalPaymentIsDeletedWhole = P RoomBillStoreTest › personal payments are observed as they change, and a payment is deleted
## BillPresentation
voiceOverValueNamesWhoHasWhat = P BillSentencesTest › talkback value names who has what
adjustableActionsStepByWholeUnits = P BillClaimViewModelTest › increment and decrement step by whole units
hadNoneShowsOnTheRowAndInVoiceOver = P BillPresentationTest › had none shows on the row and in TalkBack
dismissedBannersAreRemembered = P BillBannerStoreTest › the banner just dismissed stays dismissed
## BillRuntime
idsSortByTheirBytesAsTheirStringsDo = G money | UTF-8 byte order of ids against Kotlin's UTF-16 order is untested
sharedSnapshotsKeepTheirOrderOnTiesAndMixedCaseIDs = G money | tie order of shared snapshots with mixed-case ids
## BookingImport
inboxRejectsAPathOutsideItsFolder = P BookingInboxStoreTest › nothing to read is not kept, and a name can't carry a path
aQueuedBookingComesBackOldestFirstAndIsAcknowledged = P BookingInboxStoreTest › shared text is kept prepared and comes back oldest first
oldQueuedFilesAreSwept = P BookingInboxStoreTest › entries older than seven days are swept
bookingScanBodyIsExact = P BookingScanTest › the booking scan body is exactly the contract
bookingResponseMapsStatuses = P BookingScanTest › a booking reply maps the statuses the server answers
lenientDecodingSkipsABadEntry = P BookingImportTest › lenient decoding skips a field not an entry
pdfOverSizeFallsBackToFirstPage = P BookingImporterTest › a pdf with usable text goes as booking text and one without goes as a painted page 1, never as bytes
lockedPdfNeverReachesTheServer = P BookingImporterTest › a locked or damaged pdf never reaches the server
aFailedOrEmptyReplyBecomesAMessage = P BookingImporterTest › a failed or empty reply becomes a message
everyBookingStringIsShownAsPlainText = P BookingImportRoomTest › hostile words are cleaned and shown as plain text
rowWordsRenderAsTypedNotAsMarkdown = P BookingScreenTest › testHostileWordsAreShownAsPlainText
anArrivalInAnotherZoneReadsTheStopsClockAndTheEndpointsOwn = P BookingImportTest › the arrival note names the arrival city and its own zone
addRunsOnceEvenWhenTappedTwice = P BookingImportRoomTest › double tapping Add imports once
addImportedNeverReflows = P BookingImportRoomTest › Add waits while another trip is prepared and a late rebuild never wins
importedPlansKeepTheirDayZoneAndFields = P BookingImportRoomTest › imported plans keep their day, their zone and their fields
aNewTripIsNamedForTheCityAndTakesTheProposedDates = P BookingImportRoomTest › a shared booking with no trip that holds its dates goes to a new trip
aSharedBookingIsReadFromItsQueuedTextAndAcknowledgedOnlyByAdd = P BookingImportRoomTest › a shared booking is read from its text
discardingASharedBookingAcknowledgesItAndDeletesItsPdf = P BookingImportRoomTest › discarding a shared booking acknowledges it
aSharedPdfIsReadFromTheInboxFolderAndAFileOutsideItIsIgnored = P BookingInboxStoreTest › an id outside the inbox is ignored
rowSymbols = G parsing | the review row's mode and kind symbols
rowWordsNameTheTargetTheTimeAndTheEndpointsClock = G parsing | the review row's words (target, time, endpoint clock)
aDraftWithoutADayReadsNoDate = G dates | a draft without a day reads no date
tripDatesProposalUsesTheStopDetailsSave = G dates | the trip-dates proposal saving through the stop's details
## ClaudeReceipt
extractsTextFromMessagesReply = P AnthropicReceiptClientTest › the text block is read after an adaptive-thinking block
aReplyWithoutAFinishedTextBlockThrowsResponseParsingFailed = P AnthropicReceiptClientTest › a refusal, a cut-off reply or a reply without text can't be read
refusalsKeepTheirStatusAndBody = P AnthropicReceiptClientTest › refused requests read as iOS words them
noKeyAndSignedOutAsksNothing = P ReceiptScannerViewModelTest › signed out there's no allowance to ask for
## CollaborationExtras
theCrownGoesToWhoeverDidMostAndFinishersAreNoticed = P ListAssignmentsTest › the crown goes to whoever has done most and nobody on a tie
## CombinedSession
losingEditAccessDuringSessionPreventsMutation = P ShoppingSessionTest › losing edit access during a session prevents changes
mergeCombinesSameNameSameUnitByQuantity = P ShoppingSessionTest › merge combines the same name and unit by quantity
displayNameReflectsSourceLists = P ShoppingSessionTest › display name, emoji and colour reflect the source lists
initiallyCollectedItemCanJoinAfterRemoteUncheckAndRetainLaterProgress = P ShoppingSessionTest › an item collected at the start can join after a remote uncheck
## CompactColumnChange
* = N column
## CompanionInbox
importAddsItemsAfterExistingOnesInQueueOrderAndAcknowledgesTheBatch = P ShareViewModelTest › add puts the ticked items on the list as iOS applies a queued import
importRedirectsToPrimaryAndCountsItems = P ShareViewModelTest › a list gone meanwhile sends the items to the primary list and says so
importWithNowhereToGoStaysQueuedAndIsReportedOnce = P ShareViewModelTest › with every list gone the sheet says there are none
addItemsTrimsDropsBlanksKeepsOrderAndStampsTheRecipe = P ShareImportTest › ticked rows with a name are added, trimmed
addItemsSkipsViewOnlyAndBlanks = P ShareViewModelTest › the sheet opens on the account's lists it can change
addItemsToAListSharedWithAnotherAccountIsIgnored = P ShareViewModelTest › lists read for an account that has since signed out aren't written to
toggleOfAnItemThatNoLongerExistsOrOfAViewerListIsDroppedButAcknowledged = P WidgetToggleTest › a view-only copy's rows can't be ticked
aToggleWhoseAcknowledgmentFailedIsNotReappliedOverALaterEdit = P WatchCompanionTest › a replay after reconnecting never double-toggles, and the phone's own edit stands
travelImportMakesATripAndItsPackingListOnce = P ShareFlowTest › a shared booking makes a trip and its packing list
createListBuildsATypedListWithStyledItemsFromZero = P ClearlistIntentsTest › create list makes the list named, of the type given or general, with its items
recipeGoesToPrimaryWritable = P ClearlistIntentsTest › add items to list adds to a named list the user can change, from the recipe named
anImportWithoutItsOwnAmountGetsTheRememberedOneWhenSmartSuggestionsAreOn = P PurchaseHistoryTest › new items take the remembered amount only when smart suggestions are on
withSmartSuggestionsOffTheRememberedAmountIsNotUsed = P PurchaseHistoryTest › new items take the remembered amount only when smart suggestions are on
aRedirectBecomesTheAddedToNotice = P ShareSourcesTest › the redirect notice is the app's
anImportToAnOpenWritableListIsNeverRedirected = G data loss | an import to a writable list stays on it
toggleRecordsHistoryOnlyForGrocery = G money | a companion tick records a purchase only on a grocery list
recipeWithNoWritableListHasNowhereToGo = G data loss | a recipe with no writable list goes nowhere
addItemsToAnArchivedListStillAddsThem = G data loss | an add to an archived list still lands
aSavedEmojiIsKeptOnEveryWayItemsAreAdded = G other | a remembered emoji on every way items are added
failedAcknowledgmentKeepsMarkersAndTheRetryNeverAddsTheItemsTwice = N queue
anItemQueuedAfterAFailedPassIsAddedOnceAndTheEarlierOneIsNot = N queue
anEmptyQueueChangesNothingAndAcknowledgesNothing = N queue
anUnreadableInboxIsReportedAndNothingIsApplied = N queue
theMarkedOperationsOfAnotherAccountDoNotBlockAnImport = N queue
togglesApplyInQueueOrder = N queue
createListWhoseAcknowledgmentFailedIsNotCreatedTwice = N queue
queuesAreDrainedImportsFirstSoAListMadeInTheSamePassIsNotAnImportTarget = N queue
recordedOrphanDeletedButListedItemKept = N queue
nothingRecordedDeletesNothing = N queue
theDefaultChannelsReadAndAcknowledgeTheirOwnQueue = N queue
theStuckImportsComeBackSoTheAlertShowsOncePerBatch = N queue
## CrossOut
aSecondTapOnTheSameRowInsideTheWindowIsADoubleTap = N rowtap
aTapOnAnotherRowOpensTheWaitingRowAtOnce = N rowtap
onlyAnUncheckedEditableRowInDoubleTapModeOpensDirectly = P CrossOutGestureTest › collected rows and edit mode open at once in double tap mode
aCrossedOutRowFadesToFortyFivePercentOrSeventyUnderIncreasedContrast = P CrossOutFadeTest › a crossed-out row on screen fades again when high contrast text is toggled
theRowReadsTheFadeFromTheItem = G accessibility | the row's fade is read from the item (CrossOutFadeTest covers the contrast toggle only)
## CurrencyFormatting
wholeVariantHasNoDecimalSeparator = P CurrencyFormatTest › negative zero, NaN and infinity format as iOS does, and whole amounts have no decimals
currencyCodeDrivesSymbolAcrossLocales = P CurrencyFormatTest › symbols come from the code
germanLocaleUsesCommaDecimal = P CurrencyFormatTest › the currency's usual decimals and locale separators are used
roundsToTwoPlaces = P CurrencyFormatTest › a tie rounds on the amount as written, as ICU does on Android and iOS
asCurrencyUsesTheActiveCode = G money | formatting follows the active currency code (CurrencyFormatTest tests the code given)
negativeValuesFormat = G money | negative amounts format with their sign
## Cycle1Analytics
receiptNutritionComesFromCacheAndSkipsDeletedReceipts = P NutritionRepositoryTest › receipt nutrition comes from the cache
## Cycle1Companion
aiSubPermissionsFollowSettingsDefaultsOnceTheMasterSwitchIsOn = P AiSettingsTest › sub-permissions default on but the master switch gates them
primaryListPrefersGroceryThenPinnedThenFirst = P HomeContentTest › the primary writable list is the first writable grocery list
## Cycle1Home
freeTextTypesResolveIgnoringCaseAndSpacing = P TravelTest › free text from Siri resolves trip types leniently
detectedTripReadsFreeTextTripType = P TravelTest › free text from Siri resolves trip types leniently
## Cycle1ListDetail
storedEnumRawValuesStillDecode = G data loss | a stored enum raw value still decodes
missingReportsARenamedCase = G data loss | a renamed enum case is reported missing
## Cycle1ShoppingReceipt
scanTargetWinsAndDeletedTargetIsIgnored = P ReceiptsTest › scan target wins and a deleted or read-only target is ignored
duplicateReceiptLinesAreOfferedOnce = P ReceiptsTest › duplicate receipt lines are offered once and savings never
routePrefersStoreLayoutThenConfidentLearnedOrder = P ShoppingModeViewModelTest › a confident route learned for the list's store orders the aisles
## Cycle2Analytics
overviewSlicesOneArrayIntoMonthLastMonthToDateAndYear = P AnalyticsTest › overview slices one list into month, last month to date and year
inMemoryRangeMatchesTheFetchedHalfOpenRange = P AnalyticsTest › in-memory range is half open
nutritionReportMatchesPerFigureRulesAndReadsOnlyNeededCacheRows = P AnalyticsTest › nutrition report matches the per-figure rules
sectionsFromOneReceiptArrayAgreeWithTheStore = P AnalyticsTest › sections from one receipt list agree
## Cycle2Collab
nonceIsFreshHexWithMoreEntropyThanEitherFormerGenerator = P ShareLinksTest › invite tokens are 128 random bits in lowercase hex
hashIsLowercaseHexSHA256 = G sharing | the hash as lowercase SHA-256 hex
## Cycle2Intent
requireOnlyThrowsWhenNotAllowed = P AiSettingsTest › require only throws when not allowed, saying why
## Cycle2ListDetail
currencySymbolFollowsCodeAndLocaleThroughTheCache = P CurrencyFormatTest › budget symbols follow the currency
exactIndexAgreesWithTheRankedSearch = G other | the exact-name index agrees with the ranked search
cachedRelativeFormatterMatchesAFreshOne = N iOS formatter cache (a performance test): Android's relative text is formatted afresh
hotPathTimings = N iOS wall-clock timing of SwiftUI hot paths: Android's performance budget is in PERFORMANCE.md
## Cycle2Pipeline
unchangedTransactionsDoNotRewriteTheInbox = P WatchOutboxTest › unchanged transactions do not rewrite the queue
oneFetchReceiptDataMatchesTheLegacyExport = P ExportTest › one-pass AI sections match the per-figure analytics
checkOffsRefreshListsButNeverRecomputeReceiptData = N iOS snapshot pipeline for the App Group (widgets, intents): Android widgets read Room (PLAN §6.3 'App Group inbox')
aSaveWithoutChangeDetailsRefreshesEverything = N iOS snapshot pipeline for the App Group (PLAN §6.3 'App Group inbox')
identicalSnapshotBytesAreNotRewritten = N iOS App Group snapshot file (PLAN §6.3 'App Group inbox')
legacyUnboundedRecordIsReadAndTrimmedOnTheNextAcknowledgment = N iOS App Group completed-record file (PLAN §6.3 'App Group inbox')
boundedCompletedRecordKeepsEverySnapshotReadSmall = N iOS App Group completed-record file (PLAN §6.3 'App Group inbox')
markerLookupFetchesOnlyTheBatchInTheAccount = N iOS App Group marker lookup (PLAN §6.3 'App Group inbox')
## Cycle2ShoppingReceipt
soloRowsExposeNotesPriceAndLiveActivityTarget = P ShoppingSessionTest › solo rows expose notes, price and the live-update target
## Cycle3CompanionUX
sharedBookingTextMatchesWholeWordsOnly = P TravelTest › shared text needs a strong sign or two weak ones
destinationIsNilWhenTheTextNamesNone = P TravelTest › destination is null when the text names none
offTagsGiveAnAisleOnlyWhenRecognised = P AddSourcesTest › Open Food Facts tags give an aisle only when recognised
## Cycle3ListUX
promptStartsWithTheTemplateNameAndUsesTheTypedOne = P HomeViewModelTest › a template starts a list with the typed name, or its own for a blank one
## DayMap
theWordsMatchTheDesign = P DayMapSourcesTest › the Android-only words are the design's
## ErrorText
aDroppedConnectionIsOnePlainSentence = P ErrorTextTest › no reply reads as one plain sentence, never the system's text
systemAndDecodingErrorsNeverShowTheirText = P ErrorTextTest › a parser's or the platform's text is never shown
aFailureOnThisDeviceSaysTryAgain = P ErrorTextTest › the given fallback replaces the connection sentence
## ExportService
csvTotalsMatchReceiptsAndEscapeCommasQuotes = P ExportTest › csv escape quotes separators, quotes and line breaks
summaryGroupsByLocalMonth = P ExportTest › summary csv has one row per month, oldest first
summaryRoundsEachTotalToThePennyFirst = G money | the monthly summary rounds each total to the penny before adding
## ExtensionItemMutation
reversedWatchDeliveryCannotUndoNewerIntentAfterStoreReload = P WatchCompanionTest › reversed watch delivery cannot undo a newer intent
viewerCannotCheckOffThroughAnExtension = P ShoppingSessionTest › a viewer cannot check off through a companion
toggleMustMatchTheOwningList = P ShoppingSessionTest › a toggle must match the owning list and item
## FeatureCurrency
defaultsToGBPWhenNothingIsStored = P DataStoreAppSettingsTest › every setting reads as its iOS default until set
choosingEuroFormatsAmountsInEuros = P CurrencyFormatTest › budget symbols follow the currency
symbolLookupFollowsACodeChangeImmediately = P CurrencyFormatTest › budget symbols follow the currency
commonCurrenciesComeFirstThenEveryOtherByName = P CurrencyCatalogTest › the common currencies come first, in iOS's order, with their names
searchMatchesNameOrCodeIgnoringCase = P CurrencyCatalogTest › a search matches names and codes, ignoring case and accents, in the list's order
settingsSummaryShowsSymbolAndCode = P CurrencyCatalogTest › the Settings row shows the symbol and the code, or the code alone when it is its own symbol
appGroupChoiceWinsOverLegacyValue = N iOS legacy currency key read from the App Group: Android never had the legacy key (PLAN §6.3 'App Group inbox')
legacyValueIsUsedUntilAChoiceIsMade = N iOS legacy currency key read from the App Group: Android never had the legacy key (PLAN §6.3 'App Group inbox')
## FlipClock
spokenTextSpellsUnitsOut = P FlipClockTest › the clock is one node reading the units spelled out
readableAccentReachesThreeToOne = P FlipClockTest › amber digits are darkened to 3 to 1 on a white card
digitInkReachesThreeToOneOnTheCardInEveryStyle = P FlipClockTest › digits reach 3 to 1 on the card in every style
liveActivityRunsInsideActivityKitsEightHours = N activity
plannerStartsForTheSoonestEventInsideTheWindow = N activity
plannerEndsWhenNothingQualifiesOrAnotherListIsSoonest = N activity
plannerUpdatesWhenTheDateMovesAndLeavesAnUnchangedOneAlone = N activity
plannerRestartsWhenTheFixedAttributesDiffer = N activity
## FoldLayout
* = N fold
## InboxContractVector
everySharedActionVectorGetsTheServersAnswerFromTheSwiftValidator = P InboxContractVectorTest › every shared action vector gets the servers answer from the Kotlin validator
## InboxChecks
vector = P InboxChecksTest › shared vector
## InboxReconcileApply
theSwiftGuardEqualsApplyGuardedOnSharedCases = P InboxReconcileApplyTest › the Kotlin guard equals applyGuarded on shared cases
## InboxOutbox
captureKeyRoundTripsInTheKeychain = P EncryptedInboxCaptureKeyStoreTest › capture key round trips in the Keystore
## IntentPerform
aiOffThrowsBeforeReading = P ClearlistIntentsTest › with AI and Automation off every intent but Start Shopping is refused, in iOS's words
aSubPermissionTurnedOffNamesTheAction = P ClearlistIntentsTest › each switch an intent needs refuses it alone, naming its action
readListSpeaksRemainingOrDone = P ClearlistIntentsTest › read list and its summary find the list by name, and say so when there's none
readListWithAMissingNameSpeaksTheErrorAndListsTheOthers = P ClearlistIntentsTest › read list and its summary find the list by name, and say so when there's none
listSummarySpeaksTheCounts = P ClearlistIntentsTest › read list and its summary find the list by name, and say so when there's none
groceryCountSpeaksLeftDoneOrEmpty = P ClearlistIntentsTest › read grocery list and its count say what's left
readGroceryListSpeaksUncheckedItems = P ClearlistIntentsTest › read grocery list and its count say what's left
groceryListIsTheStoredOneThenPinnedThenFirst = P HomeContentTest › the primary writable list is the first writable grocery list
startShoppingOpensTheGroceryList = P ClearlistIntentsTest › start shopping opens the grocery list, with AI and Automation off too
addToGroceryListNamesTheItemOrTheCount = P ClearlistIntentsTest › add to grocery list adds to the primary list it can change
checkOffItemQueuesAndMirrorsTheToggle = P ClearlistIntentsTest › check off item ticks the best match on the grocery list
checkOffItemsReportsWhatItFoundAndWhatItMissed = P ClearlistIntentsTest › check off items says which it ticked and which it couldn't find
createListQueuesTheListAndSpeaksTheCount = P ClearlistIntentsTest › create list makes the list named, of the type given or general, with its items
packingListClampsTheDaysAndQueuesTheTrip = P ClearlistIntentsTest › generate packing list plans the days asked for, kept to one to sixty, from now
grocerySpendingSpeaksTheMonthOrAsksForReceipts = P ClearlistIntentsTest › grocery spending is this month's total and trips
spendingDataSpeaksTripsAndTopCategories = P ClearlistIntentsTest › get spending data adds last month and the top three categories
nutritionProfileSpeaksWholeNumbersOrAsksForReceipts = P ClearlistIntentsTest › the nutrition profile is said in whole numbers that never trap
priceHistorySpeaksAverageAndRange = P ClearlistIntentsTest › item price history is the average and range of a product's prices
analyticsExportReturnsTheStoredJSON = P ClearlistIntentsTest › the full export's JSON is the value, with its size in bytes
shortcutsStayWithinAppleLimit = N Apple's limit of ten App Shortcuts: Android's shortcuts.xml has its own count (AppShortcutsXmlTest)
toggleEditsSnapshotAndQueues = N queue
readListReadsAViewOnlyList = G sharing | read list on a view-only list
groceryIntentsNeedASyncedList = G sync | grocery intents need a synced list
addItemsRefusesViewOnlyEnqueuesOnce = G sharing | add items refuses a view-only list and enqueues once
addItemsWithNoNamesThrowsAndWritesNothing = G data loss | add items with no names throws and writes nothing
checkOffItemRefusesAViewOnlyGroceryList = G sharing | check off item refuses a view-only grocery list
writesRefuseAfterAccountSwitch = G data loss | an intent write after an account switch is refused
addItemsRefusesAListFromAnotherAccount = G data loss | add items refuses another account's list
checkOffRefusesAListSnapshotFromAnotherAccount = G data loss | check off refuses a list snapshot from another account
## LinkPreview
theRenameToastSaysWhereTheNameCameFromAndStaysSixSecondsLongerWithVoiceOver = P LinkItemNamingTest › the rename toast says where the name came from and stays longer with a screen reader
onlyAValidHttpsLinkOpens = P LinkOpenerTest › only https opens
aHugePictureIsDecodedAtTheCardSizeNotItsOwn = G parsing | a huge preview picture is decoded at card size
aKnownPictureLoadsWithNoNetworkAndDownsampled = G parsing | a cached preview picture loads offline, downsampled
aLateTitleNeverRenamesOnAGoneOrReadOnlyList = G data loss | a late title never renames an item on a gone or read-only list
## LinkPrice
uiTestRepliesAnswerOnlyTheKettleInOrder = N uiseed
theAddBarsLatePreviewSavesThePriceWithOrWithoutTheName = G money | the add bar's late preview saves the price with or without the name
## LiveActivityPresentation
allCollectedShowsDone = P ShoppingNoticeTest › everything collected reads all collected and done
noNextItemWhenEverythingShownIsChecked = N activity
noNextItemForAnEmptyOrMissingAisle = N activity
expandedRowsStartAtTheTopWhileTheNextItemIsAmongThem = N activity
expandedRowsHandleNoItemsAndNoRoom = N activity
showsTheNextItemInsteadOfTheListEmoji = N activity
withoutANextItemFallsBackToTheList = N activity
blankItemEmojiFallsBackToTheList = N activity
## ModelLogic
quantityTextHidesTheDefaultSingleEach = P IdsAndFormatTest › quantities read like iOS
quantityTextFormatsWholeAndFractionalQuantities = P IdsAndFormatTest › quantities read like iOS
## NowNextActivity
aPlanThatHasStartedMovesTheWidgetOnToTheNext = P TripNowNextWidgetTest › once a plan has started the widget moves on to the next one
theWordsFollowThePhase = P TripNowNextWidgetTest › before the leave-by time the big line says Leave in
onlyLeaveInAndStartsInCountDown = P TripNowNextWidgetTest › from the leave-by time until the start it says Time to leave with no timer
theLinkCarriesTheTripTheStopAndTheDay = P TripNowNextWidgetTest › the link has the id, stop and day in that order with lowercase ids
theLinkIsTheOneTheAppReadsBackAsTheDay = P TripNowNextWidgetTest › a tap opens the plan's day through the day link
anEmptyWidgetOpensTheApp = P TripNowNextWidgetTest › with nothing coming up it says No plans coming up
eachSlotShowsItsOwnPhase = P NowNextTest › widgetContentFollowsThePhase
theTimelineHasAnEntryNowAndOneAtEveryLeaveByAndStart = P NowNextWidgetUpdatesTest › the next redraw is the first leave-by or start after now
withNoEntriesTheTimelineIsOneEmptySlotReloadedInSixHours = N widgetkit
entriesAllInThePastReloadInAnHour = N widgetkit
theTimelineKeepsAtMostSixteenBoundaries = N widgetkit
anActivityStartsForTheNextPlan = N activity
anActivityTheSystemEndedIsClearedAndAFreshOneStarted = N activity
syncingTwiceNeverStartsASecondActivity = N activity
aNewNextPlanOnTheSameTripUpdatesTheActivityInPlace = N activity
aChangedTravelTimeUpdatesTheActivity = N activity
theActivityEndsWhenThePlansRunOut = N activity
anotherTripEndsTheFirstAndStartsItsOwn = N activity
aRenamedTripRestartsTheActivityBecauseAttributesAreFixed = N activity
strayDuplicatesAreEnded = N activity
nothingStartsWhenTheUserTurnedLiveActivitiesOff = N activity
turningLiveActivitiesOffStillLetsARunningOneEnd = N activity
aRefusedStartIsIgnoredAndTriedAgainAtTheNextSync = N activity
staleAtLeaveByWhenThereIsTravelElseAtTheStart = N activity
fromTheSecondOfLeaveByTheActivityIsStaleAtTheStart = N activity
moreRelevantInTheLastHour = N activity
## NowNextPresentation
entryLinkNamesTheTripStopAndDay = P TripNowNextWidgetTest › the link has the id, stop and day in that order with lowercase ids
entriesRoundTripThroughJSON = N widgetkit
activityPlannerUpdatesInPlaceAndRestartsForAnotherTrip = N activity
activityPlannerEndsWithoutATarget = N activity
staleDateIsLeaveByElseStart = N activity
attributesStateIsCompact = N activity
## NowNextService
aStaleValueIsUsedAndTheLegUsesThePlansOwnMode = P NowNextFeedTest › a stale value is used and the leg uses the earlier plans own mode
onlyTheFirstThreeUpcomingPlansWithinTheHorizonAreAsked = P NowNextNoticesTest › the next three legs are asked for in the foreground only
aPlanThatAlreadyHasATravelTimeOrNoLegIsNotAsked = P NowNextNoticesTest › a plan that already has a travel time or no leg is not asked for
neverLateAReminderLessThanFiveSecondsAheadIsNotScheduled = P NowNextNoticesTest › never late a reminder less than five seconds ahead is not armed
turningTheSettingOffRemovesEverythingButKeepsTheFiredLedger = P NowNextNoticesTest › turning reminders off disarms them
withoutPermissionNothingIsScheduledAndPendingOnesGo = P NowNextNoticesTest › without permission nothing is armed and armed ones go
aTripOverLeavesNothingPending = P NowNextNoticesTest › a trip over leaves nothing armed
theIntervalIsAbsoluteAcrossTheSpringForwardGap = P NowNextNoticesTest › the moment is absolute across the spring forward gap
sixSlotsAreAlwaysLeftForLeaveReminders = P NowNextNoticesTest › nothing beyond a day ahead and at most six are held
fullyUsedBudgetStillHoldsTheSixSoonestLeaveReminders = P NowNextNoticesTest › nothing beyond a day ahead and at most six are held
inTheBackgroundNothingIsFetched = P NowNextNoticesTest › the next three legs are asked for in the foreground only
theCardAsksOnlyWhenNotificationsWereNeverAsked = P LeavePromptCardTest › the card asks when notifications were never asked
theNewKeysAreTheOnesTheDesignNames = P NowNextNoticesTest › the two ledgers keep iOS's keys
aLinkWithAStopAndADayStoresTheKeyLowercase = P AppLinksTest › a link with a stop and a day stores the trip day lowercase before the list
aPlainListLinkOrABadDayStoresNothing = P AppLinksTest › a plain list link or a bad day stores no trip day
leaveRemindersAreOnByDefault = P AppSettingsTest › every setting has the iOS key, default and stored type
aRefreshStartsTheActivityOnlyWithinEightHoursOfTheNextPlan = N activity
aRefreshMovesTheActivityToTheFollowingPlanOnceTheFirstHasStarted = N activity
aRefreshEndsTheActivityWhenThePlansAreOver = N activity
aRefreshEndsTheActivityWhenThePlanIsDoneOrTheTripIsArchived = N activity
aRefreshPublishesTheSnapshotAsksForLegsAndSchedules = N activity
aReminderTapRoundTripsThroughTheRequestsUserInfo = G dates | a reminder tap round trips through the request's user info
## NumericCrashSafety
avatarIndexHandlesEveryIntegerSignIncludingMinimum = P CollaboratorTest › avatar palette index is safe for every hash
## PaymentLink
paymentHandleRuleSaysWhatEachProviderTakes = P PaymentLinkTest › handles normalise and validate per provider
paymentHandleTrimsAndRejectsInvalid = P PaymentLinkTest › handles normalise and validate per provider
## Place
placeTextComparesByScalarAndAStalePlaceIsNeverSent = P PlaceSyncTest › a place the text no longer names is never sent
placeFromAMapItemUsesItsNameCoordinatesAndZone = N iOS MKMapItem: Android resolves a place through its own geocoder (PlaceSearchTest › a suggestion without a place is resolved by geocode)
## ProductNaming
listAndAnalyticsLookupsFindTheSameMangoInEveryStore = P ReceiptsTest › list and Buy Again lookups find the same mango in every store
## ReceiptHistory
productKeysAreRebuiltAndBasketAndNutritionKeysFollow = P RoomStartupMaintenanceTest › product keys are rebuilt once per key version
productKeysRebuildOncePerVersion = P RoomStartupMaintenanceTest › product keys are rebuilt once per key version
mirroredAndDeletedLinesAreShownOnce = P ReceiptsTest › mirrored lines are shown once
uiTestSeedIsIdempotentAndShapedLikeRealScans = N uiseed
## Round2AppShell
importsForAGoneOrReadOnlyListGoToThePrimaryList = P ShareViewModelTest › a list gone meanwhile sends the items to the primary list and says so
unopenableStoresFallBackToATemporaryStoreInsteadOfCrashing = N iOS opens a temporary in-memory SwiftData store when the store is unopenable: Room never falls back to memory (PLAN §6.3 'iCloud (CloudKit) personal sync')
aStoreThatOpensClearsLastLaunchsWarnings = N iOS temporary-store banner state (ACCESSIBILITY.md: ContentView's temporary-store banner has no Android twin)
## Round2Companion
shareDefaultsToThePrimaryGroceryList = P ShareImportTest › the grocery list is chosen when it's offered, else the first list
## Round2ListDetail
predictiveTextWordIsNotAPaste = P AddSourcesTest › a predictive text word is not a paste
barcodeResponseFallsBackFromAnEmptyEnglishName = P AddSourcesTest › a barcode reply falls back from an empty English name
malformedBarcodeResponsesThrowInsteadOfCrashing = P AddSourcesTest › malformed barcode replies fail instead of crashing
negativeSuggestionLimitIsEmptyNotATrap = P SuggestionBankTest › a negative suggestion limit is empty, not a trap
scannerOnlyAsksForCodeTypesTheOutputSupports = N iOS AVCaptureMetadataOutput code types: Android's ML Kit scanner takes its formats from its options
shakeChipForAClearedListAddsNothing = G other | a shake chip for a cleared list adds nothing
## Round2Shopping
mergedRowCompletesAfterOneIslandTapPerSource = P ShoppingSessionTest › a merged row completes after one live-update tap per source
fractionDigitsFollowTheCurrency = P CurrencyFormatTest › the currency's usual decimals and locale separators are used
savingsLinesAreNotPurchasesButStillInTheTotal = P ReceiptsTest › savings line does not replace the total
itemLookupResolvesToTheBestContainingName = P AnalyticsScreenTest › item lookup finds the best name in receipts and in check-offs
checkOffNamesMatchByContainment = P AnalyticsScreenTest › item lookup finds the best name in receipts and in check-offs
openFoodFactsNumbersAreBoundedAtDecode = P OpenFoodFactsTest › only finite plausible figures survive
flowLayoutNeverUsesAnInfiniteSize = N swiftui
lookupCacheIsSafeUnderConcurrentUse = G other | the lookup cache is safe under concurrent use
malformedSyncedValuesStayFiniteEverywhere = G money | malformed synced values stay finite everywhere
loyaltyRatesRejectNonFiniteValues = G money | loyalty rates reject non-finite values
purchaseHistoryIgnoresBrokenQuantities = G money | purchase history ignores broken quantities
nanQuantitiesNeverReachASuggestion = G money | NaN quantities never reach a suggestion
resolvedDefaultsAreFiniteWhenEveryQuantityIsNaN = G money | resolved defaults are finite when every quantity is NaN
nutritionTotalsStayIntConvertibleWithPoisonedRows = G money | nutrition totals stay Int-convertible with poisoned rows
## ScanAllowance
balanceRPCIsReadAndOfflineThrows = P ScanAllowanceTest › balance RPC decodes an object or a row
refreshSignedOutAsksNothingAndKeepsTheLastBalance = P ReceiptScannerViewModelTest › signed out there's no allowance to ask for
staleLeaseNeverRecordsABalance = G sync | a stale lease never records a balance
## ShareAndCycle
budgetRatioNeedsBothNumbers = P ListDetailTest › budget usage ratio requires budget and prices
sharedPdfIsCopiedIntoTheInbox = P ShareViewModelTest › a shared pdf is copied into the inbox with its name
aSharedPdfSavedLongAgoSurvivesTheLaunchSweep = P BookingInboxStoreTest › the sweep ages an entry by when it was shared, not by its files' dates
oversizePdfIsRefused = P BookingInboxStoreTest › a pdf over ten megabytes is refused and leaves nothing behind
importBookingEnqueuesPreparedText = P ShareViewModelTest › text of at least twenty characters can be imported as a booking and is kept prepared for the app
theActivationRuleParsesAndTakesAPdfTextAndAWebLink = P SharedIntentTest › a text share offers its text, and no pdf
theActivationRuleOffersImagesAndLeavesFileLinksAndOtherFilesAlone = P ShareTargetActivationPortTest › the activation rule leaves photos and file links alone
## ShareSeed
titleSplitsAndCaps = P ShareImportTest › long shares are capped, never splitting a character
seedTextIsTheTitleElseTheLastPathComponentWithSpaces = P ShareImportTest › a shared link list takes its first web link
singleTitleUsesHostAsRecipe = P ShareImportTest › a page with its title is one item, the page's host its recipe
boundariesIncludeStartAndMidnightsAcrossDST = P NowNextWidgetUpdatesTest › the next redraw is the first leave-by or start after now
boundariesAlreadyPastAreDropped = P NowNextWidgetUpdatesTest › a plan checked off or crossed out is no boundary
resolveFallsBackToPrimary = P ShareImportTest › the grocery list is chosen when it's offered, else the first list
deepLinkOpensTheList = P AppLinksTest › a widget link asks Home for its list
liveEventShowsUntilTheCelebrationEnds = G dates | the live event shows until its celebration ends
## SharedBills
removingAParticipantUnclaimsTheirPartsAndSendsOneDelete = G money | removing a participant unclaims their parts and sends one delete
billPullPagesByIdAndFailsWhenAPageMakesNoProgress = G sync | the bill pull pages by id and fails when a page makes no progress
## SharedBillsBalances
anAnswersReplyStartsTheBackoffAgainAtOneSecond = G money | an answer's reply restarts the backoff at one second
## SharedOutbox
billFilesKeepTheirEnvelopesAndPaths = P SharedBillsTest › outbox ops are written in iOS's shape
voteFilesKeepTheirEnvelopesAndPaths = P SharedVotesTest › outbox round trips and foreign scopes are discarded
filesAreReadBackOnlyAsVersionOneOfThisAccount = P SharedVotesTest › outbox round trips and foreign scopes are discarded
aBillOutboxWrittenBeforeIsReadAndSentAsQueued = P SharedBillsTest › offline claims survive a restart and replay in order
aBillCacheWrittenBeforeShowsOffline = P SharedBillsTest › offline cache round trips
aVoteOutboxAndCacheWrittenBeforeAreReadAndSentAsQueued = P SharedVotesTest › offline votes replay in order after a restart
theStoresFilesAreWrittenAtomicallyAndProtectedUntilFirstUnlock = N fileprot
theGuestScopeWritesNothingAndReadsOnlyABillsCache = G sync | the guest scope writes nothing and reads only a bill's cache
aBillOutboxsOtherOpsReadBackAndAnUnreadableOneIsSkipped = G sync | a bill outbox's other ops read back and an unreadable one is skipped
billNetworkErrorsBackOffAndASuccessStartsAgainAtOneSecond = G sync | bill network errors back off and a success restarts at one second
voteSuccessStartsTheBackoffAgainAtOneSecond = G sync | a vote success restarts the backoff at one second
aBill401RefreshesTheSessionOnceAndSendsAgain = G sync | a 401 on a bill refreshes the session once and sends again
aVote401RefreshesTheSessionOnceAndSendsAgain = G sync | a 401 on a vote refreshes the session once and sends again
suspendStopsABillRunAndDropsTheReplyUnderWay = G sync | suspend stops a bill run and drops the reply under way
suspendStopsAVoteRunAndDropsTheReplyUnderWay = G sync | suspend stops a vote run and drops the reply under way
anAccountTransitionStartsTheBackoffAgainAtOneSecond = G sync | an account transition restarts the backoff at one second
aSendHeldAcrossAnAccountTransitionDoesntHoldTheNextAccountsSends = G sync | a send held across an account transition doesn't hold the next account's sends
aRefusalStartsTheBackoffAgainAtOneSecond = G sync | a refusal restarts the backoff at one second
suspendCallsOffAPullUnderWay = G sync | suspend calls off a pull under way
aRetryWaitsForTheRunUnderWayThenRunsAgain = G sync | a retry waits for the run under way, then runs again
## SoleWriterRows
aStalePlaceIsClearedNotSentOnASoleWriterRow = P SoleWriterRowsTest › a place cleared before sharing is cleared on the server
## StopAgendaVotes
aSharedTripsStopShowsVotesToEveryMember = P TripStateVotesTest › a shared stop the store shows votes for shows them
anArchivedTripShowsNoVoteButton = P TripVotesScreenTest › testAnArchivedTripShowsNoVoteButton
anArchivedRootShowsNoVoteButton = P TripVotesScreenTest › testAnArchivedRootShowsNoVoteButton
aPersonalTripShowsNoVotesEvenWhenTheStoreHoldsSome = P TripVotesScreenTest › testAPersonalTripShowsNoVotesEvenWhenTheStoreHoldsSome
noVotesWhereTheStoreDoesNotShowThem = P TripStateVotesTest › no votes where the store doesn't show them
votesOnlyOnACrossedOutIdeaDoNotSortTheBoard = P TripVotesScreenTest › testVotesOnlyOnACrossedOutIdeaDoNotSortTheBoard
## Style
compactAgesReadShort = P RelativeTextTest › activity ages read as iOS's abbreviated ones
theChosenStyleIsSaved = P ThemeChoiceTest › every saved style is the design system's style with the same raw value
everyIconExists = P ClearlistIconsTest › every icon a list can show exists
theEmojiKeyboardTakesEmojiNotLetters = N iOS forced emoji keyboard: Android uses the Jetpack emoji picker in a sheet (PLAN §6.3 'Forced emoji keyboard')
rowsInAGroupKnowTheirPlace = G accessibility | rows in a group know their place (position in set)
textOnAListColourReads = P ListColorsTest › text on a list colour's base reads at 4,5 to 1
## SyncMergeAndMoney
sumsArePennyExact = P CurrencyFormatTest › money sums are exact in pennies
emptySumIsZero = G money | an empty sum is zero
roundsToCents = G money | amounts round to cents
## TrackedBasketPrice
latestPricesTakeEachItemsNewestPurchaseAndItsStore = P ReceiptsTest › latest prices take the newest receipt and its store
basketCostFollowsTheFirstPricedItemsAndShowsAPriceChange = P BasketTrackerViewModelTest › the tracker lists the baskets newest first, costed at the newest prices, in Settings' currency
basketCostRoundsEachPriceToThePenny = G money | a basket's cost rounds each price to the penny
aBasketOfOneOrNoneAndUntrackedPrices = G money | a basket of one or none, and untracked prices
## TravelMatrix
theWordsAreTheDesigns = P DayMapSourcesTest › the Android-only words are the design's
undoOnAnotherStopDoesNothing = G dates | undo on another stop does nothing
## Travel
aRequestTakenBackBeforeItsDwellIsNeverFetched = G dates | a request taken back before its dwell is never fetched
aServerBackoffOverridesTheDoublingAndEarlierHoursAreShownGreyed = G dates | a server backoff overrides the doubling and earlier hours show greyed
theCacheFileIsProtectedAndCanBeWiped = G dates | the travel cache file can be wiped (its iOS file protection does not apply)
## TripCalendarExport
snapshotLeavesOutDeletedPlansAndKeepsCrossedOutOnesMarked = P TripCalendarShareTest › snapshotLeavesOutCrossedOutMarkedAndATickWins
aPlanCloudKitMirroredTwiceIsExportedOnce = P TripCalendarShareTest › aPlanReadTwiceIsExportedOnce
exportWritesUTF8WithoutAByteOrderMarkUnderCalendar = P TripCalendarShareTest › exportWritesUTF8WithoutAByteOrderMark
## TripDays
localTimesThatDontExistMoveForward = P TripTimeTest › local times that do not exist move forward
## TripViewModel
rezoningFollowsOnlyTheSubStopsThatInheritTheZone = P TripPlanEditsTest › changing a stop's zone keeps wall-clock times
moveEarlierAndLaterStepOneAmongTheDaysPlans = P TripPlanEditsTest › move earlier and later take the neighbouring slot and stop at the ends
theLateLookupNeverOverwritesThePersonsOwnPick = G dates | a late place lookup never overwrites the person's own pick
onlyThePinLineGoesWhenAPlaceArrives = G dates | only the pin line goes when a place arrives
writingTouchesOnlyTheChangedSlots = G dates | writing touches only the changed slots
## TripZoneScreen
theDeviceZoneIsFollowedWhenTheSystemChanges = P TripZoneTest › device zone follows the system
tripScreensReadTheDeviceZoneFromTheEnvironment = P TripZoneSourcesTest › no trip screen reads the phone's zone from the clock
theFollowersZoneIsAFixedValueSoAChangeIsVisible = N swiftui
aViewUnderTheFollowerIsRedrawnWhenTheSystemZoneChanges = N swiftui
## VerticalBars
* = N bars
## Weather
rainChanceReachesFourPointFiveToOne = P FlipClockTest › the rain chance reaches 4_5 to 1
updatedAtOnlyWhenStale = P WeatherStoreTest › updated at is given only when stale
## WeatherView
# AP1: the money, sharing, parsing and accessibility ports (test pass AP1). Cases ported under another name, and the ones that do not apply.
## BillEditorForm
saveBillIsOffOnceTheBillIsSaved = P BillReviewFixesTest › a tap on Save Bill after the bill was saved makes no second bill
theTotalCardOfThePayerReadsInTheThirdPersonForSomeoneElse = P BillSentencesTest › owe lines follow the payer
## Cycle1ShoppingReceipt
receiptHeuristicNeedsKeywordsAndCurrency = N iOS Find Receipts in Photos (ReceiptPhotoDetector): iPhone-only by owner decision, 2026-11-06 (PLAN section 6.3; PLAY_DATA_SAFETY section 8.2); Android reads no photo library and has no detector
## Round2Shopping
theChosenCurrencyCountsAsACurrencyMarker = N iOS Find Receipts in Photos (ReceiptPhotoDetector): iPhone-only by owner decision, 2026-11-06 (PLAN section 6.3; PLAY_DATA_SAFETY section 8.2); Android reads no photo library and has no detector
## StopAgendaVotes
theStopOpensItsVotesOnlyOnASharedTripsLiveScreen = P TripViewModelRoomTest › a stop opens its votes when it appears
## IntentPerform
aToggleOnAListThatCannotBeChangedDoesNothing = P ShoppingNotificationTest › a tap for another account, or on a view-only list, changes nothing
# AP1 end
# PAR: the Android parity batch. The parity defects AP1 and AP2 held back are ported under their iOS names, each with the fix
# that makes it pass, so they need no line here and their G lines are gone:
#   BillEditorForm.theScanFallbackIsThePlainServerMessage (BillEditorFormTest).
#   CompanionInbox.aListIsMarkedUpdatedWhenItemsAreAddedAndOnlyThen (CompanionInboxPortTest; it held the import, link and
#   recipe halves as aListIsMarkedUpdatedWhenItemsAreAddedByImportLinkAndRecipe).
#   BillRuntime.aBurstRebuildsItsListOnceAndTellsTheScreensOnce, aListReadMidBurstIsWhatItsRowsSay and
#   aPaymentReadMidBurstIsWhatItsRowsSay (BillRuntimePortTest). aListForgottenOrAnAccountChangedMidBurstStaysGone was ported
#   again from its current iOS text (the lists waiting for their rebuild, and no screen told for the old account).
# PAR end
"""

# AP2: ports under another name and cases not applicable (sync, data loss, dates, other). Appended to MANUAL below.
MANUAL_AP2 = """
## SharedOutbox
suspendCallsOffAWaitingRetryAndSettleWaitsOnlyForTheVotes = P SharedOutboxPortTest › suspendCallsOffAWaitingRetryInBothStores
settleWaitsForAProbeOnlyInTheVotes = N the iOS bills' test-only settle skips a probe under way and the votes' waits for it; Android's internal test-only settle waits for every launched job (probe and retry) in both stores, so the bills half has no counterpart
## CompanionInbox
importKeepsAnAmountItCameWithAndAnImportedItemIsNotMergedWithADuplicate = P CompanionInboxPortTest › anImportedItemIsNotMergedWithADuplicate
anImportThatCameWithAnAmountKeepsItEvenWhenSomethingIsRemembered = N Android's share target, deep link and intents send names only, so no item arrives with an amount of its own: ListAdd picks it (the remembered one, else the default); the duplicate half of the case above is ported
## ListViewSafety
aRowHandedADeletedListDrawsNothing = N SwiftData model lifetime: a deleted model can't load its stored enum, so a row handed one must draw nothing; Android rows draw immutable snapshots read from Room, never a detached model (as retainedEditorRejectsDeletedModelsBeforeAndAfterSave)
## ReceiptHistory
storedPhotosAreClearedInBatchesKeepingTheResults = N Android never stored a receipt photo (its Receipt has no image field), so there is no legacy photo clean-up; the launch key rebuild is RoomStartupMaintenanceTest
photoCleanUpRunsOnce = N Android never stored a receipt photo (its Receipt has no image field), so there is no legacy photo clean-up; the launch key rebuild is RoomStartupMaintenanceTest
launchMaintenanceLeavesOnlyParsedResults = N Android never stored a receipt photo (its Receipt has no image field), so there is no legacy photo clean-up; the launch key rebuild is RoomStartupMaintenanceTest
## FlipClock
lowFrequencyDropsSeconds = N Android always shows the seconds in the final day: iOS drops them on an always-on display, which a composable can't be told (FlipClock.kt)
## NowNextService
theTripPushesTheDayOnceWhenTheStopIsInItAndLeavesOtherTripsKeys = P TripViewModelRoomTest › the open day resolution follows the iOS rules
aSharedTripOfAnotherAccountIsLeftOut = P NowNextFeedRoomTest › collects plans of live trips only
aTripRootAndItsStopsAreTripNodesSoTheCountdownSkipsThem = P EventCountdownNoticesTest › trip roots leave the event countdown
theRequestIsIdentifiableByItsStopAndDay = N iOS gives the day request an id for SwiftUI's navigationDestination(item:); Android keeps it as a (stop, day) pair in TripViewModel.openTripDay
## TripZoneScreen
itemDetailsShowsTheZoneFooterBelowThePlanCard = P PlanDetailsSectionTest › Item Details says a far-away stop's times are its own, and when the plan starts for the phone
## Cycle3ListUX
justStartedListCanBeOpenedBeforeItIsSaved = N SwiftData: an unsaved insert isn't visible to a fetch, so Home had to find it in its context; Android writes the list to Room before it can be opened (ListRepository.createList returns the stored list)
## Round2Shopping
expiredRowIsKeptUntilARefetchSucceeds = P NutritionRepositoryTest › offline, an expired row is better than none
## TripViewModel
aDraggedPlansPayloadIsNotAPlanName = P TripViewModelRoomTest › the add bar parses a timed plan into the day
## WeatherView
theTimeZoneCreditNamesOpenStreetMapAndItsLicence = P CreditsTest › testSettingsHasTemperatureAndTheTimeZoneCredit
"""
MANUAL += MANUAL_AP2

# AP3: ports under another name and cases not applicable (the remaining iOS tests). Appended to MANUAL below.
MANUAL_AP3 = """
## AccountLifecycle
aRefusedRefreshTokenSignsOut = P AuthClientTest › a revoked refresh token signs out
## AppGroupInbox
widgetSnapshotRoundTripsAndOtherScopeReadsEmpty = N appgroup
## BillRuntime
aPaymentReadMidBurstIsWhatItsRowsSay = G money | held back, left to the parity batch with the other two burst cases (shared bills burst coalescing): not ported until that is fixed
## Cycle1SyncEngine
duplicatesCollapseAndForceFullPullForAnHour = N iOS SharedCopyDeduplicator repairs duplicate copies of one shared list that CloudKit mirroring brought from two devices; Room keeps one row per (scope, id), so two copies of a list cannot exist (the same reason as duplicateListsMergeIntoTheEarliestWithItemsReparentedAndDeduped)
## Round2Companion
watchToggleMessagesAreReadWithTheirOrder = P WatchMessagesTest › a tick is written with iOS's keys and read back
otherScopeToggleRejectedWithItsID = P WatchCompanionTest › a tick for another account is refused in iOS's words, and nothing is applied
duplicateOperationAcknowledgedNotReapplied = P WatchCompanionTest › redelivered watch toggle is reported and never queued twice
## SharedListSharing
shareUploadsRowsAndMintsInvite = P SharedListSyncEngineSharingTest › sharing uploads the list, the owner membership and every item, then hands back an invite
## TripTreeEngine
activityEventPrependsAndCapsAtFifty = P SharedListSyncEngineRealtimeTest › the activity feed reads newest first, keeps fifty, and skips actions it doesn't know
shareDeleteForAnotherListIsIgnored = P SharedListSyncEngineRealtimeTest › member changes refresh the list, and removing us archives a read-only copy
ownRootEchoIsSuppressed = P SharedListSyncEngineRealtimeTest › a remote list change merges, our own echo is ignored, and a deleted list revokes this copy
## ViewsRuntime
theLinkSetIsTheItemsLinks = N iOS keys a SwiftUI .task(id:) by this set (ListDetailView.links(of:)); Android collects the distinct set of links inside the list view model's flow (ListDetailViewModel) and primes the disk cache with it, a call with nothing to observe unless the cache is injected, which the view model's constructor does not allow
"""
MANUAL += MANUAL_AP3

# AP4: ports under another name, cases not applicable, and the parity defects held back (wave 3's iOS tests: TB3, TB6, B7, B8,
# IOS-T31, IOS-T36). Appended to MANUAL below. Cycle1Realtime.presenceDiffAddsAndRemoves, which AP3 held, is ported under its
# name (RealtimeFramePortTest): it sends no join and leave under one key, so it holds before and after the 1.40 fix.
MANUAL_AP4 = """
## AccountLifecycle
pendingDeletionSurvivesRelaunchAndResumes = P AccountDeletionTest › a failed deletion blocks the account and retries the identical request after a restart
deletionClearsOnlyThatAccountsData = P AccountTransitionTest › a deleted account's shared copies and bookkeeping leave this device
adoptAssignsOnlyUnassignedPersonal = P AdoptUnassignedPersonalListsTest › unassigned personal lists become the account's
aLegacyStoredSessionKeepsOnlyItsOwnPendingDeletion = N iOS's legacy Keychain layout, the session and its deletion proof in two items (supabaseSession, pendingAccountDeletionV1): Android kept the proof in the session's own record from its first build (PersistedAuthState); a proof stored for another account is never sent is AccountDeletionTest's
recoveryCopiesItemsSkipsJournalDeletions = N iOS AccountDataMigration.recoverLegacyCopies recovers shared copies saved before iOS scoped them to an account: Android keyed every shared copy by its account from its first build, so none can exist (PLAN §6.3, Settings ▸ Account's offline recovery)
## AppGroupInbox
deactivateRejectsWrites = N appgroup
removeAccountDataDropsOnlyThatScope = N appgroup
## CacheEviction
weatherWritesAreProtectedAndLinkPreviewWritesAreNot = N iOS file protection class on the weather and travel caches (read from the Swift sources): Android app storage is private and encrypted by the system; that the writes are atomic is writtenFilesAreAtomicAndLeaveNoTemporaries's
## Cycle1ShoppingReceipt
aPortraitPhotoKeepsItsRightWayUp = P ReceiptImagesTest › a picked photo is turned upright as its EXIF says
## PlaceResolver
aBlankNamedItemIsTitledByTheQueryAndAZonelessOneHasNoZoneID = N iOS MKMapItem naming (a blank name, MapKit's "Unknown Location"): Android's place comes from the places function's answer, whose suggestions always carry a title and whose places carry their own name (PlacesReply)
## SharedItemDelete
unmatchedDeleteChecksLivenessThenDrops = P SharedListSyncEngineOutboundTest › a delete that changed nothing is done without a live row, and kept with one
viewerDeleteSendsNoTombstone = P SharedListSyncEngineOutboundTest › a viewer's deletes and edits are never sent
anOrphanedItemsDeleteGoesForItsListAndDropsItsUnsentEdit = P SharedListSyncEngineOutboundTest › deleting an item drops its unsent edit, so only the tombstone is replayed
aDeleteWaitsForTheItemsInsert = P SharedListSyncEngineOutboundTest › a delete waits for the item's insert to finish
aDeleteSeenOnlyBySaveIsQueuedAndSentOnce = N iOS SwiftData save observer (a delete another screen saved without the hook): Android's repositories call itemWillBeDeleted for every single-item delete, so there is no save to read one from (as mixedEntityInsertsAndUpdatesRouteItemsAndListsWithoutForcedCasts)
keepsItsOrderWithASetsLookups = N iOS QueuedItemIDs (IOS-E05), a set index over the upsert queue that also keeps an older iOS store's duplicates: Android keeps the queue as a list it never writes a duplicate to (enqueueUpsert), so there is no such type; the queue's order across a relaunch is queuesKeepTheirOrderAndFormatAcrossARelaunch's
"""
MANUAL += MANUAL_AP4
# AP5: ports under another name and cases not applicable (iOS TB9's suites and SharedItemDeleteTests' lease cases).
# Their reasons are added to NA here, so the shared table above is untouched. Appended to MANUAL below.
NA.update(
    {
        "activityrequest": "iOS ActivityKit's `Activity.request` can refuse a start (from the background, past the system's limit), and the service then has no activity id to update or end. Android posts its two notices under fixed notification ids with `NotificationManager.notify`, which returns nothing: there is no request to fail and no id to lose. Its one refusal (the permission gone between the check and the post) is caught in AndroidShoppingNotices.show, and every later show checks isEnabled first (ShoppingNotificationsTest 'without permission, or with its channel turned off, nothing shows').",
        "speechauth": "iOS asks for Speech Recognition (`SFSpeechRecognizer.requestAuthorization`) before the microphone. Android's SpeechRecognizer has no permission of its own, only RECORD_AUDIO (MicrophoneAccess.kt), so there is no speech prompt or status to refuse; the microphone's cases are VoicePermissionPortTest's and VoiceScreenTest's.",
        "photoscan": "iOS ReceiptPhotoDetector scans the photo library for receipts (Settings ▸ Features ▸ Find Receipts in Photos). iPhone only by owner decision (PLAN §6.3, 2026-11-06): Android has no library scan, setting or photo permission (READ_MEDIA_IMAGES, PLAY_DATA_SAFETY §8.2); receipts come from the camera, the system photo picker (no permission) or Files.",
    },
)
MANUAL_AP5 = """
## LiveActivityPresentation
doneShoppingShowsTheSummaryThenDismissesAfterFiveSeconds = P ShoppingActivityServiceTest › done leaves the last count on show for a few seconds, and nothing updates it after
aFailedRequestLeavesNoActivityToUpdate = N activityrequest
## PermissionDenied
refusingTheMicrophonePromptNeverStarts = P VoiceScreenTest › the first tap asks for the microphone, and refused it's iOS's alert with Open Settings and Cancel
deniedMicrophoneNeverStarts = P VoiceScreenTest › the first tap asks for the microphone, and refused it's iOS's alert with Open Settings and Cancel
deniedOrRestrictedSpeechRecognitionNeverStartsOrAsksTheMicrophone = N speechauth
refusingTheSpeechPromptStopsBeforeTheMicrophoneIsAsked = N speechauth
deniedPhotosNeverScans = N photoscan
refusingThePhotosPromptNeverScans = N photoscan
grantedOrLimitedPhotosScanOnce = N photoscan
detectionTurnedOffNeverAsksOrScans = N photoscan
## ListAlerts
aReportWaitsWhileTheListsEditsAreStillUploading = P ListAlertsTest › a report waits while the list's own edits are still uploading
aTooSoonReplyRetriesAfterTheServersWait = P ListAlertsTest › too soon retries after the server's wait, faults keep the batch, refusals drop it
offlineKeepsTheBatchAndARefusalDropsIt = P ListAlertsTest › too soon retries after the server's wait, faults keep the batch, refusals drop it
forgettingTheDeviceReportsWhatWaitsThenUnregistersItsToken = P ListAlertsTest › forgetting the device reports what's waiting, then unregisters the token
"""
MANUAL += MANUAL_AP5

# GDPR P-01 (docs/gdpr/PUSH_E2E.md): end-to-end sealed push alerts. Android opens the envelope in ClearlistMessagingService.
MANUAL += """
## ListAlerts
aSessionEndedWithoutAnUnregisterAlsoDropsTheKeys = N iOS keeps a forced sign-out's token to re-key it (`sessionEnded`) and drops the keys there too; Android has no forced-sign-out note: its only sign-out path is `forgetDevice`, which drops them (ListAlertsTest, every registration carries the key and a new token makes a new one) and account deletion drops them in `removeDeletedAccountData`
## PushE2E
aFailureOrAPlaintextAlertLeavesTheContentToTheCaller = N iOS's Notification Service Extension hands back the unchanged `UNNotificationContent`; Android has no extension, its service posts the generic alert itself (SealedPushTest, an envelope that won't open still opens the inbox or the app)
aMissingFunctionAnswerIsRecognised = P SupabaseRpcTest › a registration carries the push key, and a server without the key function is asked again without it
aTapRoutesFromTheEnvelopeWhenTheExtensionDidNotRun = N iOS can skip its extension, so a tapped alert still holds the envelope and the app opens it; Android never shows a sealed alert unopened: `onMessageReceived` opens it and posts it with its own tap intent (SealedPushTest, PushFlowTest)
theExtensionsContentCarriesTheTitleBodyThreadAndRoutingIds = P SealedPushTest › an opened bill alert names its bill
"""

# FL2P: iOS's agenda pin (AgendaPin.offset, IOS_RECOMMENDED_CHANGES 1.47) has no Android twin to test.
NA["stickyheader"] = (
    "iOS's stop agenda is a plain stack, so `AgendaPin.offset` works out by hand where a section's header is drawn: in place below the top, "
    "at the top once scrolled past, pushed off by the next section, still without a scroll view or section. Android's StopAgendaScreen is a "
    "LazyColumn whose ideas and day headers are Compose `stickyHeader`s: the lazy list pins the header at the top and the next sticky header "
    "pushes it off natively, so there is no offset maths of ours to test."
)
MANUAL += """
## AgendaPin
* = N stickyheader
"""

# PAR2: the parity batch for the defects AP4 held back. Each is ported under its iOS name with the fix that makes it pass, so
# it needs no line here and its G line is gone:
#   ReminderSchedule.weeklyAcrossFallBackInLondon, weeklyAcrossBothClockChangesInNewYork and monthlyAcrossClockChanges
#   (ReminderSchedulePortTest; a repeated wall time is matched at its first only, as iOS's repeatedTimePolicy .first).
#   SharedItemDelete.aSupersededLeaseStopsEveryEntryPointBeforeItsFirstRequest (SharedItemDeletePortTest; withLease keeps the
#   enclosing operation's lease, as iOS's leased/validatedLease).
#   PlaceResolver.theSearchIsCentredOnTheStopsPlaceWithin50Km, resolveReturnsWhatTheSearchFindsAndPassesTheNearPlace and
#   resolveGivesUpAtTheTimeout (TripViewModelRoomTest; the add bar's lookup sends the stop's place as near, gives up at 5 s).


# GDPR sweep tidy: the cases the sweep's tests left as gaps, each ported under another name, not applicable, or kept as a gap with its
# reason. Reasons are added to NA here, so the shared table above is untouched.
NA.update(
    {
        "safari": "iOS Safari Web Extension handler (SafariWebExtensionHandler, the page the extension sends and its one-line reply): Android has no browser extension; a page reaches the inbox through the share target (InboxShareCaptureTest, InboxShareViewModelTest).",
        "intents": "iOS App Intent `Save to ClearList` (Shortcuts, Siri, the Action button) and its `ios_shortcut` channel: Android has no such intent; its one capture from outside the app is the share target on the `android_share` channel (InboxShareCaptureTest, InboxShareViewModelTest, ShareInboxFlowTest).",
        "inboxhold": "iOS share extension's memory and time limits (InboxReadPolicy, the hold flag): the extension may not have room to run Vision, so it holds the file and the app attaches the text later. Android's share activity runs inside the app, reads within its time budget, and a read with no room or no result saves the file without text (InboxSidecarTest, with too little time left a capture saves the file and reads no text).",
        "pdftextlayer": "iOS PDFKit's own text layer (PDFDocument.string) read before any OCR: Android's PdfRenderer has no text layer before Android 15, so every PDF is rendered and read page by page (InboxSidecarTest, a scanned PDF is read only to its first five pages).",
        "forcedsignout": "iOS's forced sign-out note (`sessionEnded`, `tokenLeftBehind`, `resolveLeftBehindToken`): a forced sign-out leaves the token noted so the next sign-in re-keys it. Android has no forced-sign-out note: its only sign-out path is `forgetDevice`, which drops the token and keys (ListAlertsTest, forgetting the device reports what's waiting, then unregisters the token), and account deletion drops them in `removeDeletedAccountData`.",
        "bgrefresh": "iOS BGAppRefresh interval for the inbox (15 minutes while a file is held, 4 hours otherwise): Android has no held file and pulls through WorkManager and its push (InboxNotifyRouteTest).",
    },
)
MANUAL += """
## AIScanNotice
forgettingTheChoiceBringsTheNoticeBack = P AiScanNoticeTest › forgetting the choice brings the notice back, for that account only
wordingNamesWhatIsSentAndPromisesNoRemoval = P AiScanNoticeSourcesTest › the notice says what it must, and both apps mark it for the owner
## BookingImport
pdfWithATextLayerGoesAsTextNeverAsBytes = P BookingImporterTest › a pdf with usable text goes as booking text and one without goes as a painted page 1, never as bytes
pdfWithNoUsableTextGoesAsAPhotoOfPageOne = P BookingImporterTest › a pdf with usable text goes as booking text and one without goes as a painted page 1, never as bytes
textLayerThresholds = P BookingImporterTest › the text-layer threshold needs enough characters that are mostly letters and digits
## InboxExport
deleteStopsUploadsInFlightBeforeItCallsTheServer = P InboxExportTest › delete stops uploads in flight before it calls the server
## InboxStore
forgettingAnAccountStopsItsUploadsInFlight = P InboxStoreTest › forgetting an account stops its uploads in flight
## InboxUploader
cancelAllStopsOnlyThatAccountsSendsAndRemovesTheirBodyFiles = P InboxUploaderTest › cancel all stops only that accounts sends and removes their body files
## InboxOCR
aCaptureRefusedWhileAnotherRunsRemovesItsCopiesAtOnce = G other | Android has no in-app capture (Add: Files, Photos, Scan; the `android_app` channel is unbuilt), so no busy gate or temporary copies to test
theCaptureStaysBusyWhileThePickersFilesAreCopied = G other | Android has no in-app capture (the `android_app` channel is unbuilt)
theLaunchSweepRemovesLeftoverCapturesAndOnlyThose = G other | Android has no in-app capture (the `android_app` channel is unbuilt), so no leftover temporary copies
appCaptureEnqueuesWithTheReadersTextAndFallsBackWithoutIt = G other | Android has no in-app capture (the `android_app` channel is unbuilt)
guestModeSavesNothingFromTheInAppCapture = G other | Android has no in-app capture (the `android_app` channel is unbuilt)
smartFilingOffSavesNothing = G other | Android has no in-app capture (the `android_app` channel is unbuilt); the share target's own gate is InboxShareViewModelTest's
aFileOverTheLimitIsTurnedAwayBeforeItIsRead = G other | Android's share capture caps a file while it streams it in (InboxShareCaptureTest, a file over the limit is too large) but no test shows the text reader is never asked about it
aScannedPDFWithNoTextLayerIsReadWithVision = G other | Android reads a scanned PDF with ML Kit (MlKitInboxSidecarReader) and no test runs it: it needs a device
recognisesTextInARenderedImage = G other | Android reads an image with ML Kit (MlKitInboxSidecarReader) and no test runs it: it needs a device
aHeldFileIsNotSentUntilTheAppAttachesItsText = N inboxhold
aPhotoIsReadWhenThereIsRoomAndHeldOtherwise = N inboxhold
headroomDecidesWhetherToRead = N inboxhold
theTimeBudgetAndAnEmptyReadingHold = N inboxhold
planRoutesPDFsAndImages = N inboxhold
aTextLayerStillWinsOverTheScanFallbackAndACancelledReadGivesNothing = N pdftextlayer
extractsTextFromAGeneratedPDF = N pdftextlayer
aPDFWithATextLayerGetsASidecarFromThePlanAndTheEnvelopeCarriesIt = P InboxSidecarTest › a PDF and a photo from the share path both reach the envelope with the device's text (DV-03)
nonImageOrPDFHasNoSidecarAndGarbageFailsQuietly = P InboxSidecarTest › non image or PDF has no sidecar
theRefreshComesSoonWhileAFileWaits = N bgrefresh
cameraRequestIsConsumedOnce = N intents
## ListAlerts
aForcedSignOutLeavesTheTokenNotedAndTheNextSignInRekeysIt = N forcedsignout
aFailedRegistrationKeepsTheNoteForTheNextLaunch = N forcedsignout
aSettingsSignOutThatUnregisteredTheTokenLeavesNothingBehind = N forcedsignout
## SafariHandler
* = N safari
## SaveToClearListIntent
* = N intents
"""

# GDPR DV-02 (docs/gdpr/IMAGE_REDACTION.md §4): on-device photo redaction. iOS's PhotoRedactionTests and Android's
# PhotoRedactionTest (:core:features-logic, the same server vectors), PhotoRedactorTest (:feature:receipts, real pixels),
# ReceiptScanningTest, BillScannerTest, BookingImporterTest (:core:data, the fail-closed flow in each scan) and SupabaseRpcTest.
MANUAL += """
## PhotoRedaction
constantsEqualTheVectorsRender = P PhotoRedactionTest › the drawing constants are the server's RENDER
slicingGivesTheCoveredTextAndPlansAreUsable = P PhotoRedactionTest › the vectors are all here, and every plan is usable and slices to what it covers
oneFragmentPerLineMapsEachRunToItsCharacters = P PhotoRedactionTest › the layout reproduces each vector's lines, and a run maps to its own characters' box
aRunAcrossTwoFragmentsHasABoxInEachAndNeverTheGap = P PhotoRedactionTest › a run across two columns is a box in each fragment and the gap between is never painted
layoutJoinsColumnsOnOneRowWithTheLowestConfidence = P ReceiptScanningTest › a line keeps the lowest confidence of its parts, and parts with no position come last
layoutTakesOutTheTilt = P ReceiptScanningTest › a tilted photo's lines are found once the tilt is taken out
paddingIsFifteenPercentOfHeightAtLeastTwoPixels = P PhotoRedactionTest › padding is 15 percent of the height, at least 2 px, on every side
labelSizeAndItsLimits = P PhotoRedactionTest › a label is 0_6 of the padded height, shrunk to fit, and none below 9 px
shapesLabelOnlyWhereAskedAndDropBracketsWhenTheFontCant = P PhotoRedactionTest › without the brackets the label is drawn without them, with them it is exact
aBoxThatIsTheWholeRowIsRefusedForPartOfIt = P PhotoRedactionTest › a box that can't be found at word level is not painted by falling back to the line
aPlanWithNoRunsStillSendsThePhoto = P PhotoRedactionTest › a plan with no runs still sends the photo, barcodes painted
aFailedOrUnusablePlanSendsNothing = P PhotoRedactionTest › no text, a failed plan, an unusable plan or a failed paint never reach the send
aBoxNotFoundOrAFailedPaintSendsNothing = P PhotoRedactionTest › any run without a box stops the whole painting plan
aStaleScanPlansAgainOnceAndRepaints = P PhotoRedactionTest › a stale redaction plans again once with the same lines and paints again, and a second is a plan failure
aSecondStaleIsAPlanFailure = P PhotoRedactionTest › a stale redaction plans again once with the same lines and paints again, and a second is a plan failure
otherScanErrorsPassThroughUntouched = P PhotoRedactionTest › other scan errors pass through and a cancelled scan stays cancelled
the409BodyIsStaleOnlyWithItsCode = P SupabaseRpcTest › the redaction plan is asked for the lines and read, and a scan carries the text and digest (DV-02)
theScanBodiesCarryTheRedactionOnlyWhenPainted = P BookingScanTest › a redacted photo carries its OCR text and digest, and nothing else does
theBoxIsBlackAndNothingOutsideItChanges = P PhotoRedactorTest › a shape is filled black inside and the photo is unchanged outside
"""


# --- parsing ----------------------------------------------------------------------------------------------------------

# GE-01 (docs/groups/DESIGN.md 5.2): a group's own row pulls the group on this account's echo too.
MANUAL += """
## GroupsClientRegression
theGroupsOwnRowPullsTheGroupEvenOnOurOwnEcho = P GroupRealtimeTest › the group's own row pulls the group even when this account wrote it
"""

# Widgets Phase 2 part A (docs/widgets/DESIGN.md "Build notes (WA-2a)"): the iOS suites of WI-1 and WI-2a.
MANUAL += """
## CompanionRules
theIntentOffersATapOnlyWhenTheSnapshotSaysSo = P WidgetTest › a row offers a tap only where its tick says a tap does something

## DeepLinkRoute
everyRouteParses = P DeepLinkTest › every widget route parses
idsComeBackLowercaseAndAnyParameterOrderWorks = P DeepLinkTest › widget ids come back lowercase and any parameter order works
aLinkWithoutItsParameterOrWithAnIdThatIsNotAUUIDIsNotARoute = P DeepLinkTest › a widget link without its parameter or with an id that is not a UUID is no route
otherSchemesAndHostsAreLeftToTheirOwnHandlers = P DeepLinkTest › other hosts and schemes are left to their own handlers
aRouteBuildsTheURLTheWidgetsLinkTo = P WidgetContentTest › the medium widget shows the assignee only, and the plus where the person can add
aRequestIsHandedToTheListThatOpensAndConsumedOnce = P ListDetailOpenActionsViewModelTest › a request for this list is delivered once and cleared
eachActionRoundTripsAndAnUnknownOneIsDropped = P AppLinksTest › a request is for its own list only, and an unknown action is nothing
aHandOffWithNoRequestAttachesNothing = N Android binds the request to its list when the link is handled (clearlist.openListAction is "<list>|<action>"), so there is no hand-off step to skip
clearingEndsAWaitingRequest = P HomeViewModelTest › a widget link's request for a list that never opens is dropped with it
theControlsKeysAreTheOnesTheDesignNames = N the keys are iOS UserDefaults routes for Controls; Android's are AppSetting keys, listed in AppSettings and cleared in forgetOpenRequests
aPlanWithAPlaceOpensAppleMapsWalking = P WidgetLinksRoomTest › a plan with a place goes to the maps app
aPlanWithoutAPlaceOpensTheTripsDay = P WidgetLinksRoomTest › a plan without a place opens the trip's day
anUnknownPlanOpensTheTripAndAnUnknownTripOpensHome = P WidgetLinksRoomTest › an unknown plan opens the trip, an unknown or archived trip opens Home
aPlanOfAnotherTripDoesNotLeakItsPlace = P WidgetLinksRoomTest › a plan of another trip does not leak its place
anArchivedTripOpensHome = P WidgetLinksRoomTest › an unknown plan opens the trip, an unknown or archived trip opens Home
aGroupRequestOpensOnlyAVisibleGroup = P AppLinksTest › a group opens only when the account can read it

## WidgetModels
everySharedVectorHolds = P WidgetVectorsTest › every case of WidgetVectors json gives the same answer as iOS
theKindsAreDistinctAndTheSnapshotFeedsFour = N iOS WidgetKit kind strings; Android's widgets are Glance classes with their own receivers

## WidgetSnapshotV2
aListOnlyMembersSnapshotHasNeitherGroupField = P WidgetToggleTest › a list's group is named only when the account can read the group, and the groups flow says so
groupNameAndIDReachTheSnapshotAndItsEncoding = P WidgetToggleTest › a list's group is named only when the account can read the group, and the groups flow says so
onlyReadableLiveGroupsAreListed = P WidgetTest › only readable live groups are listed, with their visible lists in order
theGroupsKeyListsTheVisibleListsOfEachGroup = P WidgetTest › only readable live groups are listed, with their visible lists in order
anOlderSnapshotDecodesWithNothingOffered = P WidgetTest › a snapshot from before v2 offers nothing
v2FieldsRoundTripAndTheFlagsAreWrittenOnlyWhenTrue = N Android has no snapshot file or encoding: the widget reads the v2 fields from Room (WidgetLists)

## WidgetStyleResolver
matchAppFollowsTheMirroredStyle = P WidgetLookTest › Match App takes the app's style, and unknown is Native
anUnknownOrMissingMirrorIsNative = P WidgetLookTest › Match App takes the app's style, and unknown is Native
aFixedStyleIgnoresTheApp = P WidgetLookTest › a fixed style ignores the app's
fillsOnlyInFullColourWithTheBackground = P WidgetLookTest › Android always fills, and Ledger's and Compact's counts are monospace
accessoryFamiliesUseTheSystemFont = N Android has no accessory families (docs/widgets/DESIGN.md section 3.6); the vector cases still run in WidgetVectorsTest
styleChoicesMatchTheAppEnumsRawValues = P WidgetLookTest › a saved choice reads back, and none or an unknown one is Match App

## WidgetStyleTokens
widgetFillMatchesThePinnedTable = P ListColorsTest › widget fill and pastel pin the design's table
pastelMatchesThePinnedTable = P ListColorsTest › widget fill and pastel pin the design's table
whiteReadsOnWidgetFillAtSixToOne = P ListColorsTest › white reads on the widget fill at 6 to 1 in light mode and its secondary text 4_88 to 1 in both
pastelIsLightenedDarkEqualsSoftsDarkBase = P ListColorsTest › widget fill and pastel pin the design's table
listColorsExposeBothTokens = P ListColorsTest › widget fill and pastel pin the design's table
styleMirrorHoldsAValidStyle = N iOS App Group mirror of the app style; Android's widget reads AppSetting.APP_STYLE directly
"""

# WR-1: CompanionReviewTests (the Chores widget's approvals, W17 to W19) against Android's CompanionReviewsTest and WidgetNoticesTest.
MANUAL += """
## CompanionReview
anApprovalShowsAtOnceAndTheServerIsAskedToConfirm = P CompanionReviewsTest › an approval is sent with the app's session and clears the notices
aLaterSuccessClearsTheEarlierNotice = P CompanionReviewsTest › an approval is sent with the app's session and clears the notices
noNetworkQueuesTheReviewAndKeepsTheApproval = P CompanionReviewsTest › offline the review is queued and still shown approved
noAnswerWithinTheLimitQueuesIt = P CompanionReviewsTest › a call that takes longer than the limit is queued
aSignedOutServerRevertsAndAsksToSignIn = P CompanionReviewsTest › a 401 reverts and asks to sign in
noSessionRevertsAndAsksToSignInWithoutCalling = P CompanionReviewsTest › no session reverts the approval and asks to sign in
notAdminOnTheServerRevertsAndSaysSo = P CompanionReviewsTest › 42501 reverts and says the person can't approve there any more
anyOtherErrorRevertsWithTheGenericLine = P CompanionReviewsTest › anything else reverts with the general notice
aSnapshotWithoutAdminRightsStopsBeforeAnyCall = P CompanionReviewsTest › a person who doesn't approve on the list gets a notice and nothing is sent
anUnknownListStopsWithoutAName = P CompanionReviewsTest › a list that is gone is refused the same way
theQueueDrainsInOrderAndAcknowledgesWhatWasSent = P CompanionReviewsTest › the queue drains confirm and reject in order and acknowledges what was sent
aNetworkErrorKeepsTheRestOfTheQueue = P CompanionReviewsTest › the queue drains in order once the app is online, and a repeat is harmless
aDefiniteRefusalAcknowledgesItAndWritesANotice = P CompanionReviewsTest › a refusal while draining drops the entry and writes a notice
aSignedOutDrainChangesNothing = P CompanionReviewsTest › a signed-out drain changes nothing
aRefreshFromTheStoreKeepsAQueuedApprovalShown = P CompanionReviewsTest › the optimistic approval shows an item ticked, no longer waiting and allowed
itemIdsAreLowercaseValidUniqueAndCapped = P CompanionReviewsTest › item ids are lowercase valid unique and capped
noticesExpireAndTheNewestWins = P WidgetNoticesTest › the newest live notice is the one shown
failuresAreSortedTheWayW18SaysTheyAre = P CompanionReviewsTest › failures are sorted the way W18 says they are
theExtensionQueuesShowsAndNeverCallsTheServer = N iOS-only: an App Intents extension has no session, so it queues for the app to send; Android's Approve button is a Glance action callback that runs in the app's own process with the app's session (ApproveTicksAction), so there is no sessionless queue-only path; the queue it shares with the app is covered by the offline and drain cases above
theExtensionQueuesNothingForAListThePersonDoesNotRun = N iOS-only extension queue (see theExtensionQueuesShowsAndNeverCallsTheServer); the admin check Android makes before anything is queued or sent is aSnapshotWithoutAdminRightsStopsBeforeAnyCall
"""


# WR-2: WatchPayloadV2PhoneTests (Watch context v2 and the add and review messages, W32/W33/W39) against Android's wear and data tests.
MANUAL += """
## WatchPayloadV2Phone
theContextCarriesV2AndKeepsTheOldKeys = P WatchPayloadV2Test › the context carries v2 and keeps the old keys
keysWithNothingToSayAreLeftOut = P WatchPayloadV2Test › keys with nothing to say are left out
atMostFourPlansThatHaveNotStartedGoSoonestFirst = P WatchCompanionV2Test › at most four plans that have not started go soonest first
theNowNextDataComesOffTheListsBudget = P WatchPayloadV2Test › nowNext is encoded first, so the lists' budget shrinks by its size
complicationTransfersAreRationed = N iOS-only: WatchConnectivity gives transferCurrentComplicationUserInfo a daily budget, so the phone rations it (20 minutes apart, more than 5 left). Wear OS has no such transfer or budget: the phone's one Data Layer put reaches the watch app, which asks its complications to refresh itself (ComplicationDataSourceUpdateRequester) when the lists change
anAddMessageIsRead = P WatchCompanionV2Test › an add message is read
aReviewMessageNeedsAKnownActionAndRealIDs = P WatchCompanionV2Test › a review message needs a known action and real IDs
aReviewIsAnsweredByItsOutcome = P WatchCompanionV2Test › a review is sent by the phone, queued counts as taken and a refusal carries its notice
anAddToAClosedListIsRejectedWithTheRule = P WatchCompanionV2Test › an add to a closed list is rejected with the rule
"""

# WR-3: JoinCodeTests, ListAlertsProgressTests, LiveActivityRemoteStateTests and ShoppingActivityPushTests (docs/widgets/DESIGN.md
# W27 to W30, §6.5, §8.6) against Android's JoinCodeTest, ListAlertsTest, ShoppingActivityServiceTest and the notice tests.
MANUAL += """
## JoinCode
theButtonIsHiddenWhileTheAppSwitchIsOff = P ShareListViewModelTest › with the app's switch off Code for a Watch is not offered and asks nothing
## ListAlertsProgress
aBurstOfEditsSendsOneProgressReportWithNoItemIDs = P ListAlertsTest › a burst of edits reports counts once, three seconds after the last, with no item ids
eachListHasItsOwnReport = P ListAlertsTest › each list has its own progress wait
aReportIsNeverPersistedAndLeavesNothingWaiting = P ListAlertsTest › progress is not saved for a relaunch
aTooSoonReplyIsRetriedOnceAfterTheServersWaitCappedAtTen = P ListAlertsTest › too soon retries once after the server's wait at most ten seconds, and nothing else is retried
everyOtherReplyAndAnyNetworkErrorIsDropped = P ListAlertsTest › any other reply or a network error is dropped
## ShoppingActivityPush
aSharedListsActivityAsksForAPushTokenAndRegistersEachOne = P ListAlertsTest › the live registration sends the FCM token and the shared lists, once the device has a token
atMostTwentyListsAreRegistered = P ListAlertsTest › a registration holds at most twenty lists and its failures are ignored
endingTheActivityEndsTheRegistration = P ShoppingActivityServiceTest › a trip on a shared list registers it, and Done, closing or a trip with none ends it
endAllAndTheSystemEndingItAlsoEndTheRegistration = P ShoppingActivityServiceTest › a trip on a shared list registers it, and Done, closing or a trip with none ends it
personalListsSignedOutAndDevicesWithoutATokenKeepPushTypeNil = P ShoppingActivityServiceTest › personal lists, signed out and devices without a token register nothing
aStyleChangeUpdatesEachRunningShoppingActivityButNotAReceiptScan = P ShoppingActivityServiceTest › a style change updates the running shopping notice but not a receipt scan
## LiveActivityRemoteState
aRemoteStateDecodesFromJustTheTwoCounts = P ShoppingActivityServiceTest › a live push's counts update the notice on show for those lists, with the names it already has
aSoloRemoteStateDrawsTheFirstThreeUntickedRowsFromTheDevicesSnapshot = P ShoppingActivityServiceTest › after a live push the pulled list moves the notice's next item on
otherStatesAreLeftAsTheyAre = P ShoppingActivityServiceTest › a live push for other lists, with no trip on show, or after Done changes nothing
canTickReadsAsTrueWhenAnOlderStateHasNone = P ShoppingNoticeTest › can tick reads as true when an older state has none
theLeftCountAndItsWords = P ShoppingNotificationsTest › on Android 16 it's a Live Update, ongoing and asking to be promoted, a bar in the list's colour and the count in its chip
aPlanWithAPlaceCarriesADirectionsLinkAndOneWithoutDoesNot = P NowNextEntriesTest › a plan with a place with coordinates has a directions link
olderSnapshotsAndStatesWithoutALinkStillDecode = N iOS Codable decoding of a stored snapshot or activity state; Android's NowNextEntry is built in process with directionsLink defaulting to null and nothing stored is decoded
theIslandAccentFollowsW31 = N iOS Dynamic Island accent lifted to 3:1 on black; an Android notice is drawn by the system on its own surface in the list's style colour (NoticeColors)
"""


def tokens(name):
    name = re.sub(r"([a-z0-9])([A-Z])", r"\1 \2", name)
    return [t for t in re.split(r"[^A-Za-z0-9]+", name.lower()) if t]


STOP = {"a", "an", "the", "and", "is", "are", "of", "to", "in", "on", "for", "s", "its", "it"}


def key(name):
    return "".join(tokens(name))


def loose(name):
    out = []
    for t in tokens(name):
        if t in STOP:
            continue
        if len(t) > 3 and t.endswith("s"):
            t = t[:-1]
        out.append(t)
    return "".join(out)


def read(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def swift_cases():
    """(file stem without Tests, case name) for every @Test in ios/ClearlistTests."""
    pattern = re.compile(
        r"@Test\b(?:\((?:[^()]|\([^()]*\))*\))?[^\n]*?(?:\n\s*@[^\n]*)*?\s*(?:@\w+\s+)*(?:private\s+)?func\s+(\w+)",
    )
    cases = []
    for path in sorted(glob.glob(os.path.join(ROOT, "ios", "ClearlistTests", "*.swift"))):
        stem = os.path.basename(path)[: -len(".swift")]
        stem = stem[:-5] if stem.endswith("Tests") else stem
        seen = set()
        for match in pattern.finditer(read(path)):
            if match.group(1) not in seen:
                seen.add(match.group(1))
                cases.append((stem, match.group(1)))
    return cases


def kotlin_tests():
    """(class, test name) for every test method outside src/main."""
    pattern = re.compile(
        r"@(?:Test|ParameterizedTest)\b(?:\([^)]*\))?(?:\s*@[\w.]+(?:\([^)]*\))?)*\s*"
        r"(?:(?:private|internal|public|override|suspend)\s+)*fun\s+(?:`([^`]+)`|(\w+))\s*\(",
    )
    tests = set()
    for path in glob.glob(os.path.join(ANDROID, "**", "src", "*", "**", "*.kt"), recursive=True):
        rel = os.path.relpath(path, ANDROID)
        if "/build/" in rel or "/src/main/" in rel:
            continue
        cls = os.path.basename(path)[:-3]
        for match in pattern.finditer(read(path)):
            tests.add((cls, match.group(1) or match.group(2)))
    return sorted(tests)


def parse_manual():
    entries, defaults, suite = {}, {}, None
    for line in MANUAL.splitlines():
        line = line.strip()
        if not line or (line.startswith("#") and not line.startswith("## ")):
            continue
        if line.startswith("## "):
            suite = line[3:].strip()
            continue
        name, _, rest = line.partition(" = ")
        name, rest = name.strip(), rest.strip()
        if name == "*":
            defaults[suite] = rest
        else:
            if (suite, name) in entries and entries[(suite, name)] != rest:
                raise SystemExit(f"MANUAL lists {suite}.{name} twice with different entries")
            entries[(suite, name)] = rest
    return entries, defaults


def main():
    check = "--check" in sys.argv
    cases = swift_cases()
    by_key, by_loose, by_class = {}, {}, {}
    for cls, name in kotlin_tests():
        by_key.setdefault(key(name), []).append((cls, name))
        by_loose.setdefault(loose(name), []).append((cls, name))
        by_class.setdefault(cls, []).append(name)
    entries, defaults = parse_manual()
    errors = []

    suites = {}
    for stem, name in cases:
        suites.setdefault(stem, []).append(name)
    for suite, name in entries:
        if name not in suites.get(suite, []):
            errors.append(f"MANUAL: no iOS case {suite}.{name}")
    for suite in defaults:
        if suite not in suites:
            errors.append(f"MANUAL: no iOS suite {suite}")

    def resolve(ref):
        cls, _, words = ref.partition(" › ")
        names = by_class.get(cls.strip())
        if names is None:
            return None, f"no Kotlin test class {cls}"
        hits = [n for n in sorted(set(names)) if words.strip().lower() == n.lower()]
        hits = hits or [n for n in sorted(set(names)) if words.strip().lower() in n.lower()]
        if len(hits) != 1:
            return None, f"{cls} › {words}: {len(hits)} tests match"
        return f"{cls.strip()} › {hits[0]}", None

    def pick(candidates, stem):
        same = [c for c in candidates if c[0].startswith(stem)]
        return sorted(same or candidates)[0], bool(same)

    rows, gaps = {}, []
    counts = {"name": 0, "words": 0, "manual": 0, "na": 0, "gap": 0}
    state = {}
    for stem, name in cases:
        rule = entries.get((stem, name))
        if rule is None and stem in defaults:
            rule = defaults[stem]
        spec = SPEC9.get(name)
        if key(name) in by_key:
            (cls, kname), same = pick(by_key[key(name)], stem)
            status, how, detail = "ported", "same name" if same else "same name, other class", f"{cls} › {kname}"
            counts["name"] += 1
        elif loose(name) in by_loose:
            (cls, kname), _ = pick(by_loose[loose(name)], stem)
            status, how, detail = "ported", "normalised name", f"{cls} › {kname}"
            counts["words"] += 1
        elif rule and rule.startswith("P "):
            ref, problem = resolve(rule[2:])
            if problem:
                errors.append(f"MANUAL {stem}.{name}: {problem}")
                ref = rule[2:]
            status, how, detail = "ported", "renamed (manual)", ref
            counts["manual"] += 1
        elif rule and rule.startswith("N "):
            reason = rule[2:].strip()
            status, how, detail = "n/a", "not applicable", NA.get(reason, reason)
            counts["na"] += 1
        elif spec and spec.startswith("port:"):
            status, how, detail = "ported", "renamed (SYNC_SPEC §9 map)", spec[5:]
            counts["manual"] += 1
        elif spec and spec.startswith("ios:"):
            status, how, detail = "n/a", "not applicable", spec[4:]
            counts["na"] += 1
        else:
            risk, note = SUITE_RISK.get(stem, "other"), "no Android test found"
            if rule and rule.startswith("G "):
                risk, _, note = (p.strip() for p in rule[2:].partition("|"))
            if risk not in RISK_ORDER:
                errors.append(f"MANUAL {stem}.{name}: unknown risk {risk}")
            status, how, detail = "GAP", f"gap ({risk})", note
            counts["gap"] += 1
            gaps.append((risk, stem, name, note))
        state[name] = status
        rows.setdefault(stem, []).append((name, status, how, detail))

    # SYNC_SPEC section 9: every test it lists must be accounted for (ported, or n/a with a reason).
    spec_text = read(os.path.join(ANDROID, "docs", "SYNC_SPEC.md"))
    section = spec_text[spec_text.index("## 9."):]
    end = section.find("\n## ", 5)
    section = section if end < 0 else section[:end]
    names9 = []
    for line in section.splitlines():
        if line.startswith("| ") and "`" in line:
            for name in re.findall(r"`([a-zA-Z][A-Za-z0-9]+)`", line.split("|")[1]):
                if name not in names9:
                    names9.append(name)
    for name in names9:
        if state.get(name, "GAP") == "GAP":
            errors.append(f"SYNC_SPEC §9 test not accounted for: {name}")
    n9 = {"ported": sum(1 for n in names9 if state.get(n) == "ported"), "n/a": sum(1 for n in names9 if state.get(n) == "n/a")}

    total = len(cases)
    out = ["# iOS test port map", ""]
    out.append(
        "Generated by `tools/test_port_map.py`; do not edit by hand. Run `python3 android/tools/test_port_map.py` from the "
        "repository root to rewrite it (`--check` only compares). The tool reads `ios/ClearlistTests` and every Android test "
        "source outside `src/main`; it needs no Gradle and no network, and its output is sorted and the same on every run. "
        "`android.yml` fails when this file is stale.",
    )
    out.append("")
    out.append(
        f"{total} iOS cases in {len(suites)} test files: **{counts['name']} ported under the same name**, "
        f"{counts['words']} under a normalised name, {counts['manual']} under another name (MANUAL), "
        f"{counts['na']} not applicable to Android and **{counts['gap']} real gaps** (Android has the feature and no test for the case).",
    )
    out.append("")
    out.append(
        f"SYNC_SPEC §9 lists {len(names9)} of these cases: {n9['ported']} ported, {n9['n/a']} iOS-only, none unaccounted for "
        "(the tool fails if one is).",
    )
    out.append("")
    out.append(
        "How a case is matched: **same name** (case, spaces and punctuation ignored: a backticked Kotlin sentence against the "
        "camelCase Swift name), **normalised name** (also ignoring articles and plurals), **renamed (manual)** (an entry in the "
        "tool's MANUAL map; the tool checks its Kotlin test exists), **not applicable** (the reason is given; platform "
        "differences are in `PLAN.md` §6.3), **GAP** (no Android test; the risk class is in brackets). "
        "A manual rename is a judgement of the same behaviour, not a proof that the assertions are equal.",
    )
    out.append("")
    out.append("## Summary by suite")
    out.append("")
    out.append("| Suite | Cases | Same name | Normalised | Renamed | N/A | Gaps |")
    out.append("|---|---:|---:|---:|---:|---:|---:|")
    for stem in sorted(rows):
        r = rows[stem]

        def c(*hows):
            return sum(1 for x in r if x[2] in hows)

        out.append(
            f"| {stem}Tests | {len(r)} | {c('same name', 'same name, other class')} | {c('normalised name')} | "
            f"{c('renamed (manual)', 'renamed (SYNC_SPEC §9 map)')} | {c('not applicable')} | {sum(1 for x in r if x[1] == 'GAP')} |",
        )
    out.append("")
    out.append("## Real gaps, by risk")
    out.append("")
    for risk in RISK_ORDER:
        group = sorted(g for g in gaps if g[0] == risk)
        if not group:
            continue
        out.append(f"### {risk} ({len(group)})")
        out.append("")
        for _, stem, name, note in group:
            out.append(f"- `{stem}Tests` › `{name}`: {note}")
        out.append("")
    out.append("## Every case, by suite")
    out.append("")
    for stem in sorted(rows):
        out.append(f"### {stem}Tests")
        out.append("")
        out.append("| iOS case | Status | How | Android test or reason |")
        out.append("|---|---|---|---|")
        for name, status, how, detail in sorted(rows[stem], key=lambda x: (x[1] != "GAP", x[0])):
            mark = {"ported": "ported", "n/a": "n/a", "GAP": "**GAP**"}[status]
            out.append(f"| `{name}` | {mark} | {how} | {detail.replace('|', '/')} |")
        out.append("")
    text = "\n".join(out).rstrip("\n") + "\n"

    if errors:
        print("\n".join(sorted(set(errors))), file=sys.stderr)
        return 1
    print(counts, "of", total)
    if check:
        if not os.path.exists(DOC) or read(DOC) != text:
            print("docs/TEST_PORT_MAP.md is stale: run python3 android/tools/test_port_map.py", file=sys.stderr)
            return 1
        return 0
    with open(DOC, "w", encoding="utf-8") as handle:
        handle.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())

