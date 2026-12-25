//
//  CookSessionTests.swift
//  ClearlistTests
//
//  Cooking and Cooking together (ClearList V2 P6-4, P6-5; docs/clearlist-v2/ARCHITECTURE.md A6): the session kept on the
//  device, the taps and their queue, and the timers' alerts, with a pretend clock, server and notification centre.
//  The schedule itself is `CookPlanVectors.json`. No network, no real notifications.
//

import Foundation
import Testing
import UserNotifications
@testable import Clearlist

private func document(title: String = "Pasta", dietary: Bool = false) -> RecipeDocument {
    var doc = RecipeDocument()
    doc.title = title
    doc.servings = 2
    doc.ingredients = [.reading("200 g spaghetti", id: doc.nextID("i"))]
    doc.steps = [
        RecipeDocument.Step(id: doc.nextID("s"), text: "Simmer the sauce.", minutes: 10, handsOn: true, equipment: ["hob"]),
        RecipeDocument.Step(id: doc.nextID("s"), text: "Leave it to rest.", minutes: 5, handsOn: false),
    ]
    if dietary {
        doc.dietary = [.init(text: "PRIVATE-ALLERGY-NOTE", fromSource: false), .init(text: "SOURCE-ALLERGEN", fromSource: true)]
    }
    return doc
}

/// A phone's clocks, moved by hand.
@MainActor private final class Phone {
    var clock = CookClock(wall: 1_800_000_000, mono: 500, boot: "a")
    func wait(_ seconds: Int64) { clock.wall += seconds; clock.mono += seconds }
    /// Someone changes the phone's time.
    func setTime(by seconds: Int64) { clock.wall += seconds }
    func restart(after seconds: Int64) { clock = CookClock(wall: clock.wall + seconds, mono: 3, boot: "b") }
}

/// `clearlist_cook_*` in memory, stamping taps as the server does.
@MainActor private final class FakeServer: CookingTransport {
    var now: Int64 = 1_800_000_000
    var plan = ""
    var cooks: [String] = []
    var offProject: Set<String> = []
    var events: [CookEvent] = []
    var startedAt: Int64 = 0
    var ended = false
    var live = false
    var failure: CookRefusal?
    /// The call is stored, then its answer is lost.
    var loseReply = false
    var sent: [[[String: Any]]] = []

    private func reply(after: Int) -> CookReply {
        CookReply(sessionId: live ? "session" : nil, now: now, startedAt: startedAt, expiresAt: startedAt + 43_200,
                  endedAt: ended ? now : nil, plan: after == 0 ? plan : nil,
                  cooks: cooks.map { .init(id: $0, onProject: !offProject.contains($0)) },
                  events: events.filter { $0.seq > after })
    }

    func start(project: UUID, plan: String, cooks: [String]) async throws(CookRefusal) -> CookReply {
        if let failure { throw failure }
        if !live {
            self.plan = plan
            self.cooks = cooks
            startedAt = now
            live = true
        }
        return reply(after: 0)
    }

    func sync(project: UUID, session: String?, after: Int, events taps: [[String: Any]]) async throws(CookRefusal) -> CookReply {
        sent.append(taps)
        if let failure { throw failure }
        for tap in taps {
            let id = tap["id"] as! String
            guard !events.contains(where: { $0.id == id }) else { continue }
            let step = tap["step"] as! String
            let at = max(now - (tap["ago"] as! Int64), startedAt, (events.filter { $0.step == step }.map(\.at).max() ?? 0) + 1)
            events.append(CookEvent(id: id, kind: tap["kind"] as! String, step: step, at: at, by: "me", seq: events.count + 1))
        }
        if loseReply { loseReply = false; throw .offline }
        return reply(after: after)
    }

    func end(project: UUID, session: String) async throws(CookRefusal) {
        if let failure { throw failure }
        ended = true
    }
}

