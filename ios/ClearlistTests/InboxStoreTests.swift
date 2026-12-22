//
//  InboxStoreTests.swift
//  ClearlistTests
//
//  The Smart Inbox store and capture-key registration (S1-11) against `InboxFakeServer` (InboxApplierTests.swift):
//  the cursor loop and upsert by id, outbox reconciliation, the unresolved count, stale-version refetch,
//  re-registration after a 401 flag, revocation on sign-out, and an account change mid-poll.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
private final class StoreRig {
    let phone: InboxPhone
    let store: InboxStore
    let outbox: InboxOutbox
    let cache: URL

    init(pageSize: Int = 100) throws {
        let made = try InboxPhone()
        let box = InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("inbox-box-\(UUID().uuidString)"))
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-cache-\(UUID().uuidString)")
        phone = made
        outbox = box
        cache = directory
        store = InboxStore(api: InboxAPI(transport: made.server), scope: { made.account }, applier: made.applier,
                           outbox: { box }, cacheDirectory: directory, pageSize: pageSize, drain: { _ in }, waitForUploads: {})
    }
}

@MainActor
@Suite(.appGroupExclusive) struct InboxStoreTests {
    // S1-L7: sign-out (normal or forced) and account deletion leave nothing of the account behind.
    @Test func forgettingAnAccountClearsItsOutboxCacheAndCaptureKey() async throws {
        let phone = try InboxPhone()
        let box = InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("inbox-box-\(UUID().uuidString)"))
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-cache-\(UUID().uuidString)")
        let keychain = InboxKeychain(service: "com.mwbm.Clearlist.tests.\(UUID().uuidString)", accessGroup: nil)
        let flag = InboxCaptureKeyFlag(defaults: UserDefaults(suiteName: "inbox-flag-\(UUID().uuidString)"))
        let keys = InboxCaptureKeyManager(api: InboxAPI(transport: phone.server), keychain: keychain, flag: flag)
        let store = InboxStore(api: InboxAPI(transport: phone.server), scope: { phone.account }, applier: phone.applier,
                               outbox: { box }, cacheDirectory: directory, keys: keys, drain: { _ in }, waitForUploads: {})
        defer { keychain.delete(scope: "alice"); keychain.delete(scope: "bob"); try? FileManager.default.removeItem(at: box.directory) }
        try keychain.save(InboxCaptureKey(keyID: "k1", secret: "s"), scope: "alice")
        try keychain.save(InboxCaptureKey(keyID: "k2", secret: "s"), scope: "bob")
        flag.set(scope: "alice")
        try box.enqueueText("shared text", scope: "alice", captureID: UUID())
        try box.enqueueText("bob's text", scope: "bob", captureID: UUID())
        phone.server.addImport(status: "queued")
        await store.refresh()
        #expect(!((try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []).isEmpty)

        store.forget(scope: "alice")

