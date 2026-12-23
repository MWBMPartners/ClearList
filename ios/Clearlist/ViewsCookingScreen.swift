//
//  ViewsCookingScreen.swift
//  Clearlist
//
//  Cooking (ClearList V2; docs/clearlist-v2/ARCHITECTURE.md A6): the current step large with its buttons within reach,
//  what comes next, the timers, who has what, and every step. It reads `CookingEngine`; every change is a tap. The screen
//  stays awake while it is open. Words are OWNER REVIEW.
//
//  Identifiers: `cooking-screen`, `cooking-current`, `cooking-next`, `cooking-primary`, `cooking-secondary`,
//  `cooking-timer`, `cooking-step-<n>`, `cooking-step-menu-<n>`, `cooking-banner`, `cooking-more`, `cooking-end`,
//  `cooking-undo`.
//

import SwiftData
import SwiftUI

extension Notification.Name {
    /// The row of a shared list changed (a tap on its cooking session touches it). `object` is the list's id.
    static let cookingProjectChanged = Notification.Name("clearlist.cooking.projectChanged")
}

struct CookingScreen: View {
    /// Something else was asked for while this is cooking.
    var isAnother = false
    let ended: () -> Void

    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var typeSize
    @ObservedObject private var sync = SharedListSyncEngine.shared
    private let engine = CookingEngine.shared

    @State private var picked: String?
    @State private var confirmation: Confirmation?
    @State private var confirmEnd = false
    @State private var showServingTime = false
    @State private var servingTime = Date()
    @State private var subscribed: UUID?
    /// The plan, worked out once for the payload it came from.
    @State private var cache = PlanCache()

    private final class PlanCache {
        var key: (CookPayload, [String])?
        var plan: CookPlan.Plan?
    }

    private struct Confirmation: Identifiable {
        let id = UUID()
        let message: String
        let button: String
        let kind: CookPlan.EventKind
        let step: String
    }

    var body: some View {
        if let state = engine.state {
            let plan = plan(of: state)
            TimelineView(.periodic(from: .now, by: 1)) { _ in
                content(state, plan, state.live(plan: plan, now: engine.now))
            }
        }
    }

    private func plan(of state: CookSessionState) -> CookPlan.Plan {
        if let key = cache.key, key.0 == state.payload, key.1 == state.cooks, let plan = cache.plan { return plan }
        let plan = state.plan
        cache.key = (state.payload, state.cooks)
        cache.plan = plan
        return plan
    }

    // MARK: - Layout