/// An engine with its own folder, clock, server and notification centre.
@MainActor private final class Rig {
    let phone = Phone()
    let server = FakeServer()
    let center = FakeNotificationCenter()
    let folder = FileManager.default.temporaryDirectory.appending(path: "cook-" + UUID().uuidString)
    var asked = 0
    var scope = "guest"
    private(set) var engine: CookingEngine!

    init() { relaunch() }

    /// The app killed and opened again.
    func relaunch() {
        engine = CookingEngine(store: CookingStore(directory: folder), clock: { [phone] in phone.clock }, notifications: center,
                               authorize: { [unowned self] in asked += 1; return true }, transport: server,
                               account: { [unowned self] in scope })
        engine.restore()
    }

    func status(_ step: String) -> CookPlan.StepState? {
        guard let state = engine.state else { return nil }
        return state.live(plan: state.plan, now: engine.now).steps.first { $0.id == step }
    }

    func alone(_ dishes: [CookingDish] = [CookingDish(document: document())]) {
        var payload = CookPayload.make(dishes)
        payload.serveAt = phone.clock.wall + 3600
        engine.startAlone(payload)
    }

    func together(cooks: [String] = ["me", "sam"]) async throws {
        var payload = CookPayload.make([CookingDish(document: document())])
        payload.serveAt = phone.clock.wall + 3600
        try await engine.startTogether(payload, project: UUID(), me: "me", cooks: cooks, names: ["sam": "Sam"])
    }
}

private let first = "a/s2"
private let second = "a/s3"

@MainActor @Suite struct CookSessionTests {
    // MARK: Alone

    @Test func aTimerSurvivesTheAppBeingKilledAndCountsOn() async {
        let rig = Rig()
        rig.alone()
        await rig.engine.tap(.started, step: first)
        rig.phone.wait(240)
        rig.relaunch()
        #expect(rig.status(first)?.status == .running)
        #expect(rig.status(first)?.remaining == 360)
        rig.phone.wait(400)
        #expect(rig.status(first)?.overdue == true)
        // Time passing marks nothing done.
        #expect(rig.status(first)?.status == .running)
    }

    @Test func changingThePhonesTimeMovesNoTimer() async {
        let rig = Rig()
        rig.alone()
        await rig.engine.tap(.started, step: first)
        rig.phone.wait(60)
        rig.phone.setTime(by: 7200)
        #expect(rig.status(first)?.remaining == 540)
        rig.phone.setTime(by: -20_000)
        rig.relaunch()
        #expect(rig.status(first)?.remaining == 540)
    }

    @Test func afterTheSystemRestartsThePhonesTimeIsUsed() async {
        let rig = Rig()
        rig.alone()
        await rig.engine.tap(.started, step: first)
        rig.phone.restart(after: 100)
        rig.relaunch()
        #expect(rig.status(first)?.remaining == 500)
    }

    @Test func pauseResumeDoneAndNotDone() async {
        let rig = Rig()
        rig.alone()
        await rig.engine.tap(.started, step: first)
        rig.phone.wait(100)
        await rig.engine.tap(.paused, step: first)
        rig.phone.wait(1000)
        #expect(rig.status(first)?.remaining == 500)
        #expect(rig.center.ids.isEmpty)
        await rig.engine.tap(.resumed, step: first)
        #expect(rig.center.ids == [CookAlert.prefix + first])
        await rig.engine.tap(.finished, step: first)
        #expect(rig.status(first)?.status == .done)
        #expect(rig.center.ids.isEmpty)
        // In the same second: the reopen still comes after the done.
        await rig.engine.tap(.reopened, step: first)
        #expect(rig.status(first)?.status == .running)
        #expect(rig.status(first)?.remaining == 500)
        #expect(rig.center.ids == [CookAlert.prefix + first])
    }