        #expect(try box.items(scope: "alice").isEmpty)
        #expect(keychain.load(scope: "alice") == nil && !flag.isFlagged(scope: "alice"))
        #expect(((try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []).isEmpty)
        // Another account's data is not touched.
        #expect(try box.items(scope: "bob").count == 1)
        #expect(keychain.load(scope: "bob") != nil)
    }

    // Sign-out, "Delete Smart Inbox Data" and account deletion leave no capture place and no record of an item's old values.
    @Test(arguments: ["signOut", "deleteData", "deleteAccount"])
    func forgettingAnAccountForgetsItsCapturePlacesAndDetailJournal(_ how: String) throws {
        let rig = try StoreRig()
        let defaults = rig.phone.applier.defaults
        let action = UUID(), capture = UUID()
        for scope in ["alice", "bob"] {
            let journal = InboxDetailJournal(defaults: defaults, scope: scope)
            journal.set(.init(before: .init(ListItem(name: "Tile")), after: .init(ListItem(name: "Tile"))), for: action)
            journal.setSeen(["price": "£1"], for: action)
            CaptureLocationStore(defaults: defaults, scope: scope)
                .add(.init(captureID: capture, fix: .init(lat: 54.5, lon: -3.2, accuracy: 8, at: 0),
                           takenAt: Int(Date.now.timeIntervalSince1970), lines: ["Ms Ode"]))
        }
        switch how {
        case "signOut": rig.store.forget(scope: "alice")
        case "deleteData": rig.store.forgetCurrentAccount()
        default: AccountDataMigration.removeDeletedAccountConsent(scope: "alice", defaults: defaults)
        }
        for scope in ["alice", "bob"] {
            let gone = scope == "alice"
            let journal = InboxDetailJournal(defaults: defaults, scope: scope)
            #expect((journal.entry(for: action) == nil) == gone, "\(how)")
            #expect(journal.seen(for: action).isEmpty == gone, "\(how)")
            #expect((CaptureLocationStore(defaults: defaults, scope: scope).record(capture: capture) == nil) == gone, "\(how)")
        }
    }

    // S2-22 (P1-L3): forgetting an account, and deleting its inbox data, stop the sends of that account still in flight.
    @Test func forgettingAnAccountStopsItsUploadsInFlight() async throws {
        let phone = try InboxPhone()
        var stopped: [String] = []
        let store = InboxStore(api: InboxAPI(transport: phone.server), scope: { phone.account }, applier: phone.applier,
                               cacheDirectory: FileManager.default.temporaryDirectory.appendingPathComponent("inbox-cache-\(UUID().uuidString)"),
                               drain: { _ in }, waitForUploads: {}, cancelUploads: { stopped.append($0) })
        store.forget(scope: "alice")
        await store.stopCurrentUploads()
        for _ in 0..<50 where stopped.count < 2 { await Task.yield() }
        #expect(stopped == ["alice", "alice"])
    }

    // S2-18 (P1-M2): the smart-filing switch belongs to the device, so leaving an account turns it off; the next account
    // shares nothing to the server until its own settings or toggle turn it on. Deleting the account's inbox data (it
    // stays signed in) keeps it.
    @Test func forgettingAnAccountTurnsTheDeviceSwitchOffUnlessItStaysSignedIn() throws {
        let rig = try StoreRig()
        let defaults = UserDefaults(suiteName: AppGroup.identifier)
        let before = InboxSmartFiling.isEnabled(in: defaults)
        defer { InboxSmartFiling.setEnabled(before, in: defaults) }
        InboxSmartFiling.setEnabled(true, in: defaults)
        rig.store.forget(scope: "alice", keepSwitch: true)
        #expect(InboxSmartFiling.isEnabled(in: defaults))
        rig.store.forget(scope: "alice")
        #expect(!InboxSmartFiling.isEnabled(in: defaults))
    }

    private func link() -> InboxJSON { ["new_ids": ["item": .string(UUID().uuidString.lowercased())], "url": "https://example.com/a"] }

    @Test func theCursorLoopReadsEveryPageAndKeepsTheLastCursor() async throws {
        let rig = try StoreRig(pageSize: 2)
        for _ in 0..<5 { rig.phone.server.addImport(status: "queued") }
        await rig.store.refresh()
        let states = rig.phone.server.bodies("inbox_state")
        #expect(states.count == 3)
        #expect(states[0]["p_since"] == nil && states[0]["p_limit"] as? Int == 2)
        #expect(states[1]["p_since"] as? String != nil && states[2]["p_since"] as? String != nil)
        #expect(states[1]["p_since"] as? String != states[2]["p_since"] as? String)
        #expect(rig.store.rows.count == 5)
        // The next refresh starts from the stored cursor and finds nothing new.
        await rig.store.refresh()
        #expect(rig.phone.server.bodies("inbox_state").last?["p_since"] as? String == "5")
        #expect(rig.store.rows.count == 5)
    }

    @Test func rowsThatRepeatAreUpsertedById() async throws {
        let rig = try StoreRig()
        let importID = rig.phone.server.addImport(status: "queued")
        await rig.store.refresh()
        #expect(rig.store.rows.map(\.serverStatus) == ["queued"])
        // The worker moves it on; the next poll repeats the row with its new status.
        rig.phone.server.imports[importID]?.status = "needs_review"
        rig.phone.server.imports[importID]?.seq += 100
        await rig.store.refresh()
        #expect(rig.store.rows.count == 1 && rig.store.rows.first?.status == .needsReview)
    }

    @Test func theUnresolvedCountIsTheServersAndIncludesConsentHeld() async throws {
        let rig = try StoreRig()
        rig.phone.server.addImport(status: "needs_review")
        rig.phone.server.addImport(status: "failed")
        rig.phone.server.addImport(status: "quota_held")
        rig.phone.server.addImport(status: "consent_held")
        rig.phone.server.addImport(status: "ready")
        rig.phone.server.addImport(status: "filed")
        await rig.store.refresh()
        #expect(rig.store.unresolvedCount == 4)
        let consent = try #require(rig.store.rows.first { $0.serverStatus == "consent_held" })
        #expect(consent.status == .consentHeld && consent.isUnresolved)
        let ready = try #require(rig.store.rows.first { $0.serverStatus == "ready" })
        #expect(ready.status == .processing && !ready.isUnresolved)
    }

    @Test func outboxItemsTakeTheirImportsStatusAndAFailedItemCounts() async throws {
        let rig = try StoreRig()
        let sent = try rig.outbox.enqueueText("Hotel booking", scope: "alice", captureID: UUID())
        let importID = rig.phone.server.addImport(status: "needs_review", itemID: sent.id)
        _ = try rig.outbox.move(id: sent.id, scope: "alice", to: .received, importID: importID)
        let stuck = try rig.outbox.enqueueText("Another", scope: "alice", captureID: UUID())
        _ = try rig.outbox.move(id: stuck.id, scope: "alice", to: .failed, error: "too_large")
        let waiting = try rig.outbox.enqueueText("Third", scope: "alice", captureID: UUID())

        await rig.store.refresh()
        #expect(try rig.outbox.item(id: sent.id, scope: "alice")?.status == InboxStatus.needsReview)
        // The server counts its one unresolved import; the item that never reached it adds one.
        #expect(rig.store.unresolvedCount == 2)
        let local = rig.store.rows.filter(\.isLocalOnly)
        #expect(Set(local.map(\.id)) == [stuck.id, waiting.id])
        #expect(rig.store.rows.first { $0.importID == importID }?.outboxItemID == sent.id)

        rig.phone.server.imports[importID]?.status = "filed"
        rig.phone.server.imports[importID]?.seq += 100
        await rig.store.refresh()
        #expect(try rig.outbox.item(id: sent.id, scope: "alice")?.status == .filed)
        rig.phone.server.imports[importID]?.status = "dismissed"
        rig.phone.server.imports[importID]?.seq += 100
        await rig.store.refresh()
        #expect(try rig.outbox.item(id: sent.id, scope: "alice") == nil)
    }

    @Test func aStaleVersionRefetchesInsteadOfRetrying() async throws {
        let rig = try StoreRig()
        let id = rig.phone.server.addAction(kind: "list.add_link", payload: link(), state: "proposed")
        await rig.store.refresh()
        let held = try #require(rig.store.rows.first?.actions.first)
        #expect(held.version == 1 && held.state == "proposed")
        // Another device confirmed it first.
        rig.phone.server.setState(id, "dismissed")
        let polls = rig.phone.server.count("inbox_state")
        let outcome = await rig.store.decide(held, .confirm)
        #expect(outcome == .stale)
        #expect(rig.phone.server.count("inbox_decide") == 1)       // not retried
        #expect(rig.phone.server.count("inbox_state") > polls)      // refetched
        #expect(rig.store.rows.first?.actions.first?.state == "dismissed")
        #expect(rig.store.rows.first?.actions.first?.version == 2)
    }

    // MARK: A capture with nothing to decide

    @Test func everyCaptureThatWaitsWithNothingToDecideCanBeDismissed() async throws {
        for status in ["needs_review", "failed", "quota_held", "consent_held"] {
            let rig = try StoreRig()
            let sent = try rig.outbox.enqueueText("A page title", scope: "alice", captureID: UUID())
            let importID = rig.phone.server.addImport(status: status, itemID: sent.id)
            await rig.store.refresh()
            let row = try #require(rig.store.rows.first { $0.importID == importID })
            #expect(row.canDismiss && rig.store.unresolvedCount == 1, "\(status)")
            #expect(await rig.store.dismiss(row) == .dismissed, "\(status)")
            #expect(rig.phone.server.bodies("inbox_dismiss_import").first?["p_import"] as? String == importID.uuidString.lowercased())
            #expect(InboxSheetModel.grouped(rig.store.rows).isEmpty && rig.store.unresolvedCount == 0, "\(status)")
            // The copy this device kept for sending goes with it.
            #expect(try rig.outbox.item(id: sent.id, scope: "alice") == nil, "\(status)")
        }
    }

    @Test func aCaptureTheServerOnlyDescribedCanBeDismissed() async throws {
        let rig = try StoreRig()
        let importID = rig.phone.server.addImport(status: "needs_review")
        rig.phone.server.imports[importID]?.understanding = ["helper": NSNull(), "subjects": [["facts": ["v": 1], "missing": [String]()]]]
        await rig.store.refresh()
        #expect(rig.store.importRow(importID)?.understanding?["subjects"]?.array?.count == 1)
        let row = try #require(rig.store.rows.first)
        #expect(row.canDismiss && InboxSheetModel.holdNote(row) != nil)
        #expect(await rig.store.dismiss(row) == .dismissed)
        #expect(rig.store.unresolvedCount == 0)
    }

    @Test func aServerThatCannotDismissItYetSaysSoAndKeepsTheRow() async throws {
        let rig = try StoreRig()
        rig.phone.server.dismissesNeedsReview = false
        rig.phone.server.addImport(status: "needs_review")
        await rig.store.refresh()
        let row = try #require(rig.store.rows.first)
        let outcome = await rig.store.dismiss(row)
        guard case .failed(.refused(.invalidState, _)) = outcome else { Issue.record("\(outcome)"); return }
        #expect(InboxSheetModel.message(for: outcome) == "ClearList can't dismiss this yet. Try again later.")
        #expect(rig.store.rows.first?.canDismiss == true && rig.store.unresolvedCount == 1)
        #expect(rig.phone.server.count("inbox_dismiss_import") == 1)       // not retried
    }

    @Test func aCaptureThatMovedMeanwhileIsFetchedAgain() async throws {
        let rig = try StoreRig()
        let importID = rig.phone.server.addImport(status: "needs_review")
        await rig.store.refresh()
        let row = try #require(rig.store.rows.first)
        // Read again on the server: now there is something to decide.
        rig.phone.server.addAction(kind: "list.add_link", payload: link(), state: "proposed", importID: importID)
        #expect(await rig.store.dismiss(row) == .stale)
        #expect(rig.store.rows.first?.hasProposal == true && rig.store.rows.first?.canDismiss == false)
    }

    @Test func aCaptureTheServerNoLongerHasLeaves() async throws {
        let rig = try StoreRig()
        let importID = rig.phone.server.addImport(status: "needs_review")
        await rig.store.refresh()
        let row = try #require(rig.store.rows.first)
        rig.phone.server.imports[importID] = nil
        #expect(await rig.store.dismiss(row) == .dismissed)
        #expect(rig.store.rows.isEmpty && rig.store.unresolvedCount == 0)
    }

    @Test func offlineNothingIsDismissedAndTheRowStays() async throws {
        let rig = try StoreRig()
        rig.phone.server.addImport(status: "needs_review")
        await rig.store.refresh()
        let row = try #require(rig.store.rows.first)
        rig.phone.server.offline = true
        let outcome = await rig.store.dismiss(row)
        #expect(outcome == .failed(.offline) && InboxSheetModel.message(for: outcome)?.contains("offline") == true)
        #expect(rig.store.rows.first?.canDismiss == true)
    }

    @Test func aCaptureThatNeverReachedTheServerIsRemovedHereEvenOffline() async throws {
        let rig = try StoreRig()
        let stuck = try rig.outbox.enqueueText("Too long", scope: "alice", captureID: UUID())
        _ = try rig.outbox.move(id: stuck.id, scope: "alice", to: .failed, error: "too_large")
        await rig.store.refresh()
        let row = try #require(rig.store.rows.first)
        #expect(row.isLocalOnly && row.canDismiss)
        rig.phone.server.offline = true
        #expect(await rig.store.dismiss(row) == .dismissed)
        #expect(rig.store.rows.isEmpty && rig.store.unresolvedCount == 0)
        #expect(try rig.outbox.items(scope: "alice").isEmpty)
    }

    @Test func confirmingAppliesAtOnceAndUndoCompensates() async throws {
        let rig = try StoreRig()
        rig.phone.server.addAction(kind: "list.add_link", payload: link(), state: "proposed")
        await rig.store.refresh()
        let proposal = try #require(rig.store.rows.first?.actions.first)
        #expect(rig.store.rows.first?.hasProposal == true && rig.store.unresolvedCount == 1)

        guard case .done = await rig.store.decide(proposal, .confirm) else { Issue.record("decide failed"); return }
        #expect(rig.phone.all(ListItem.self).count == 1)
        #expect(rig.store.rows.first?.actions.first?.state == "applied")
        #expect(rig.store.unresolvedCount == 0)

        let applied = try #require(rig.store.rows.first?.actions.first)
        guard case .done = await rig.store.undo(applied) else { Issue.record("undo failed"); return }
        #expect(rig.phone.all(ListItem.self).isEmpty)
        #expect(rig.store.rows.first?.actions.first?.state == "undone")
        #expect(rig.store.keptByUndo[applied.id] == nil)
    }

    @Test func anUndoReportsWhatItKept() async throws {
        let rig = try StoreRig()
        rig.phone.server.addAction(kind: "list.add_link", payload: link())
        await rig.store.refresh()
        let item = try #require(rig.phone.all(ListItem.self).first)
        item.name = "My own title"
        try rig.phone.context.save()
        let applied = try #require(rig.store.rows.first?.actions.first)
        _ = await rig.store.undo(applied)
        #expect(rig.phone.all(ListItem.self).count == 1)
        #expect(rig.store.keptByUndo[applied.id] == [item.id])
    }

    @Test func approvedActionsAreAppliedOnRefresh() async throws {
        let rig = try StoreRig()
        rig.phone.server.addAction(kind: "list.add_link", payload: link())
        await rig.store.refresh()
        #expect(rig.phone.all(ListItem.self).count == 1)
        #expect(rig.phone.server.count("inbox_claim_apply") == 1 && rig.phone.server.count("inbox_ack_applied") == 1)
        // Polling again does not apply it again.
        await rig.store.refresh()
        #expect(rig.phone.all(ListItem.self).count == 1 && rig.phone.server.count("inbox_claim_apply") == 1)
    }

    @Test func aReplyThatArrivesAfterAnAccountChangeIsDropped() async throws {
        let rig = try StoreRig()
        rig.phone.server.addAction(kind: "list.add_link", payload: link())
        let phone = rig.phone
        phone.server.onCall = { name in if name == "inbox_state" { phone.account = "bob" } }
        await rig.store.refresh()
        phone.server.onCall = nil
        #expect(rig.store.rows.isEmpty)
        #expect(rig.phone.all(ListItem.self).isEmpty)
        #expect(rig.phone.server.count("inbox_claim_apply") == 0)
    }

    @Test func signingOutDropsTheCacheAndShowsNothing() async throws {
        let rig = try StoreRig()
        rig.phone.server.addImport(status: "needs_review")
        await rig.store.refresh()
        #expect(rig.store.rows.count == 1)
        rig.phone.account = "guest"
        await rig.store.refresh()
        #expect(rig.store.rows.isEmpty && rig.store.unresolvedCount == 0)
    }

    @Test func aRelaunchResumesFromTheCachedCursorAndRows() async throws {
        let rig = try StoreRig()
        rig.phone.server.addImport(status: "needs_review")
        await rig.store.refresh()
        let phone = rig.phone, box = rig.outbox
        let again = InboxStore(api: InboxAPI(transport: phone.server), scope: { phone.account }, applier: phone.applier,
                               outbox: { box }, cacheDirectory: rig.cache, drain: { _ in }, waitForUploads: {})
        phone.server.onCall = { _ in }
        await again.refresh()
        #expect(phone.server.bodies("inbox_state").last?["p_since"] as? String == "1")
        #expect(again.rows.count == 1 && again.unresolvedCount == 1)
    }
}

