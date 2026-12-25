//
//  ViewsCookingSteps.swift
//  Clearlist
//
//  Cooking alone, one step at a time (the owner, 25 December 2026): the step large, its timer already set to the
//  recipe's time, and the way back and on at the foot. A timer goes on when the cook moves to another step, and is then
//  held at the top by name until it is dealt with. Words are OWNER REVIEW.
//
//  Identifiers: `cooking-screen`, `cooking-current`, `cooking-timer`, `cooking-timer-button`, `cooking-minus`,
//  `cooking-plus`, `cooking-time-<minutes>`, `cooking-add-timer`, `cooking-strip-<n>`, `cooking-strip-done-<n>`,
//  `cooking-step-<n>`, `cooking-dish-<key>`, `cooking-back`, `cooking-forward`, `cooking-more`, `cooking-end`,
//  `cooking-set-time`.
//

import SwiftUI

struct CookingSteps: View {
    /// Something else was asked for while this is cooking.
    var isAnother = false
    /// Leaves for a schedule that ends at a serving time; nil where there is nothing to plan from.
    var schedule: (() -> Void)?
    let ended: () -> Void

    private let engine = CookingEngine.shared
    @State private var confirmEnd = false
    @State private var confirmFinish = false
    @Environment(\.dynamicTypeSize) private var typeSize

    /// A step, where it stands, and its place in the recipe.
    private struct Row: Identifiable {
        let index: Int
        let step: CookPayload.Step
        let now: CookPlan.StepState
        var id: String { step.id }
        /// Still to come: running, or paused with time left.
        var isTiming: Bool { step.minutes != nil && !now.overdue && (now.status == .running || now.status == .paused) }
        var isUp: Bool { step.minutes != nil && now.overdue }
        var name: String { CookingText.label(step.text, minutes: step.minutes) }
    }

    var body: some View {
        if let state = engine.state {
            TimelineView(.periodic(from: .now, by: 1)) { _ in
                let live = state.live(plan: state.plan, now: engine.now)
                let rows = zip(state.payload.steps, live.steps).enumerated().map { Row(index: $0, step: $1.0, now: $1.1) }
                let shown = state.focus(live: live, picked: nil)
                if let row = rows.first(where: { $0.id == shown }) ?? rows.last { page(row, rows, state) }
            }
            .modifier(KeepsAwake())
        }
    }

    // MARK: - The page

    private func page(_ row: Row, _ rows: [Row], _ state: CookSessionState) -> some View {
        let theme = Theme.current
        let dish = state.payload.dishTitle(row.step.dish)
        let others = rows.filter { $0.id != row.id && ($0.isTiming || $0.isUp) }
            .sorted { $0.isUp != $1.isUp ? $0.isUp : ($0.now.remaining ?? 0) < ($1.now.remaining ?? 0) }
        return ScrollViewReader { scroll in
            PageScroll {
                VStack(alignment: .leading, spacing: 12) {
                    if isAnother { PageNote("You're already cooking this. End it to cook something else.") }
                    if state.payload.dishes.count > 1 { dishes(row, rows, state) }
                    progress(row.index, of: rows.count, theme)
                    ForEach(others) { strip($0, theme) }
                }
                .id("top")
                current(row, state, theme)
                if row.index + 1 < rows.count { next(rows.dropFirst(row.index + 1), row, state, theme) }
            }
            .onChange(of: row.id) { scroll.scrollTo("top", anchor: .top) }
        }
        .accessibilityIdentifier("cooking-screen")
        .environment(\.pageHex, RecipeHue.hex(dish))
        .stage { $0
            .pageFoot { foot(row, rows) }
            .navigationTitle(dish.isEmpty ? "Cooking" : dish)
            .toolbar { ToolbarItem(placement: .primaryAction) { menu } }
            .onChange(of: rows.filter(\.isUp).map(\.id)) { old, new in
                // Said once, when a timer runs out, by what it was for.
                for up in rows where new.contains(up.id) && !old.contains(up.id) {
                    AccessibilityNotification.Announcement("Time's up: \(up.name)").post()
                }
            }
            .sensoryFeedback(.warning, trigger: rows.filter(\.isUp).count) { $1 > $0 }
            .confirmationDialog("End cooking?", isPresented: $confirmEnd, titleVisibility: .visible) {
                Button(CookingText.end, role: .destructive) { finish(nil) }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Timers stop and their alerts are removed.")
            }
            .alert("A timer is still running", isPresented: $confirmFinish) {
                Button("Finish Anyway", role: .destructive) { finish(nil) }
                Button("Keep Cooking", role: .cancel) {}
            } message: {
                Text(rows.filter(\.isTiming).map { "\($0.name): \(CookingText.clock($0.now.remaining ?? 0)) left" }.joined(separator: "\n"))
            }
        }
    }