    /// The owner, 25 December 2026: a timer goes on while the cook is on another step, and is still there after a restart.
    @Test func stepByStepATimerRunsOnBehindTheStepOnScreen() async throws {
        let rig = Rig()
        rig.engine.startAlone(.stepByStep([CookingDish(document: document())]))
        let state = try #require(rig.engine.state)
        #expect(state.isStepByStep && !state.isScheduled)
        await rig.engine.tap(.started, step: first)
        rig.engine.show(second)
        rig.phone.wait(60)
        rig.relaunch()
        let live = try #require(rig.engine.state)
        #expect(live.focus(live: live.live(plan: live.plan, now: rig.engine.now), picked: nil) == second)
        #expect(rig.status(first)?.status == .running && rig.status(first)?.remaining == 540)
        #expect(rig.center.ids == [CookAlert.prefix + first])
        // The Lock Screen counts the timer down, not the step the cook is reading.
        #expect(CookingGlance.make(live, now: rig.engine.now)?.stepID == first)
    }

    @Test func aTimerThatRanOutIsStartedAgainForLonger() async {
        let rig = Rig()
        rig.engine.startAlone(.stepByStep([CookingDish(document: document())]))
        await rig.engine.tap(.started, step: first)
        rig.phone.wait(700)
        #expect(rig.status(first)?.overdue == true)
        await rig.engine.restart(first, minutes: 1)
        #expect(rig.status(first)?.overdue == false && rig.status(first)?.remaining == 60)
        #expect(rig.center.ids == [CookAlert.prefix + first])
    }

    @Test func aDoubleTapCountsOnce() async {
        let rig = Rig()
        rig.alone()
        await rig.engine.tap(.started, step: first)
        await rig.engine.tap(.started, step: first)
        await rig.engine.tap(.finished, step: first)
        await rig.engine.tap(.finished, step: first)
        #expect(rig.engine.state?.events.count == 2)
    }

    @Test func alertsAskPermissionAtTheFirstTimerAndSayWhatItWasFor() async {
        let rig = Rig()
        rig.alone()
        #expect(rig.asked == 0)
        #expect(rig.center.ids.isEmpty)
        await rig.engine.tap(.started, step: first)
        #expect(rig.asked == 1)
        let request = rig.center.request(CookAlert.prefix + first)
        #expect(request?.content.title == "Time's up: Simmer the sauce")
        #expect(request?.content.body == "Pasta. Check the food.")
        #expect((request?.trigger as? UNTimeIntervalNotificationTrigger)?.timeInterval == 600)
        rig.phone.wait(100)
        rig.relaunch()
        let again = rig.center.request(CookAlert.prefix + first)?.trigger as? UNTimeIntervalNotificationTrigger
        #expect(again?.timeInterval == 500)
        await rig.engine.end()
        #expect(rig.center.ids.isEmpty)
        #expect(rig.engine.state == nil)
        rig.relaunch()
        #expect(rig.engine.state == nil)
    }

    @Test func turningV2OffSilencesTheAlertsAndKeepsTheSession() async {
        let rig = Rig()
        rig.alone()
        await rig.engine.tap(.started, step: first)
        rig.engine.turnedOff()
        #expect(rig.center.ids.isEmpty)
        #expect(rig.engine.state == nil)
        rig.phone.wait(60)
        rig.engine.restore()
        #expect(rig.status(first)?.status == .running)
        #expect(rig.center.ids == [CookAlert.prefix + first])
    }

    @Test func alertsWithNoSessionAreSweptAway() async {
        let rig = Rig()
        rig.center.seed([CookAlert.prefix + "a/s1", "clearlist.due.x"])
        await rig.engine.sweepAlerts()
        #expect(rig.center.ids == ["clearlist.due.x"])
    }

    @Test func anOldSessionIsForgotten() {
        let rig = Rig()
        rig.alone()
        rig.phone.wait(3600 + 12 * 3600)
        rig.relaunch()
        #expect(rig.engine.state == nil)
    }

    @Test func oneAccountNeverOpensAnothersSession() {
        let rig = Rig()
        rig.scope = "account-one"
        rig.relaunch()
        rig.alone()
        rig.scope = "guest"
        rig.relaunch()
        #expect(rig.engine.state == nil)
        // Signing out removed it from the disk.
        rig.scope = "account-one"
        rig.relaunch()
        #expect(rig.engine.state == nil)
    }