// MARK: - Capture keys

@MainActor
@Suite struct InboxCaptureKeyRegistrationTests {
    @MainActor private struct Rig {
        let server = InboxFakeServer()
        let keychain = InboxKeychain(service: "com.mwbm.Clearlist.tests.\(UUID().uuidString)", accessGroup: nil)
        let suite: String
        let defaults: UserDefaults
        let flag: InboxCaptureKeyFlag
        let device = UUID()

        init() {
            suite = "inbox-key-tests-\(UUID().uuidString)"
            defaults = UserDefaults(suiteName: suite)!
            flag = InboxCaptureKeyFlag(defaults: defaults)
        }
    }

    @Test func aFlaggedKeyIsReplacedAndTheOutboxDrainsAfterwards() async throws {
        let rig = Rig()
        let scope = "alice"
        try rig.keychain.save(InboxCaptureKey(keyID: "old-key", secret: "old-secret"), scope: scope)
        rig.flag.set(scope: scope)
        // The real uploader, on an empty outbox, refuses to send while the flag stands.
        let outbox = InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("inbox-key-\(UUID().uuidString)"))
        let uploader = InboxUploader(outbox: outbox, sessionConfiguration: .ephemeral, keyProvider: { [keychain = rig.keychain] in keychain.load(scope: $0) },
                                     defaults: rig.defaults)
        #expect(await uploader.drain(scope: scope).skipped == .needsRegistration)

