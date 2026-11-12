#!/usr/bin/env python3
"""Writes docs/TEST_PORT_MAP.md: every test SYNC_SPEC §9 lists, and where its Kotlin port lives.

Exact-name ports are found automatically (a Kotlin test whose name is the iOS name in words).
Ports under another name, iOS-only rules and later milestones are listed in MANUAL below.
Run from the repository root; it fails if any §9 test is left unaccounted for.
"""
import glob
import re
import sys

MANUAL = {
    # Ported under a descriptive name: "Kotlin file › test name".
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
    "accountUnavailableReadsAsPlainLanguage": "exact",
    # iOS-only: the mechanism doesn't exist on Android.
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
    # Later milestones.
    "planFieldsSyncAsGroupsOnlyOnceSet": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "planGroupsMergeAsWholes": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "clearingAPlanGroupSendsExplicitNulls": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "remotePlanRowsAreBoundedSoTheyDontEcho": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "journalEntriesWithoutPlanFieldsStillDecode": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "olderServersSendNoPlanOrTreeFields": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "unknownLayoutsReadAsPlainLists": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "structureIsOwnerOnlyAndMembersTakeTheServers": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "listJournalEntriesWithoutStructureStillDecode": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "listRowsGoParentsFirstThenByColumns": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "aTreePullCreatesUpdatesRemovesAndUploads": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "aStopThatArrivedThroughICloudIsAdoptedNotUploaded": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "membersNeverUploadStops": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "newStopsAreFiledAndInheritTheTripsSharing": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "deletingAStopRemovesItsSubtreeAndQueuesOneTombstone": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "listDeletesPersistAndOlderQueuesDecode": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "stopSharingReidentifiesTheWholeTreeAndKeepsItsShape": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "revocationOfTheRootRevokesEveryStop": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "roleChangesOnTheRootReachEveryStop": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "treeChannelsBindEveryLiveList": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "treeChannelEventsRouteToTheirList": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "aRefusedStructureEditSnapsBackAndSendsTheRest": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "aRefusedStopUploadDetachesItInsteadOfRetrying": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "backupSendsStopsOfEligibleTripsParentsFirst": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "orphanedStopsShowInTheArchive": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "activatedStopsStayFiled": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "collectedAlertsSkipTrips": "later:M5 Android port (TripSyncTests.swift, holiday plan M5 design §4.11)",
    "aSubStopWaitsForAParentICloudHasntDelivered": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "aTruncatedPullDecidesNothingByAbsence": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "sharingATripKeepsListsThatLiveOnThisDevice": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "aStopICloudBringsAfterTheShareIsAdoptedWithNewIDs": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "uploadsNeverLandOnATombstone": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "aPullOlderThanAnUploadDoesntDetachIt": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "newStopsReachMembersWithTheirPlans": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "membersDropStopsTheServerNoLongerHas": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "anUploadNeverPullsAMovedOutStopBackIn": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "adoptedStopsTakeTheServersCopyAndTheTripsSharing": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
    "aRefusedBulkUploadIsRetriedRowByRow": "later:M5 Android port (TripTreeSyncScenarioTests.swift, holiday plan M5 design §4.11)",
}


def words(name: str) -> str:
    return re.sub(r"[^a-z0-9]", "", re.sub(r"([A-Z])", r" \1", name).lower())


def main() -> int:
    spec = open("docs/SYNC_SPEC.md", encoding="utf-8").read()
    section = spec[spec.index("## 9."):]
    end = section.find("\n## ", 5)
    section = section if end < 0 else section[:end]
    names = []
    for line in section.splitlines():
        if line.startswith("| ") and "`" in line:
            for name in re.findall(r"`([a-zA-Z][A-Za-z0-9]+)`", line.split("|")[1]):
                if name not in names:
                    names.append(name)
    tests = {}
    for path in glob.glob("core/*/src/test/**/*.kt", recursive=True):
        cls = path.rsplit("/", 1)[1][:-3]
        for test in re.findall(r"fun `([^`]+)`", open(path, encoding="utf-8").read()):
            tests.setdefault(re.sub(r"[^a-z0-9]", "", test.lower()), f"{cls} › {test}")
    rows, missing = [], []
    counts = {"exact": 0, "port": 0, "ios": 0, "later": 0}
    for name in names:
        found = tests.get(words(name))
        manual = MANUAL.get(name)
        # A "later:" entry gives way once the exact-name port exists.
        if found and (manual is None or manual == "exact" or manual.startswith("later:")):
            rows.append(f"| `{name}` | ✅ ported | {found} |")
            counts["exact"] += 1
        elif manual and manual.startswith("port:"):
            rows.append(f"| `{name}` | ✅ ported (other name) | {manual[5:]} |")
            counts["port"] += 1
        elif manual and manual.startswith("ios:"):
            rows.append(f"| `{name}` | ➖ iOS-only | {manual[4:]} |")
            counts["ios"] += 1
        elif manual and manual.startswith("later:"):
            rows.append(f"| `{name}` | ⏳ later | {manual[6:]} |")
            counts["later"] += 1
        else:
            missing.append(name)
    if missing:
        print("Unaccounted §9 tests:", *missing, sep="\n  ")
        return 1
    with open("docs/TEST_PORT_MAP.md", "w", encoding="utf-8") as out:
        out.write("# SYNC_SPEC §9 test port map\n\n")
        out.write("Generated by `tools/test_port_map.py`; do not edit by hand. ")
        out.write(
            f"{len(names)} tests: {counts['exact']} ported under the iOS name, {counts['port']} under another name, "
            f"{counts['ios']} iOS-only, {counts['later']} waiting for a later milestone.\n\n",
        )
        out.write("| iOS test | Status | Kotlin test or reason |\n|---|---|---|\n")
        out.write("\n".join(rows) + "\n")
    print(counts, "of", len(names))
    return 0


if __name__ == "__main__":
    sys.exit(main())