    private var menu: some View {
        Menu {
            if let schedule {
                Button(action: schedule) { Label("Cook for a Set Time…", systemImage: "clock") }.accessibilityIdentifier("cooking-set-time")
            }
            Button(role: .destructive) { confirmEnd = true } label: { Label(CookingText.end, systemImage: "xmark.circle") }
                .accessibilityIdentifier("cooking-end")
        } label: { BarIcon("More options", systemImage: "ellipsis") }
            .accessibilityLabel("More options")
            .accessibilityIdentifier("cooking-more")
    }

    private func progress(_ index: Int, of count: Int, _ theme: Theme) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Step \(index + 1) of \(count)").appNumberFont(size: theme.noteSize, weight: .medium).foregroundStyle(theme.textSecondary)
            if count > 12 {
                StyleProgressBar(progress: Double(index + 1) / Double(count), color: colors.fill)
            } else {
                HStack(spacing: 4) {
                    ForEach(0..<count, id: \.self) { step in
                        RoundedRectangle(cornerRadius: theme.style == .ledger ? 0 : 2).fill(step <= index ? colors.fill : theme.track)
                            .frame(height: theme.style == .ledger ? 2 : 4)
                    }
                }
                .accessibilityHidden(true)
            }
        }
    }

    /// The colours of the dish on screen.
    private var colors: PageColors {
        guard let payload = engine.state?.payload else { return PageColors(nil) }
        let step = payload.steps.first { $0.id == engine.state?.shown } ?? payload.steps.first
        return PageColors(RecipeHue.hex(payload.dishTitle(step?.dish ?? "")))
    }

    /// One for each dish, to go to what is left of it.
    private func dishes(_ row: Row, _ rows: [Row], _ state: CookSessionState) -> some View {
        PageChips(choices: state.payload.dishes.map(\.key), title: state.payload.dishTitle, identifier: { "cooking-dish-\($0)" },
                  chosen: Binding(get: { row.step.dish }, set: { key in
            let own = rows.filter { $0.step.dish == key }
            if let open = own.first(where: { $0.now.status != .done }) ?? own.first { engine.show(open.id) }
        }))
    }

    // MARK: - Other steps' timers

    /// A timer the cook has moved on from: what it is for, and how long is left.
    private func strip(_ row: Row, _ theme: Theme) -> some View {
        let shape = RoundedRectangle(cornerRadius: min(theme.cardRadius, 14), style: .continuous)
        let ink = row.isUp ? colors.onFill : theme.text
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 10))
        return layout {
            Button { engine.show(row.id) } label: {
                layout {
                    Image(systemName: row.isUp ? "bell.fill" : row.now.status == .paused ? "pause.fill" : "timer")
                        .foregroundStyle(row.isUp ? ink : colors.accent).accessibilityHidden(true)
                    Text(row.name).appFont(size: 15, weight: .medium).multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Text(row.isUp ? "Time's up" : CookingText.clock(row.now.remaining ?? 0)).appNumberFont(size: 16, weight: .semibold)
                        .monospacedDigit().fixedSize()
                }
                .foregroundStyle(ink)
                .padding(.vertical, 8)
                .frame(minHeight: 48)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(row.isUp ? "Time's up: \(row.name)" : "\(row.name), \(row.now.status == .paused ? "paused, " : "")\(CookingText.spoken(row.now.remaining ?? 0))")
            .accessibilityHint("Shows this step")
            .accessibilityAddTraits(.isButton)
            .accessibilityIdentifier("cooking-strip-\(row.index)")
            if row.isUp {
                Button { tap(.finished, row) } label: {
                    Text(CookingText.done).appFont(size: 15, weight: .semibold).foregroundStyle(ink)
                        .frame(minWidth: 52, minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Done: \(row.name)")
                .accessibilityIdentifier("cooking-strip-done-\(row.index)")
            }
        }
        .padding(.horizontal, 14)
        .background(row.isUp ? colors.fill : theme.style == .ledger ? theme.surface : theme.cardFill, in: shape)
        .overlay { if !row.isUp { shape.strokeBorder(theme.style == .ledger ? theme.rule : theme.separator, lineWidth: 1) } }
    }

    // MARK: - The step

    private func current(_ row: Row, _ state: CookSessionState, _ theme: Theme) -> some View {
        let shape = RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
        return VStack(alignment: .leading, spacing: 18) {
            Text(row.step.text)
                .appFont(size: theme.style == .compact ? 20 : 26, weight: theme.style == .ledger ? .regular : .bold, relativeTo: .title2)
                .foregroundStyle(theme.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("cooking-current")
            if !row.step.equipment.isEmpty { PageNote(Set(row.step.equipment).sorted().joined(separator: ", ")) }
            if let minutes = row.step.minutes {
                face(row, minutes, theme)
                times(row, minutes)
                controls(row, minutes, state)
            } else {
                Button { engine.setTimer(row.id, minutes: 5) } label: { PageActionLabel(title: "Add a Timer", symbol: "timer") }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("cooking-add-timer")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(theme.style == .ledger ? 0 : theme.style == .compact ? 14 : 20)
        .background(theme.style == .tint ? colors.wash : theme.style == .ledger ? .clear : theme.style == .compact ? theme.field : theme.surface, in: shape)
    }

    /// The timer, each style's way: Native's ring, Ledger's big light figures, a bar under the others.
    @ViewBuilder private func face(_ row: Row, _ minutes: Int, _ theme: Theme) -> some View {
        let total = Double(minutes) * 60
        let left = row.now.status == .running || row.now.status == .paused ? max(0, row.now.remaining ?? 0) : Int64(minutes) * 60
        let share = total > 0 ? min(1, Double(left) / total) : 0
        let ink = row.isUp ? Color.warningText : row.now.status == .paused ? theme.textSecondary : theme.style == .tint ? colors.accent : theme.text
        let figures = Text(row.isUp ? "Time's up" : CookingText.clock(left))
            .monospacedDigit().lineLimit(1).minimumScaleFactor(0.4).foregroundStyle(ink)
            .contentTransition(.numericText(countsDown: true))
            .accessibilityLabel(row.isUp ? CookingText.timeUp : row.now.status == .paused ? "Timer paused, \(CookingText.spoken(left))"
                : row.now.status == .running ? "Timer, \(CookingText.spoken(left))" : "Timer, \(CookingText.duration(left)), not started")
            .accessibilityAddTraits(.updatesFrequently)
            .accessibilityIdentifier("cooking-timer")
        switch theme.style {
        case .native:
            ZStack {
                Circle().stroke(theme.track, lineWidth: 11)
                Circle().trim(from: 0, to: share).stroke(colors.fill, style: StrokeStyle(lineWidth: 11, lineCap: .round)).rotationEffect(.degrees(-90))
                figures.font(.appNumber(size: row.isUp ? 30 : 46, weight: .bold)).padding(.horizontal, 22)
            }
            .frame(width: 200, height: 200)
            .frame(maxWidth: .infinity)
        case .ledger:
            VStack(alignment: .leading, spacing: 6) {
                figures.font(.app(size: row.isUp ? 52 : 92, weight: .light))
                StyleProgressBar(progress: share, color: colors.fill, height: 3)
            }
        case .tint, .soft, .compact:
            VStack(alignment: .leading, spacing: 10) {
                figures.font(.appNumber(size: row.isUp ? 44 : theme.style == .compact ? 52 : 72, weight: theme.style == .compact ? .medium : .bold))
                StyleProgressBar(progress: share, color: colors.fill, height: theme.style == .compact ? 4 : 8)
            }
        }
    }

    /// A step that gives more than one time: each is a timer.
    @ViewBuilder private func times(_ row: Row, _ minutes: Int) -> some View {
        let times = CookPayload.timers(row.step.text)
        if times.count > 1 {
            PageChips(choices: times, title: RecipeLineText.time, identifier: { "cooking-time-\($0)" }, chosen: Binding(get: { minutes }, set: { chosen in
                if row.now.status == .ready || row.now.status == .blocked { engine.setTimer(row.id, minutes: chosen) } else {
                    Task { await engine.restart(row.id, minutes: chosen) }
                }
            }))
        }
    }

    @ViewBuilder private func controls(_ row: Row, _ minutes: Int, _ state: CookSessionState) -> some View {
        if row.isUp {
            HStack(spacing: 10) {
                TimerButton(title: "1 More Minute", identifier: "cooking-plus") { Task { await engine.restart(row.id, minutes: 1) } }
                TimerButton(title: CookingText.done, isMain: true, identifier: "cooking-timer-button") { tap(.finished, row) }
            }
        } else {
            HStack(spacing: 10) {
                let less = state.timer(row.now, changedBy: -1)
                TimerButton(title: "−1", isNarrow: true, identifier: "cooking-minus") { engine.setTimer(row.id, minutes: less) }
                    .disabled(less == minutes)
                    .accessibilityLabel("One minute less")
                switch row.now.status {
                case .running:
                    TimerButton(title: CookingText.pause, isMain: true, identifier: "cooking-timer-button") { tap(.paused, row) }
                case .paused:
                    TimerButton(title: CookingText.resume, isMain: true, identifier: "cooking-timer-button") { tap(.resumed, row) }
                case .ready, .blocked, .done:
                    TimerButton(title: "Start \(RecipeLineText.time(minutes).replacing("min", with: "Min")) Timer", isMain: true,
                                identifier: "cooking-timer-button") {
                        if row.now.status == .done { Task { await engine.restart(row.id, minutes: minutes) } } else { tap(.started, row) }
                    }
                }
                TimerButton(title: "+1", isNarrow: true, identifier: "cooking-plus") {
                    engine.setTimer(row.id, minutes: state.timer(row.now, changedBy: 1))
                }
                .accessibilityLabel("One minute more")
            }
        }
    }

    private struct TimerButton: View {
        let title: String
        var isMain = false
        var isNarrow = false
        let identifier: String
        let action: () -> Void
        @Environment(\.pageHex) private var hex
        @Environment(\.isEnabled) private var isEnabled

        var body: some View {
            let theme = Theme.current
            let colors = PageColors(hex)
            // Where the card is itself coloured, only a solid button stands out on it.
            let isSolid = isMain && (theme.style == .tint || theme.style == .compact)
            let shape = RoundedRectangle(cornerRadius: theme.fieldRadius, style: .continuous)
            Button(action: action) {
                Text(title).appFont(size: 16, weight: .semibold).multilineTextAlignment(.center)
                    .foregroundStyle(isSolid ? colors.onFill : isMain ? colors.onTag : theme.text)
                    .padding(.horizontal, 10)
                    .frame(minWidth: 54, maxWidth: isNarrow ? nil : .infinity, minHeight: 50)
                    .background(isSolid ? colors.fill : isMain ? colors.tag : theme.surface, in: shape)
                    .overlay { if !isMain { shape.strokeBorder(theme.style == .ledger ? theme.rule : theme.separator, lineWidth: 1) } }
                    .contentShape(shape)
                    .opacity(isEnabled ? 1 : 0.4)
            }
            .buttonStyle(.tactile)
            .buttonRepeatBehavior(isNarrow ? .enabled : .disabled)
            .accessibilityIdentifier(identifier)
        }
    }

    // MARK: - What follows

    private func next(_ rows: ArraySlice<Row>, _ current: Row, _ state: CookSessionState, _ theme: Theme) -> some View {
        PageSection("Next") {
            ForEach(Array(rows)) { row in
                Button { engine.show(row.id) } label: {
                    PageRow(title: row.step.text, detail: row.step.dish == current.step.dish ? nil : state.payload.dishTitle(row.step.dish), isProse: true) {
                        Text("\(row.index + 1)").appNumberFont(size: 15, weight: .semibold).foregroundStyle(theme.textSecondary)
                            .frame(minWidth: 20, alignment: .leading)
                    } trailing: {
                        if row.now.status == .done {
                            Image(systemName: "checkmark").appFont(size: 14, weight: .semibold).foregroundStyle(colors.accent).accessibilityLabel("Done")
                        } else if let minutes = row.step.minutes {
                            Text(RecipeLineText.time(minutes)).appNumberFont(size: 13).foregroundStyle(theme.textSecondary)
                        }
                    }
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("cooking-step-\(row.index)")
            }
        }
    }

    // MARK: - Going on

    private func foot(_ row: Row, _ rows: [Row]) -> some View {
        HStack(spacing: 10) {
            if row.index > 0 {
                PageButton(title: "Back") { engine.show(rows[row.index - 1].id) }
                    .frame(maxWidth: typeSize.isAccessibilitySize ? nil : 110)
                    .accessibilityIdentifier("cooking-back")
            }
            PageButton(title: row.index + 1 < rows.count ? "Next Step" : "Finish", isPrimary: true) { forward(row, rows) }
                .accessibilityIdentifier("cooking-forward")
        }
    }

    /// On to the next step. A timer still to come goes on; anything else is done with.
    private func forward(_ row: Row, _ rows: [Row]) {
        if row.index + 1 < rows.count {
            engine.show(rows[row.index + 1].id)
            if !row.isTiming { tap(.finished, row) }
        } else if rows.contains(where: \.isTiming) {
            confirmFinish = true
        } else {
            finish(row)
        }
    }

    private func tap(_ kind: CookPlan.EventKind, _ row: Row) { Task { await engine.tap(kind, step: row.id) } }

    private func finish(_ last: Row?) {
        Task {
            if let last { await engine.tap(.finished, step: last.id) }
            if await engine.end() { ended() }
        }
    }
}

/// The phone stays awake while cooking is on screen.
struct KeepsAwake: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase

    func body(content: Content) -> some View {
        content
            .onAppear { keep(true) }
            .onDisappear { keep(false) }
            .onChange(of: scenePhase) { if scenePhase == .active { keep(true) } }
    }

    private func keep(_ awake: Bool) {
        #if canImport(UIKit)
        UIApplication.shared.isIdleTimerDisabled = awake
        #endif
    }
}