    private func content(_ state: CookSessionState, _ plan: CookPlan.Plan, _ live: CookPlan.Live) -> some View {
        let theme = Theme.current
        let states = Dictionary(live.steps.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let focus = state.focus(live: live, picked: picked)
        let allDone = !live.steps.isEmpty && live.steps.allSatisfy { $0.status == .done }
        let overdue = live.steps.filter { $0.overdue && state.isTimed($0.id) }.map(\.id)
        return ScrollViewReader { scroll in
            ScrollView {
                LazyVStack(spacing: 14) {
                    Color.clear.frame(height: 0).id("top")
                    banners(state, plan, live, theme)
                    if allDone && picked == nil {
                        card(theme) {
                            Text(CookingText.allDone).appFont(size: 24, weight: .semibold).foregroundStyle(theme.text)
                        }
                        .accessibilityIdentifier("cooking-current")
                    } else if let focus, let step = state.payload.steps.first(where: { $0.id == focus }), let now = states[focus] {
                        currentCard(state, plan, step, now, theme)
                        if typeSize.isAccessibilitySize, let secondary = actions(state, step, now).secondary {
                            CookingButton(title: secondary.title) { perform(secondary, state, plan, step, now) }
                                .accessibilityIdentifier("cooking-secondary")
                        }
                        nextCard(state, plan, live, after: focus, theme)
                    }
                    undo(state, live, theme)
                    timers(state, live, except: focus, theme)
                    if state.isShared {
                        people(state, live, theme)
                        Text(CookingText.seenByAll).appFont(size: 12).foregroundStyle(theme.textSecondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    allSteps(state, plan, live, scroll, theme)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .accessibilityIdentifier("cooking-screen")
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if state.canTap, !(allDone && picked == nil), let focus,
                   let step = state.payload.steps.first(where: { $0.id == focus }), let now = states[focus] {
                    bottomBar(state, plan, step, now, theme)
                }
            }
        }
        .stage { $0
            .navigationTitle(state.isShared ? "Cooking Together" : "Cooking")
            .toolbar {
                ToolbarItem(placement: .primaryAction) { moreMenu(state, plan) }
            }
            .onChange(of: overdue) { old, new in
                // Said once, when a timer runs out.
                if !Set(new).subtracting(old).isEmpty { AccessibilityNotification.Announcement(CookingText.timeUp).post() }
            }
            .confirmationDialog(confirmation?.message ?? "", isPresented: Binding(
                get: { confirmation != nil }, set: { if !$0 { confirmation = nil } }), titleVisibility: .visible,
                presenting: confirmation) { asked in
                Button(asked.button) { tap(asked.kind, asked.step) }
                Button("Cancel", role: .cancel) {}
            }
            .confirmationDialog(state.isShared && state.canTap ? "End cooking for everyone?" : "End cooking?",
                                isPresented: $confirmEnd, titleVisibility: .visible) {
                Button(state.isShared && state.canTap ? CookingText.endForAll : CookingText.end, role: .destructive) { end() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Timers stop and their alerts are removed.")
            }
            .sheet(isPresented: $showServingTime) { servingSheet }
        }
        .stage { $0
            .alert("Cooking", isPresented: Binding(get: { engine.notice != nil }, set: { if !$0 { engine.notice = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(engine.notice ?? "")
            }
            .onAppear { keepAwake(true); follow(state) }
            .onDisappear { keepAwake(false); unfollow() }
            .task(id: state.sessionID) {
                // §16.6: about every 30 seconds while the screen is visible, besides taps, the project's row and foreground.
                while state.isShared && !Task.isCancelled {
                    await refresh()
                    try? await Task.sleep(for: .seconds(30))
                }
            }
            .onChange(of: scenePhase) { _, phase in
                guard phase == .active else { return }
                keepAwake(true)
                Task { await refresh() }
            }
            .onReceive(NotificationCenter.default.publisher(for: .cookingProjectChanged)) { note in
                if note.object as? UUID == state.projectID { Task { await refresh() } }
            }
        }
    }

    private func card(_ theme: Theme, @ViewBuilder content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 8) { content() }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            .styledCard(fill: theme.surface)
    }

    private func heading(_ text: String, _ theme: Theme) -> some View {
        Text(text).appFont(size: 13, weight: .semibold).foregroundStyle(theme.textSecondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
    }

    // MARK: - Banners

    @ViewBuilder private func banners(_ state: CookSessionState, _ plan: CookPlan.Plan, _ live: CookPlan.Live,
                                      _ theme: Theme) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if isAnother {
                banner("You're already cooking this. End it to cook something else.", "info.circle", theme)
            }
            if state.isShared && engine.isOffline {
                banner(state.canTap ? CookingText.offline : CookingText.offlineWatching, "wifi.slash", theme, warning: true)
            }
            if state.isShared && !state.canTap { banner(CookingText.watching, "eye", theme) }
            if state.isScheduled {
                Text("Serving at \(time(state.payload.serveAt))").appFont(size: 15, weight: .semibold).foregroundStyle(theme.text)
                if let late = behind(state, plan, live) {
                    banner(late, "exclamationmark.triangle", theme, warning: true)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func banner(_ text: String, _ symbol: String, _ theme: Theme, warning: Bool = false) -> some View {
        Label(text, systemImage: symbol)
            .appFont(size: 14)
            .foregroundStyle(warning ? Color.warningText : theme.textSecondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("cooking-banner")
    }

    /// What is late: the plan can't meet the serving time, or a step should have started.
    private func behind(_ state: CookSessionState, _ plan: CookPlan.Plan, _ live: CookPlan.Live) -> String? {
        if plan.lateBy > 0 { return "The plan ends \(CookingText.duration(plan.lateBy)) after the serving time." }
        let count = live.steps.filter(\.lateToStart).count
        guard count > 0 else { return nil }
        return count == 1 ? "1 step was due to start by now." : "\(count) steps were due to start by now."
    }

    // MARK: - Current and next

    private func currentCard(_ state: CookSessionState, _ plan: CookPlan.Plan, _ step: CookPayload.Step,
                             _ now: CookPlan.StepState, _ theme: Theme) -> some View {
        card(theme) {
            if state.payload.dishes.count > 1 {
                Text(state.payload.dishTitle(step.dish)).appFont(size: 14, weight: .semibold).foregroundStyle(theme.accent)
            }
            Text(step.text).appFont(size: 26, weight: .semibold, relativeTo: .title2).foregroundStyle(theme.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("cooking-current")
            if state.isTimed(step.id), now.status == .running || now.status == .paused {
                timer(now, size: 48, theme)
            }
            Text(detail(state, plan, step, now)).appFont(size: 14).foregroundStyle(theme.textSecondary)
        }
        .accessibilityElement(children: .contain)
    }

    private func timer(_ now: CookPlan.StepState, size: CGFloat, _ theme: Theme) -> some View {
        let remaining = now.remaining ?? 0
        return VStack(alignment: .leading, spacing: 2) {
            if now.overdue {
                Label(CookingText.timeUp, systemImage: "bell.fill")
                    .appFont(size: max(17, size / 2), weight: .semibold)
                    .foregroundStyle(Color.warningText)
            } else {
                Text(CookingText.clock(remaining))
                    .appNumberFont(size: size, weight: .semibold, relativeTo: .title)
                    .monospacedDigit()
                    .foregroundStyle(now.status == .paused ? theme.textSecondary : theme.text)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                    .accessibilityLabel(now.status == .paused ? "Timer paused, \(CookingText.spoken(remaining))"
                        : "Timer, \(CookingText.spoken(remaining))")
                    .accessibilityAddTraits(.updatesFrequently)
                    .accessibilityIdentifier("cooking-timer")
            }
        }
    }

    private func detail(_ state: CookSessionState, _ plan: CookPlan.Plan, _ step: CookPayload.Step,
                        _ now: CookPlan.StepState) -> String {
        var parts = [CookingText.status(now.status)]
        if let minutes = step.minutes { parts.append(CookingText.duration(Int64(minutes) * 60)) }
        if step.handsOn == false { parts.append("Waiting") }
        if !step.equipment.isEmpty { parts.append(Set(step.equipment).sorted().joined(separator: ", ")) }
        if let who = owner(state, plan, step, now) { parts.append(who) }
        return parts.joined(separator: " · ")
    }

    /// Who has a step, in a shared session.
    private func owner(_ state: CookSessionState, _ plan: CookPlan.Plan, _ step: CookPayload.Step,
                       _ now: CookPlan.StepState) -> String? {
        guard state.isShared else { return nil }
        switch now.status {
        case .done: return "By \(state.name(now.by))"
        case .running, .paused: return now.by == state.me ? "Yours" : "\(state.name(now.by)) has it"
        case .ready, .blocked:
            guard let cook = plan.steps.first(where: { $0.id == step.id })?.cook else { return nil }
            return cook == state.me ? "Suggested for you" : "Suggested for \(state.name(cook))"
        }
    }

    @ViewBuilder private func nextCard(_ state: CookSessionState, _ plan: CookPlan.Plan, _ live: CookPlan.Live,
                                       after: String, _ theme: Theme) -> some View {
        if let id = state.upNext(after: after, live: live, plan: plan), let step = state.payload.steps.first(where: { $0.id == id }) {
            card(theme) {
                heading("Next", theme)
                Text(step.text).appFont(size: 17).foregroundStyle(theme.text)
                if state.isScheduled, let start = plan.steps.first(where: { $0.id == id })?.start {
                    Text("Planned for \(time(start))").appFont(size: 13).foregroundStyle(theme.textSecondary)
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("cooking-next")
        }
    }

    // MARK: - Actions

    private struct Action {
        let title: String
        let kind: CookPlan.EventKind
    }

    private func actions(_ state: CookSessionState, _ step: CookPayload.Step, _ now: CookPlan.StepState)
        -> (primary: Action?, secondary: Action?) {
        guard state.canTap else { return (nil, nil) }
        let done = Action(title: CookingText.done, kind: .finished)
        let timed = state.isTimed(step.id)
        switch now.status {
        case .ready, .blocked:
            // Without a schedule, a step with no time is just ticked off.
            guard timed else { return (done, nil) }
            let title = now.status == .blocked ? CookingText.startAnyway : CookingText.startStep
            return (Action(title: title, kind: .started), done)
        case .running: return (done, timed ? Action(title: CookingText.pause, kind: .paused) : nil)
        case .paused: return (Action(title: CookingText.resume, kind: .resumed), done)
        case .done: return (nil, Action(title: CookingText.notDone, kind: .reopened))
        }
    }

    private func bottomBar(_ state: CookSessionState, _ plan: CookPlan.Plan, _ step: CookPayload.Step,
                           _ now: CookPlan.StepState, _ theme: Theme) -> some View {
        let actions = actions(state, step, now)
        // At the largest sizes only the main button is pinned, so the step stays in view.
        let pinned = actions.primary ?? actions.secondary
        return HStack(spacing: 10) {
            if !typeSize.isAccessibilitySize, actions.primary != nil, let secondary = actions.secondary {
                CookingButton(title: secondary.title) { perform(secondary, state, plan, step, now) }
                    .accessibilityIdentifier("cooking-secondary")
            }
            if let pinned {
                CookingButton(title: pinned.title, isPrimary: true) { perform(pinned, state, plan, step, now) }
                    .accessibilityIdentifier("cooking-primary")
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .frame(maxWidth: 720)
        .frame(maxWidth: .infinity)
        .background(theme.canvas)
    }

    /// Asks first when the tap takes over someone else's step, or starts on equipment that is in use.
    private func perform(_ action: Action, _ state: CookSessionState, _ plan: CookPlan.Plan, _ step: CookPayload.Step,
                         _ now: CookPlan.StepState) {
        let other: String? = {
            guard state.isShared else { return nil }
            switch now.status {
            case .running, .paused, .done: return now.by == state.me ? nil : now.by
            case .ready, .blocked:
                let cook = plan.steps.first { $0.id == step.id }?.cook
                return cook == state.me ? nil : cook
            }
        }()
        var question: String?
        if let other {
            let name = state.name(other)
            question = switch now.status {
            case .ready, .blocked: "This was suggested for \(name). Take it on?"
            case .done: "\(name) marked this done. Mark it not done?"
            default: "\(name) has this step. Change it?"
            }
        }
        if action.kind == .started {
            let clashes = state.clashes(starting: step.id, live: state.live(plan: plan, now: engine.now))
            if !clashes.isEmpty {
                let warning = "The \(clashes.joined(separator: " and ")) is already in use."
                question = question.map { "\(warning) \($0)" } ?? "\(warning) Start anyway?"
            }
        }
        if let question {
            confirmation = Confirmation(message: question, button: action.title, kind: action.kind, step: step.id)
        } else {
            tap(action.kind, step.id)
        }
    }

    private func tap(_ kind: CookPlan.EventKind, _ step: String) {
        picked = nil
        Task { await engine.tap(kind, step: step) }
    }

    /// Takes back the last "done" this person tapped.
    @ViewBuilder private func undo(_ state: CookSessionState, _ live: CookPlan.Live, _ theme: Theme) -> some View {
        let last = state.allEvents.filter { $0.by == state.me && ($0.kind == .finished || $0.kind == .reopened) }
            .max { $0.at < $1.at }
        if state.canTap, let last, last.kind == .finished, live.steps.first(where: { $0.id == last.step })?.status == .done,
           let step = state.payload.steps.first(where: { $0.id == last.step }) {
            Button {
                tap(.reopened, step.id)
            } label: {
                Label("Undo Done: \(step.text)", systemImage: "arrow.uturn.backward")
                    .appFont(size: 14).lineLimit(2).multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .foregroundStyle(theme.accent)
            .accessibilityIdentifier("cooking-undo")
        }
    }

    // MARK: - Timers, people and steps

    @ViewBuilder private func timers(_ state: CookSessionState, _ live: CookPlan.Live, except: String?, _ theme: Theme) -> some View {
        let others = live.steps.filter { ($0.status == .running || $0.status == .paused) && $0.id != except && state.isTimed($0.id) }
        if !others.isEmpty {
            heading("Timers", theme)
            ForEach(others, id: \.id) { now in
                if let step = state.payload.steps.first(where: { $0.id == now.id }) {
                    Button { picked = now.id } label: {
                        card(theme) {
                            Text(step.text).appFont(size: 15).foregroundStyle(theme.text).lineLimit(2)
                                .multilineTextAlignment(.leading)
                            timer(now, size: 28, theme)
                            if now.status == .paused { Text("Paused").appFont(size: 13).foregroundStyle(theme.textSecondary) }
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Shows this step")
                }
            }
        }
    }

    private func people(_ state: CookSessionState, _ live: CookPlan.Live, _ theme: Theme) -> some View {
        let text = Dictionary(state.payload.steps.map { ($0.id, $0.text) }, uniquingKeysWith: { a, _ in a })
        return VStack(spacing: 8) {
            heading("Everyone", theme)
            card(theme) {
                ForEach(live.cooks, id: \.id) { cook in
                    let gone = state.offProject.contains(cook.id) || cook.id.hasPrefix("gone-")
                    let done = live.steps.filter { $0.status == .done && $0.by == cook.id }.count
                    VStack(alignment: .leading, spacing: 2) {
                        Text(state.name(cook.id)).appFont(size: 15, weight: .semibold).foregroundStyle(theme.text)
                        Text([gone ? "Left the project" : cook.current.flatMap { text[$0] }.map { "Doing: \($0)" }
                                ?? cook.next.flatMap { text[$0] }.map { "Next: \($0)" } ?? "Nothing in hand",
                              "\(done) done"].joined(separator: " · "))
                            .appFont(size: 13).foregroundStyle(theme.textSecondary).lineLimit(3)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
    }

    private func allSteps(_ state: CookSessionState, _ plan: CookPlan.Plan, _ live: CookPlan.Live, _ scroll: ScrollViewProxy,
                          _ theme: Theme) -> some View {
        let done = live.steps.filter { $0.status == .done }.count
        let states = Dictionary(live.steps.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        return VStack(spacing: 8) {
            heading("All steps · \(done) of \(live.steps.count) done", theme)
            VStack(spacing: 0) {
                ForEach(Array(state.payload.steps.enumerated()), id: \.element.id) { number, step in
                    if let now = states[step.id] {
                        if number > 0 { Divider().overlay(theme.separator) }
                        stepRow(state, plan, step, now, number, scroll, theme)
                    }
                }
            }
            .padding(.horizontal, 12)
            .styledCard(fill: theme.surface)
        }
    }

    private func stepRow(_ state: CookSessionState, _ plan: CookPlan.Plan, _ step: CookPayload.Step, _ now: CookPlan.StepState,
                         _ number: Int, _ scroll: ScrollViewProxy, _ theme: Theme) -> some View {
        let actions = actions(state, step, now)
        return HStack(spacing: 8) {
            Button {
                picked = step.id
                scroll.scrollTo("top", anchor: .top)
            } label: {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: symbol(now.status))
                        .foregroundStyle(now.status == .done ? theme.accent : theme.textSecondary)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(step.text).appFont(size: 15).foregroundStyle(theme.text).multilineTextAlignment(.leading)
                        Text(detail(state, plan, step, now)).appFont(size: 12).foregroundStyle(theme.textSecondary)
                            .multilineTextAlignment(.leading)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .padding(.vertical, 8)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("cooking-step-\(number)")
            if state.canTap {
                Menu {
                    ForEach([actions.primary, actions.secondary].compactMap { $0 }, id: \.title) { action in
                        Button(action.title) { perform(action, state, plan, step, now) }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle").foregroundStyle(theme.accent).frame(width: 44, height: 44)
                }
                .accessibilityLabel("Actions for step \(number + 1)")
                .accessibilityIdentifier("cooking-step-menu-\(number)")
            }
        }
    }

    private func symbol(_ status: CookPlan.Status) -> String {
        switch status {
        case .done: "checkmark.circle.fill"
        case .running: "timer"
        case .paused: "pause.circle"
        case .ready: "circle"
        case .blocked: "circle.dotted"
        }
    }

    // MARK: - Menu and sheets

    private func moreMenu(_ state: CookSessionState, _ plan: CookPlan.Plan) -> some View {
        Menu {
            if state.isScheduled && !state.isShared {
                Button {
                    servingTime = Date(timeIntervalSince1970: TimeInterval(state.payload.serveAt))
                    showServingTime = true
                } label: { Label("Serving Time…", systemImage: "clock") }
            }
            if picked != nil {
                Button { picked = nil } label: { Label("Show My Current Step", systemImage: "arrow.up.to.line") }
            }
            if state.canTap {
                Button(role: .destructive) { confirmEnd = true } label: {
                    Label(state.isShared ? CookingText.endForAll : CookingText.end, systemImage: "xmark.circle")
                }
                .accessibilityIdentifier("cooking-end")
            }
            if state.isShared {
                Button { engine.leave(); ended() } label: { Label("Stop on This Phone", systemImage: "iphone.slash") }
            }
        } label: {
            Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("More options")
        .accessibilityIdentifier("cooking-more")
    }

    private var servingSheet: some View {
        NavigationStack {
            Form {
                DatePicker("Serve at", selection: $servingTime, in: Date().addingTimeInterval(-86_400)...Date().addingTimeInterval(6 * 86_400))
                    .styledRow()
            }
            .styledList()
            .navigationTitle("Serving Time")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { showServingTime = false } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Set") {
                        engine.setServingTime(Int64(servingTime.timeIntervalSince1970))
                        showServingTime = false
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .appStyled()
    }

    private func end() {
        Task { if await engine.end() { ended() } }
    }

    // MARK: - Following

    private func refresh() async {
        guard let state = engine.state, let id = state.projectID else { return }
        if let list = list(id) {
            engine.update(names: CookingPeople.names(of: list), canTap: !list.isSharedViewer)
        }
        await engine.sync()
    }

    private func list(_ id: UUID) -> ClearList? {
        (try? modelContext.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id })))?.first
    }

    /// The list's own realtime channel, as its screen holds it.
    private func follow(_ state: CookSessionState) {
        guard subscribed == nil, let id = state.projectID, let list = list(id), list.isSharedRemotely else { return }
        sync.subscribe(to: list)
        subscribed = id
        Task { try? await sync.refreshMembers(listID: id) }
    }

    private func unfollow() {
        if let id = subscribed { sync.unsubscribe(from: id) }
        subscribed = nil
    }

    private func keepAwake(_ awake: Bool) {
        #if canImport(UIKit)
        UIApplication.shared.isIdleTimerDisabled = awake
        #endif
    }

    private func time(_ seconds: Int64) -> String {
        Date(timeIntervalSince1970: TimeInterval(seconds)).formatted(date: .omitted, time: .shortened)
    }
}
