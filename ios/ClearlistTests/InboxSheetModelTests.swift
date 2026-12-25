//
//  InboxSheetModelTests.swift
//  ClearlistTests
//
//  What the Smart Inbox sheet and Settings say and do (S1-12), with no views: when the toolbar icon shows and what
//  its badge reads, honest statuses, grouping, destinations and fields, corrections, the trip question's answer and
//  the settings calls (consent first, then the switch; the device flag follows the server).
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct InboxSheetModelTests {
    // MARK: Fixtures

    private func action(_ kind: String, _ payload: InboxJSON, state: String = "proposed", question: InboxJSON? = nil) -> InboxActionRow {
        InboxActionRow(id: UUID(), importID: UUID(), ordinal: 0, kind: kind, payload: payload, question: question, state: state, version: 1)
    }

    private func row(status: InboxStatus? = nil, server: String? = nil, actions: [InboxActionRow] = [], importID: UUID? = UUID()) -> InboxRow {
        InboxRow(id: UUID(), importID: importID, kind: "url", channel: "ios_safari", serverStatus: server, status: status, actions: actions)
    }

    private let receipt: InboxJSON = [
        "new_ids": ["receipt": "22222222-0000-4000-8000-000000000002", "items": ["22222222-0000-4000-8000-000000000003"]],
        "merchant": "Corner Shop", "purchased_on": "2026-12-01", "currency": "GBP", "total_minor": 350,
        "items": [["name": "Milk", "total_minor": 350]],
    ]

    private let trip: InboxJSON = [
        "new_ids": ["plans": ["33333333-0000-4000-8000-000000000001"]],
        "plans": [["kind": "hotel", "title": "The Zetter", "place": "London", "start_date": "2026-12-20", "reference": "ABC123"]],
    ]

    // MARK: Toolbar

    @Test func theIconIsHiddenUnlessSmartFilingIsOnOrTheInboxHoldsSomething() {
        #expect(!InboxSheetModel.showsToolbarButton(smartFilingEnabled: false, rowCount: 0))
        #expect(InboxSheetModel.showsToolbarButton(smartFilingEnabled: true, rowCount: 0))
        #expect(InboxSheetModel.showsToolbarButton(smartFilingEnabled: false, rowCount: 1))
    }

    @Test func theBadgeIsTheUnresolvedCountAndNothingForZero() {
        #expect(InboxSheetModel.badge(0) == nil)
        #expect(InboxSheetModel.badge(-1) == nil)
        #expect(InboxSheetModel.badge(3) == "3")
        #expect(InboxSheetModel.badge(100) == "99+")
        #expect(InboxSheetModel.buttonValue(unresolved: 0) == nil)
        #expect(InboxSheetModel.buttonValue(unresolved: 1) == "1 needs you")
        #expect(InboxSheetModel.buttonValue(unresolved: 2) == "2 need you")
    }

    // MARK: Status and holds

    @Test func statusesDoNotOverclaim() {
        #expect(InboxSheetModel.statusLabel(row(status: .localPending, importID: nil)) == "Saved on Device")
        #expect(InboxSheetModel.statusLabel(row(status: .received, server: "received")) == "Received")
        #expect(InboxSheetModel.statusLabel(row(status: .filed, server: "filed")) == "Organised")
        // Ready means the server is done and this device has yet to file it.
        #expect(InboxSheetModel.statusLabel(row(status: .processing, server: "ready")) == "Organising")
        // Waiting because reading is stopped for everyone says so; any other wait, or the same code on another status, doesn't.
        var waiting = row(status: .queued, server: "queued")
        #expect(InboxSheetModel.statusLabel(waiting) == "Queued")
        waiting.lastError = "ai_paused"
        #expect(InboxSheetModel.statusLabel(waiting) == "Waiting: Reading Is Paused")
        var read = row(status: .needsReview, server: "needs_review")
        read.lastError = "ai_paused"
        #expect(InboxSheetModel.statusLabel(read) == "Needs Review")
        #expect(InboxSheetModel.statusLabel(row(server: "duplicate")) == "Already Have It")
    }

    @Test func quotaAndConsentHoldsAreOneLineEach() throws {
        let quota = try #require(InboxSheetModel.holdNote(row(status: .quotaHeld, server: "quota_held")))
        let consent = try #require(InboxSheetModel.holdNote(row(status: .consentHeld, server: "consent_held")))
        #expect(!quota.contains("\n") && quota.contains("allowance"))
        #expect(!consent.contains("\n") && consent.contains("Settings"))
        #expect(InboxSheetModel.holdNote(row(status: .received, server: "received")) == nil)
        #expect(InboxSheetModel.holdNote(row(status: .localPending, importID: nil)) != nil)
    }

    // MARK: Always a way out

    /// Every status a capture can have, with no action, each open action state and each finished one: where it waits for the
    /// person there is exactly one kind of way out (decide the action, or dismiss the capture) and a line saying what happened.
    @Test func whatWaitsForThePersonAlwaysHasAWayOut() {
        let waiting = ["needs_review", "failed", "quota_held", "consent_held"]
        let moving = ["received", "queued", "processing", "ready"]
        let ended = ["filed", "duplicate", "dismissed", "undone"]
        let open = ["proposed", "approved", "applying", "applied"]
        let done = ["dismissed", "undone", "superseded"]
        for server in waiting + moving + ended {
            let status = InboxStatus(serverStatus: server) ?? (server == "ready" ? .processing : nil)
            for state in [nil] + (open + done).map(Optional.some) {
                for kind in ["list.add_link", "item.save"] {
                    let actions = state.map { [action(kind, ["url": "https://a.example"], state: $0)] } ?? []
                    let row = self.row(status: status, server: server, actions: actions)
                    let isOpen = state.map(open.contains) ?? false
                    let name = "\(server), \(kind) \(state ?? "no action")"
                    #expect(row.canDismiss == (waiting.contains(server) && !isOpen), "\(name)")
                    if row.canDismiss {
                        #expect(InboxSheetModel.holdNote(row) != nil, "\(name)")
                        #expect(InboxSheetModel.group(of: row) == .needsYou, "\(name)")
                    }
                }
            }
        }
        // On this device only: one that failed to send can go; one still waiting to be sent goes by itself.
        #expect(row(status: .failed, importID: nil).canDismiss)
        #expect(!row(status: .localPending, importID: nil).canDismiss)
    }

    @Test func aCaptureWithNothingToDecideSaysSoAndNamesWhatDismissTakesAway() {
        var empty = row(status: .needsReview, server: "needs_review")
        empty.title = "Page.png"
        #expect(InboxSheetModel.holdNote(empty) == "Nothing to add was found.")
        #expect(InboxSheetModel.dismissLabel(empty) == "Dismiss Page.png")
        // With a proposal the card speaks for itself.
        #expect(InboxSheetModel.holdNote(row(status: .needsReview, server: "needs_review", actions: [action("receipt.create", receipt)])) == nil)
        #expect(InboxSheetModel.message(for: .dismissed) == nil)
    }

    // MARK: Grouping

    @Test func rowsGroupAndResolvedOnesLeave() {
        let question: InboxJSON = ["kind": "which_trip", "prompt": "Which trip?", "allow_new": true, "options": []]
        let asking = row(status: .needsReview, server: "needs_review", actions: [action("trip.add_plans", trip, question: question)])
        let proposed = row(status: .needsReview, server: "needs_review", actions: [action("receipt.create", receipt)])
        let done = row(status: .filed, server: "filed", actions: [action("receipt.create", receipt, state: "applied")])
        let waiting = row(status: .received, server: "received")
        let dismissed = row(server: "dismissed")
        #expect(InboxSheetModel.group(of: asking) == .questions)
        #expect(InboxSheetModel.group(of: proposed) == .needsYou)
        #expect(InboxSheetModel.group(of: done) == .organised)
        #expect(InboxSheetModel.group(of: waiting) == .onItsWay)
        #expect(InboxSheetModel.group(of: dismissed) == nil)
        #expect(InboxSheetModel.group(of: row(server: "undone")) == nil)
        let groups = InboxSheetModel.grouped([done, waiting, proposed, asking, dismissed]).map(\.group)
        #expect(groups == [.questions, .needsYou, .onItsWay, .organised])
    }

    @Test func aDecidedItemLeavesADayLater() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        func at(_ hours: Double) -> String { now.addingTimeInterval(-hours * 3_600).formatted(.iso8601) }
        func shows(_ hours: Double?, policy: InboxJSON? = nil, onlyTheAction: Bool = false) -> Bool {
            var saved = action("receipt.create", receipt, state: "applied")
            saved.policy = policy
            saved.updatedAt = hours.map(at)
            var decided = row(status: .filed, server: "filed", actions: [saved])
            if !onlyTheAction { decided.resolvedAt = hours.map(at) }
            return InboxSheetModel.group(of: decided, now: now) == .organised
        }
        #expect(shows(0) && shows(23) && !shows(25))
        #expect(shows(23, onlyTheAction: true) && !shows(25, onlyTheAction: true))
        #expect(shows(nil))
        // Filed without asking: it stays for the week it is listed, to be undone.
        #expect(shows(25, policy: "auto") && !shows(8 * 24, policy: "auto"))
        // What still waits for the person never leaves.
        var waiting = row(status: .needsReview, server: "needs_review", actions: [action("receipt.create", receipt)])
        waiting.resolvedAt = at(48)
        #expect(InboxSheetModel.group(of: waiting, now: now) == .needsYou)
    }

    @Test func aTripQuestionReadsItsPromptAndWhetherANewTripIsAllowed() {
        let ask = action("trip.add_plans", trip, question: ["kind": "which_trip", "prompt": " Which trip is this? ", "allow_new": false])
        #expect(InboxSheetModel.question(of: ask) == .init(prompt: "Which trip is this?", allowsNew: false))
        let bare = action("trip.add_plans", trip, question: ["kind": "which_trip"])
        #expect(InboxSheetModel.question(of: bare) == .init(prompt: "Which trip does this belong to?", allowsNew: true))
        #expect(InboxSheetModel.question(of: action("trip.add_plans", trip, question: ["kind": "something_else"])) == nil)
        #expect(InboxSheetModel.question(of: action("trip.add_plans", trip)) == nil)
    }

    // MARK: Destination and fields

    @Test func destinationsSayWhereThingsGo() {
        #expect(InboxSheetModel.destination(action("receipt.create", receipt)) == "Receipts")
        #expect(InboxSheetModel.destination(action("trip.add_plans", trip)) == "A trip you already have, 1 plan")
        var withNewTrip = trip
        withNewTrip = .object(withNewTrip.object!.merging(["new_trip": ["title": "Lisbon"]]) { $1 })
        #expect(InboxSheetModel.destination(action("trip.add_plans", withNewTrip)) == "New private trip \u{201C}Lisbon\u{201D}, 1 plan")
        #expect(InboxSheetModel.destination(action("list.add_link", ["url": "https://a.example", "list_hint": "Gifts"])) == "The list \u{201C}Gifts\u{201D}")
        #expect(InboxSheetModel.destination(action("budget.expense", [:])) == "Held for review")
    }

    @Test func fieldsShowWhatWillBeFiledAndMarkTheEditableOnes() {
        let fields = InboxSheetModel.fields(action("receipt.create", receipt))
        #expect(fields.first { $0.id == "merchant" }?.value == "Corner Shop")
        #expect(fields.first { $0.id == "merchant" }?.isEditable == true)
        #expect(fields.first { $0.id == "total" }?.isEditable == false)
        #expect(fields.first { $0.id == "total" }?.value.contains("3.50") == true)
        let plan = InboxSheetModel.fields(action("trip.add_plans", trip))
        #expect(plan.first { $0.id == "plans.0.title" }?.label == "Stay")
        #expect(plan.first { $0.id == "plans.0.reference" }?.isEditable == false)
        #expect(plan.first { $0.id == "plans.0.when" }?.value == "2026-12-20")
    }

    // MARK: Corrections

    @Test func aCorrectionChangesOnlyWhatWasEdited() throws {
        let fixed = try InboxSheetModel.corrected(receipt, edits: ["merchant": " Local Shop ", "purchased_on": "2026-12-02"])
        #expect(fixed["merchant"]?.string == "Local Shop")
        #expect(fixed["purchased_on"]?.string == "2026-12-02")
        #expect(fixed["total_minor"] == receipt["total_minor"])
        #expect(fixed["new_ids"] == receipt["new_ids"])
        let plan = try InboxSheetModel.corrected(trip, edits: ["plans.0.title": "Zetter Townhouse", "plans.0.place": ""])
        #expect(plan["plans"]?.array?.first?["title"]?.string == "Zetter Townhouse")
        #expect(plan["plans"]?.array?.first?["place"] == nil)
        #expect(plan["plans"]?.array?.first?["reference"]?.string == "ABC123")
    }

    @Test func aBadCorrectionIsRefusedBeforeItIsSent() {
        #expect(throws: InboxEditError.badDate) { try InboxSheetModel.corrected(receipt, edits: ["purchased_on": "02/12/2026"]) }
        #expect(throws: InboxEditError.badDate) { try InboxSheetModel.corrected(receipt, edits: ["purchased_on": "2026-02-30"]) }
        #expect(throws: InboxEditError.empty("The shop")) { try InboxSheetModel.corrected(receipt, edits: ["merchant": "  "]) }
        #expect(throws: InboxEditError.tooLong("The title")) {
            try InboxSheetModel.corrected(trip, edits: ["plans.0.title": String(repeating: "x", count: 201)])
        }
        let recipe: InboxJSON = ["new_ids": ["recipe": "44444444-0000-4000-8000-000000000001"], "title": "Soup", "servings": 4]
        #expect(throws: InboxEditError.badNumber("Servings")) { try InboxSheetModel.corrected(recipe, edits: ["servings": "two"]) }
    }

    @Test func aCorrectedPayloadStillPassesTheDevicesOwnCheck() throws {
        let fixed = try InboxSheetModel.corrected(receipt, edits: ["merchant": "Local Shop"])
        #expect(try InboxPayloads.receipt(fixed).merchant == "Local Shop")
        let plan = try InboxSheetModel.corrected(trip, edits: ["plans.0.title": "Zetter Townhouse"])
        #expect(try InboxPayloads.trip(plan).plans.first?.title == "Zetter Townhouse")
    }

    // MARK: Undo, outcomes and the trip answer

    @Test func undoIsOfferedOnlyForAppliedActionsAndSaysWhatWasKept() {
        #expect(InboxSheetModel.canUndo(action("receipt.create", receipt, state: "applied")))
        #expect(!InboxSheetModel.canUndo(action("receipt.create", receipt, state: "proposed")))
        #expect(!InboxSheetModel.canUndo(action("receipt.create", receipt, state: "undone")))
        #expect(InboxSheetModel.keptNote(count: 1) == "You've changed this since, so it was kept.")
        #expect(InboxSheetModel.keptNote(count: 3) == "You've changed 3 things since, so they were kept.")
    }

    @Test func aDecisionThatDidNotFinishGetsOnePlainSentence() {
        #expect(InboxSheetModel.message(for: .done(action("receipt.create", receipt))) == nil)
        #expect(InboxSheetModel.message(for: .stale) != nil)
        #expect(InboxSheetModel.message(for: .busy) != nil)
        #expect(InboxSheetModel.message(for: .failed(.offline))?.contains("offline") == true)
    }

    @Test func theTripAnswerIsKeptPerActionAndAnswersAnAmbiguity() throws {
        let defaults = try #require(UserDefaults(suiteName: "inbox-sheet-model-\(UUID().uuidString)"))
        let choices = InboxTripChoices(defaults: defaults)
        let first = UUID(), second = UUID(), trip = UUID()
        #expect(choices.choice(for: first) == nil)
        choices.set(.trip(trip), for: first)
        choices.set(.newTrip, for: second)
        #expect(choices.choice(for: first) == .trip(trip))
        #expect(choices.choice(for: second) == .newTrip)
        choices.clear(first)
        #expect(choices.choice(for: first) == nil)
        #expect(choices.choice(for: second) == .newTrip)
    }

    // MARK: Settings

    private func settingsJSON(smart: Bool = false, lane: String = "instant", auto: Bool = false, consent: Bool = false, ingest: Bool = true) -> Data {
        let object: [String: Any] = ["smart_filing": smart, "default_lane": lane, "auto_file": auto,
                                     "consent": ["given": consent, "current_version": 2],
                                     "flags": ["ingest": ingest, "ai": true, "auto_file": true]]
        return (try? JSONSerialization.data(withJSONObject: object)) ?? Data()
    }

    @Test func settingsReadWithSafeDefaults() throws {
        let value = try #require(InboxSettings(data: settingsJSON()))
        #expect(!value.smartFiling && !value.autoFile && !value.consentGiven)
        #expect(value.defaultLane == "instant" && value.consentCurrentVersion == 2 && value.ingestAvailable)
        let empty = try #require(InboxSettings(data: Data("{}".utf8)))
        #expect(!empty.smartFiling && !empty.autoFile && empty.defaultLane == "instant")
        #expect(InboxSettings(data: Data("[]".utf8)) == nil)
        #expect(try #require(InboxSettings(data: settingsJSON(lane: "weekly"))).defaultLane == "instant")
    }

    @Test func theFirstSwitchOnRecordsConsentBeforeTurningFilingOnAndTheDeviceFollows() async throws {
        var calls: [String] = []
        var server = (smart: false, consent: false)
        let api = InboxSettingsAPI { path, body in
            calls.append(String(path.split(separator: "/").last ?? ""))
            if path.hasSuffix("inbox_grant_consent") { #expect(body["p_version"] as? Int == 2); server.consent = true }
            if path.hasSuffix("inbox_set_settings") { server.smart = (body["p_settings"] as? [String: Any])?["smart_filing"] as? Bool ?? server.smart }
            return (200, self.settingsJSON(smart: server.smart, consent: server.consent))
        }
        var device: [Bool] = []
        let model = InboxSettingsModel(api: api, setDevice: { device.append($0) })
        await model.load()
        #expect(!model.settings.smartFiling && model.isLoaded)
        await model.agreeAndEnable()
        #expect(calls == ["inbox_get_settings", "inbox_grant_consent", "inbox_set_settings"])
        #expect(model.settings.smartFiling && model.settings.consentGiven)
        // The device flag follows each server answer: still off after the consent (smart_filing is false there), on only once filing is on.
        #expect(device == [false, false, true])
        #expect(model.message == nil)
    }

    /// A phone that only hears from the server that Smart Filing is on must start the inbox then (it registers the
    /// capture key), or what is added waits for the next launch.
    @Test func theInboxStartsWhenTheDeviceSwitchTurnsOnAndNotOtherwise() async throws {
        let defaults = try #require(UserDefaults(suiteName: "inbox-follow-\(UUID().uuidString)"))
        var starts = 0
        for on in [false, true, true, false, true] {
            InboxSettingsModel.followOnDevice(on, defaults: defaults) { starts += 1 }
            #expect(InboxSmartFiling.isEnabled(in: defaults) == on)
        }
        for _ in 0..<50 where starts < 2 { try await Task.sleep(for: .milliseconds(20)) }
        #expect(starts == 2)
    }

    @Test func withdrawingConsentTurnsFilingOffHere() async {
        var server = (smart: true, consent: true)
        let api = InboxSettingsAPI { path, body in
            if path.hasSuffix("inbox_revoke_consent") { server.consent = false }
            if path.hasSuffix("inbox_set_settings") { server.smart = (body["p_settings"] as? [String: Any])?["smart_filing"] as? Bool ?? server.smart }
            return (200, self.settingsJSON(smart: server.smart, consent: server.consent))
        }
        var device = true
        var forgotCalendar = false
        let model = InboxSettingsModel(api: api, setDevice: { device = $0 }, forgetCalendar: { forgotCalendar = true })
        await model.load()
        await model.withdrawConsent()
        #expect(forgotCalendar, "what is kept of added calendar entries goes too")
        #expect(!model.settings.consentGiven && !model.settings.smartFiling)
        #expect(!device)
    }

    @Test func aFailedSaveKeepsTheOldSettingAndSaysSo() async {
        let api = InboxSettingsAPI { path, _ in
            path.hasSuffix("inbox_get_settings") ? (200, self.settingsJSON(auto: false)) : (500, Data())
        }
        let model = InboxSettingsModel(api: api, setDevice: { _ in })
        await model.load()
        await model.setAutoFile(true)
        #expect(!model.settings.autoFile)
        #expect(model.message != nil)
    }

    @Test func autoFilingIsOffUntilTheServerSaysOtherwise() async {
        let api = InboxSettingsAPI { _, _ in (200, self.settingsJSON(smart: true, consent: true)) }
        let model = InboxSettingsModel(api: api, setDevice: { _ in })
        await model.load()
        #expect(!model.settings.autoFile)
    }

    @Test func theOriginalsLinkMustBeHttps() async throws {
        let good = InboxSettingsAPI { path, body in
            #expect(path == "/functions/v1/inbox-api" && body["op"] as? String == "original")
            return (200, Data(#"{"v":1,"url":"https://files.example.com/x?sig=1","expires_in":60}"#.utf8))
        }
        #expect(try await good.originalLink(importID: UUID()).host == "files.example.com")
        let bad = InboxSettingsAPI { _, _ in (200, Data(#"{"url":"javascript:alert(1)"}"#.utf8)) }
        await #expect(throws: InboxAPIError.malformed) { try await bad.originalLink(importID: UUID()) }
        let missing = InboxSettingsAPI { _, _ in (404, Data(#"{"hint":"not_found"}"#.utf8)) }
        await #expect(throws: InboxAPIError.refused(.notFound, details: nil)) { try await missing.originalLink(importID: UUID()) }
    }
}