        let keychain = rig.keychain, flag = rig.flag
        var atDrain: (saved: String?, flagged: Bool)?
        let manager = InboxCaptureKeyManager(api: InboxAPI(transport: rig.server), keychain: keychain, flag: flag,
                                             deviceID: { [device = rig.device] in device }, label: "iPhone",
                                             drain: { [uploader] account in
            atDrain = (keychain.load(scope: account)?.keyID, flag.isFlagged(scope: account))
            _ = await uploader.drain(scope: account)
        })
        let result = await manager.ensureRegistered(scope: scope)
        #expect(result == .registered && rig.server.registrations == 1)
        // Order: registered, saved, flag cleared, then drained.
        let drained = try #require(atDrain)
        #expect(drained.saved != nil && drained.saved != "old-key" && drained.flagged == false)
        #expect(keychain.load(scope: scope)?.keyID == drained.saved)
        #expect(!flag.isFlagged(scope: scope))
        #expect(await uploader.drain(scope: scope).skipped == nil)
        let sent = try #require(rig.server.bodies("inbox_register_capture_key").first)
        #expect(sent["p_platform"] as? String == "ios" && sent["p_device_id"] as? String == rig.device.uuidString.lowercased())
        keychain.delete(scope: scope)
        uploader.invalidate()
    }

    @Test func aStoredUnflaggedKeyIsLeftAlone() async throws {
        let rig = Rig()
        try rig.keychain.save(InboxCaptureKey(keyID: "k", secret: "s"), scope: "alice")
        let manager = InboxCaptureKeyManager(api: InboxAPI(transport: rig.server), keychain: rig.keychain, flag: rig.flag, drain: { _ in })
        #expect(await manager.ensureRegistered(scope: "alice") == .alreadyRegistered)
        #expect(rig.server.registrations == 0)
        rig.keychain.delete(scope: "alice")
    }

    @Test func signingInWithoutAKeyRegistersOneAndGuestNever() async throws {
        let rig = Rig()
        var drains = 0
        let manager = InboxCaptureKeyManager(api: InboxAPI(transport: rig.server), keychain: rig.keychain, flag: rig.flag, drain: { _ in drains += 1 })
        #expect(await manager.ensureRegistered(scope: "guest") == .alreadyRegistered)
        #expect(rig.server.registrations == 0)
        #expect(await manager.ensureRegistered(scope: "alice") == .registered)
        #expect(rig.keychain.load(scope: "alice") != nil && drains == 1)
        rig.keychain.delete(scope: "alice")
    }

    @Test func aFailedRegistrationLeavesTheFlagAndTheOldKey() async throws {
        let rig = Rig()
        try rig.keychain.save(InboxCaptureKey(keyID: "old", secret: "s"), scope: "alice")
        rig.flag.set(scope: "alice")
        rig.server.failures["inbox_register_capture_key"] = (503, "{}")
        var drains = 0
        let manager = InboxCaptureKeyManager(api: InboxAPI(transport: rig.server), keychain: rig.keychain, flag: rig.flag, drain: { _ in drains += 1 })
        #expect(await manager.ensureRegistered(scope: "alice") == .failed(.server(status: 503)))
        #expect(rig.flag.isFlagged(scope: "alice") && rig.keychain.load(scope: "alice")?.keyID == "old" && drains == 0)
        rig.keychain.delete(scope: "alice")
    }

    @Test func signingOutRevokesTheKeyAndForgetsIt() async throws {
        let rig = Rig()
        let keyID = UUID().uuidString.lowercased()
        try rig.keychain.save(InboxCaptureKey(keyID: keyID, secret: "s"), scope: "alice")
        let manager = InboxCaptureKeyManager(api: InboxAPI(transport: rig.server), keychain: rig.keychain, flag: rig.flag, drain: { _ in })
        await manager.revoke(scope: "alice")
        #expect(rig.server.revoked == [keyID])
        #expect(rig.keychain.load(scope: "alice") == nil)
    }
}