    @Test func withoutTimesThereIsNoScheduleButStepsStillTickOff() async {
        var doc = document()
        doc.steps[0].minutes = nil
        doc.steps[1].handsOn = nil
        let rig = Rig()
        rig.alone([CookingDish(document: doc)])
        #expect(rig.engine.state?.isScheduled == false)
        #expect(rig.engine.state?.isTimed(first) == false)
        #expect(rig.engine.state?.plan.steps.isEmpty == true)
        await rig.engine.tap(.finished, step: first)
        #expect(rig.status(first)?.status == .done)
        #expect(rig.status(second)?.status == .ready)
        #expect(rig.asked == 0)
        #expect(rig.center.ids.isEmpty)
    }

    // MARK: What may be in a plan

    @Test func noDietaryNoteIsInTheSessionsPlan() throws {
        let payload = CookPayload.make([CookingDish(document: document(dietary: true), servings: 4)])
        let text = try #require(payload.encoded())
        #expect(!text.contains("PRIVATE-ALLERGY-NOTE"))
        #expect(!text.contains("SOURCE-ALLERGEN"))
        #expect(!text.contains("dietary"))
        // The keys the server allows, and no other.
        let object = try #require(try JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any])
        #expect(Set(object.keys) == ["version", "serveAt", "equipment", "dishes", "steps"])
        #expect(Set((object["dishes"] as! [[String: Any]])[0].keys) == ["key", "title", "servings", "ingredients"])
        #expect(Set((object["steps"] as! [[String: Any]])[0].keys)
            == ["id", "dish", "text", "minutes", "handsOn", "after", "equipment"])
        #expect(payload.dishes[0].ingredients == ["400 g spaghetti"])
        #expect(CookPayload.decode(text) == payload)
    }

    @Test func noWordsSayFoodIsReadyByItself() {
        let words = [CookingText.alertBody(""), CookingText.timeUp, CookingText.allDone,
                     CookingText.ended, CookingText.noSchedule] + [CookPlan.Status.blocked, .ready, .running, .paused, .done]
            .map(CookingText.status) + [CookingText.spoken(0), CookingText.clock(0)]
        for text in words {
            for claim in ["ready", "cooked", "safe"] {
                #expect(!text.lowercased().contains(claim), "\(text)")
            }
        }
    }

    @Test func voiceOverHearsMinutesNotSeconds() {
        #expect(CookingText.spoken(599) == "about 10 minutes left")
        #expect(CookingText.spoken(541) == "about 10 minutes left")
        #expect(CookingText.spoken(59) == "under a minute left")
        #expect(CookingText.clock(605) == "10:05")
        #expect(CookingText.clock(3720) == "1:02:00")
    }

    @Test func equipmentInUseIsSaidBeforeStarting() async {
        let rig = Rig()
        var doc = document()
        doc.steps = [
            .init(id: "s1", text: "Roast.", minutes: 30, handsOn: false, after: [], equipment: ["oven"]),
            .init(id: "s2", text: "Bake.", minutes: 30, handsOn: false, after: [], equipment: ["oven"]),
        ]
        rig.alone([CookingDish(document: doc)])
        await rig.engine.tap(.started, step: "a/s1")
        let state = rig.engine.state!
        #expect(state.clashes(starting: "a/s2", live: state.live(plan: state.plan, now: rig.engine.now)) == ["oven"])
        #expect(CookingText.sharing(state.payload).count == 1)
    }

    // MARK: Together

    @Test func offlineTapsAreShownAtOnceAndSentOnceWithHowLongAgo() async throws {
        let rig = Rig()
        try await rig.together()
        rig.server.failure = .offline
        await rig.engine.tap(.started, step: first)
        #expect(rig.engine.isOffline)
        #expect(rig.status(first)?.status == .running)
        #expect(rig.center.ids == [CookAlert.prefix + first])
        rig.phone.wait(120)
        rig.server.now += 120
        rig.phone.setTime(by: 5000)
        rig.relaunch()
        #expect(rig.engine.state?.queue.count == 1)
        rig.server.failure = nil
        await rig.engine.sync()
        let taps = try #require(rig.server.sent.last)
        #expect(taps.count == 1)
        #expect(taps[0]["ago"] as? Int64 == 120)
        #expect(taps[0]["seen"] as? Int == 0)
        #expect(Set(taps[0].keys) == ["id", "kind", "step", "ago", "seen"])
        #expect(rig.engine.state?.queue.isEmpty == true)
        #expect(!rig.engine.isOffline)
        #expect(rig.status(first)?.remaining == 480)
        await rig.engine.sync()
        #expect(rig.server.sent.last?.isEmpty == true)
    }

    @Test func aLostReplyIsRetriedAndStoredOnce() async throws {
        let rig = Rig()
        try await rig.together()
        rig.server.loseReply = true
        await rig.engine.tap(.started, step: first)
        #expect(rig.engine.state?.queue.count == 1)
        await rig.engine.sync()
        #expect(rig.server.events.count == 1)
        #expect(rig.engine.state?.events.count == 1)
        #expect(rig.engine.state?.queue.isEmpty == true)
    }

    @Test func aRemovedMemberStopsWithAMessageAndSendsNothingMore() async throws {
        let rig = Rig()
        try await rig.together()
        rig.server.failure = .offline
        await rig.engine.tap(.started, step: first)
        rig.server.failure = .forbidden
        await rig.engine.sync()
        #expect(rig.engine.state == nil)
        #expect(rig.engine.notice == CookingText.removed)
        #expect(rig.center.ids.isEmpty)
        rig.relaunch()
        #expect(rig.engine.state == nil)
        #expect(rig.server.events.isEmpty)
    }

    @Test func aViewerWatchesAndSendsNothing() async throws {
        let rig = Rig()
        rig.server.live = true
        rig.server.startedAt = rig.server.now
        rig.server.plan = try #require(CookPayload.make([CookingDish(document: document())], serveAt: rig.server.now).encoded())
        rig.server.cooks = ["sam"]
        rig.server.events = [CookEvent(id: "x", kind: "started", step: first, at: rig.server.now, by: "sam", seq: 1)]
        let joined = try await rig.engine.join(project: UUID(), me: "me", names: ["sam": "Sam"], canTap: false)
        #expect(joined)
        #expect(rig.status(first)?.status == .running)
        #expect(rig.engine.state?.name("sam") == "Sam")
        await rig.engine.tap(.paused, step: first)
        #expect(rig.engine.state?.queue.isEmpty == true)
        #expect(rig.center.ids.isEmpty)
        #expect(rig.asked == 0)
    }

    @Test func becomingAViewerDropsTheQueueAndGoesOnWatching() async throws {
        let rig = Rig()
        try await rig.together()
        rig.server.failure = .readOnly
        await rig.engine.tap(.started, step: first)
        #expect(rig.engine.state?.canTap == false)
        #expect(rig.engine.state?.queue.isEmpty == true)
        #expect(rig.engine.notice != nil)
    }

    @Test func joiningARunningSessionUsesItsPlanAndTaps() async throws {
        let rig = Rig()
        let none = try await rig.engine.join(project: UUID(), me: "me", names: [:], canTap: true)
        #expect(!none)
        #expect(rig.engine.state == nil)
        try await rig.together()
        rig.server.events = [CookEvent(id: "x", kind: "started", step: first, at: rig.server.now - 30, by: "sam", seq: 1)]
        rig.server.offProject = ["sam"]
        await rig.engine.sync()
        #expect(rig.status(first)?.by == "sam")
        #expect(rig.status(first)?.remaining == 570)
        #expect(rig.engine.state?.offProject == ["sam"])
    }

    @Test func someoneElsesTimerIsNotShownOverAStepICanStart() async throws {
        let rig = Rig()
        var doc = document()
        doc.steps[1].after = []
        var payload = CookPayload.make([CookingDish(document: doc)])
        payload.serveAt = rig.phone.clock.wall + 3600
        try await rig.engine.startTogether(payload, project: UUID(), me: "me", cooks: ["me", "sam"], names: [:])
        rig.server.events = [CookEvent(id: "x", kind: "started", step: second, at: rig.server.now, by: "sam", seq: 1)]
        await rig.engine.sync()
        let state = rig.engine.state!
        #expect(state.focus(live: state.live(plan: state.plan, now: rig.engine.now), picked: nil) == first)
    }

    @Test func aSessionEndedBySomeoneElseStops() async throws {
        let rig = Rig()
        try await rig.together()
        await rig.engine.tap(.started, step: first)
        rig.server.ended = true
        await rig.engine.sync()
        #expect(rig.engine.state == nil)
        #expect(rig.engine.notice == CookingText.ended)
        #expect(rig.center.ids.isEmpty)
    }

    @Test func endingForEveryoneNeedsTheServer() async throws {
        let rig = Rig()
        try await rig.together()
        rig.server.failure = .offline
        let failed = await rig.engine.end()
        #expect(!failed)
        #expect(rig.engine.state != nil)
        rig.server.failure = nil
        let done = await rig.engine.end()
        #expect(done)
        #expect(rig.engine.state == nil)
        #expect(rig.server.ended)
    }

    // MARK: The wire

    @Test func theRequestsAreAsTheContractSays() {
        let project = UUID()
        let body = SupabaseCookingTransport.syncBody(project: project, session: nil, after: 0, events: [])
        #expect(Set(body.keys) == ["p_project", "p_session", "p_after", "p_events"])
        #expect(body["p_session"] is NSNull)
        #expect(Set(SupabaseCookingTransport.startBody(project: project, plan: "{}", cooks: []).keys)
            == ["p_project", "p_plan", "p_cooks"])
        #expect(Set(SupabaseCookingTransport.endBody(project: project, session: "s").keys) == ["p_project", "p_session"])
    }

    @Test func repliesAndRefusalsAreRead() throws {
        let data = Data(#"{"sessionId":"S","projectId":"p","now":10,"startedAt":5,"expiresAt":20,"endedAt":null,"plan":null,"cooks":[{"id":null,"onProject":false},{"id":"AB","onProject":true}],"events":[{"seq":1,"id":"E","kind":"started","step":"a:1","at":6,"by":null}]}"#.utf8)
        let reply = try #require(CookReply.decode(data))
        #expect(reply.cookIDs == ["gone-0", "ab"])
        #expect(reply.events?.first?.by == nil)
        #expect(CookReply.decode(Data(#"{"sessionId":null,"projectId":"p","now":10}"#.utf8))?.sessionId == nil)
        func refusal(_ status: Int, _ json: String) -> CookRefusal { .from(status: status, data: Data(json.utf8)) }
        #expect(refusal(403, #"{"code":"42501","hint":"forbidden"}"#) == .forbidden)
        #expect(refusal(403, #"{"code":"42501","hint":"read_only"}"#) == .readOnly)
        #expect(refusal(403, #"{"code":"42501","hint":"rate_limited"}"#) == .offline)
        #expect(refusal(404, #"{"code":"PGRST202"}"#) == .unavailable)
        #expect(refusal(400, #"{"code":"23514","hint":"not_a_cook"}"#) == .notACook)
        #expect(refusal(500, "oops") == .offline)
    }

    @Test func nextStepSaysWhatIsInHandAndAfter() async {
        let rig = Rig()
        #expect(CookingNextStepIntent.words(nil, now: 0) == "Nothing is cooking.")
        rig.alone()
        await rig.engine.tap(.started, step: first)
        let words = CookingNextStepIntent.words(rig.engine.state, now: rig.engine.now)
        #expect(words.contains("Now: Simmer the sauce."))
        #expect(words.contains("about 10 minutes left"))
        #expect(words.contains("Then: Leave it to rest."))
    }
}