// MARK: - Wire

@MainActor
@Suite struct InboxAPIWireTests {
    @Test func refusalsCarryTheirHintAndDetails() async throws {
        let server = InboxFakeServer()
        let id = server.addAction(kind: "list.add_link", payload: ["x": 1], state: "proposed")
        let api = InboxAPI(transport: server)
        do {
            _ = try await api.decide(action: id, .confirm, version: 9)
            Issue.record("expected a refusal")
        } catch let error as InboxAPIError {
            guard case .refused(.staleVersion, _) = error else { Issue.record("\(error)"); return }
            #expect(error.detailsObject?["version"]?.int == 1 && error.detailsObject?["state"]?.string == "proposed")
        }
        server.failures["inbox_state"] = (401, #"{"message":"JWT expired"}"#)
        await #expect(throws: InboxAPIError.unauthorized) { try await api.state(since: nil) }
        server.failures["inbox_state"] = (403, #"{"code":"42501","message":"permission denied"}"#)
        await #expect(throws: InboxAPIError.unauthorized) { try await api.state(since: nil) }
        server.failures["inbox_claim_apply"] = (400, #"{"code":"P0001","hint":"claimed","details":"{\"claim_device\":\"x\"}"}"#)
        await #expect(throws: InboxAPIError.refused(.claimed, details: #"{"claim_device":"x"}"#)) {
            try await api.claim(action: id, device: UUID())
        }
    }

    @Test func requestsUseTheContractsArgumentNames() async throws {
        let server = InboxFakeServer()
        let id = server.addAction(kind: "list.add_link", payload: ["x": 1], state: "proposed")
        let api = InboxAPI(transport: server)
        _ = try await api.state(since: "c|1", limit: 500)
        _ = try await api.decide(action: id, .correct, payload: ["a": 1], version: 1)
        let state = try #require(server.bodies("inbox_state").first)
        #expect(state["p_since"] as? String == "c|1" && state["p_limit"] as? Int == 200)
        let decide = try #require(server.bodies("inbox_decide").first)
        #expect(Set(decide.keys) == ["p_action", "p_decision", "p_version", "p_payload"] && decide["p_decision"] as? String == "correct")
        let importID = server.addImport(status: "failed")
        #expect(try await api.dismissImport(importID).import.status == "dismissed")
        let dismiss = try #require(server.bodies("inbox_dismiss_import").first)
        #expect(Set(dismiss.keys) == ["p_import"] && dismiss["p_import"] as? String == importID.uuidString.lowercased())
    }
}
