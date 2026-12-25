//
//  ViewsCookingEntry.swift
//  Clearlist
//
//  The way into cooking (ClearList V2; BRIEF §2.7). The recipe page and the plan page open it with
//  `.cookingCover($request)`; V2 only, which is the caller's to check. It shows what is already being cooked, joins the
//  project's running session, offers the person's recipes, or goes straight to the first step. Cooking together, or for a
//  set time, is planned first. Words are OWNER REVIEW.
//
//  Identifiers: `cooking-close`, `cooking-choose-<title>`, `cooking-serve-at`, `cooking-start`, `cooking-minutes-<n>`,
//  `cooking-hands-<n>`, `cooking-suggest-<n>`, `cooking-bar`.
//

import SwiftData
import SwiftUI

/// What to open cooking with. No dishes: carry on, join the project's session, or choose a recipe.
struct CookingRequest: Identifiable {
    let id = UUID()
    var dishes: [CookingDish] = []
    /// The project being cooked for. A shared one is cooked together.
    var plan: ClearList? = nil
    /// To be ready at a time, so a schedule comes first.
    var atSetTime = false
}

extension CookingDish {
    /// A saved recipe: its structured form, else what V1 holds as text.
    init?(recipe: Recipe, servings: Int? = nil) {
        func lines(_ json: String) -> [String] {
            (try? JSONDecoder().decode([String].self, from: Data(json.utf8))) ?? []
        }
        let stored = recipe.documentJSON.flatMap(RecipeDocument.decode)
        let plain = RecipeDocument.Plain(title: recipe.name, sourceURL: recipe.sourceURL, imageURL: recipe.imageURL,
                                         servings: recipe.servings, prepTime: recipe.prepTime, cookTime: recipe.cookTime,
                                         ingredients: lines(recipe.ingredientsJSON),
                                         instructions: lines(recipe.instructionsJSON))
        guard let document = stored ?? RecipeDocument.from(plain) else { return nil }
        self.init(document: document, servings: servings)
    }
}

extension View {
    func cookingCover(_ request: Binding<CookingRequest?>) -> some View {
        #if canImport(UIKit)
        fullScreenCover(item: request) { CookingEntry(request: $0).appStyled() }
        #else
        sheet(item: request) { CookingEntry(request: $0).appStyled() }
        #endif
    }
}

struct CookingEntry: View {
    let request: CookingRequest

    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var sync = SharedListSyncEngine.shared
    @ObservedObject private var supabase = SupabaseManager.shared
    private let engine = CookingEngine.shared

    /// Asked for from the first step's menu.
    @State private var isPlanning = false
    @State private var isJoining = false
    @State private var errorText: String?

    /// The project, when it is one several people cook from.
    private var shared: ClearList? {
        guard let plan = request.plan, plan.isSharedRemotely, plan.shareRole != "revoked", supabase.isAuthenticated
        else { return nil }
        return plan
    }

    /// Something else is already cooking than what was asked for.
    private var isAnother: Bool {
        guard let state = engine.state, !request.dishes.isEmpty else { return false }
        return state.payload.dishes.map(\.title) != request.dishes.prefix(CookPayload.maxDishes).map(\.document.title)
    }

    var body: some View {
        NavigationStack {
            content
                .styledCanvas()
                .inlineTitle()
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { close() }.accessibilityIdentifier("cooking-close")
                    }
                }
        }
        .task { await open() }
    }

    @ViewBuilder private var content: some View {
        if let state = engine.state {
            // Read now: once it has ended there is nothing to compare with.
            let another = isAnother
            let ended = { if another { start(request.dishes) } else { close() } }
            if state.isStepByStep {
                CookingSteps(isAnother: another, schedule: another || request.dishes.isEmpty ? nil : { isPlanning = true; engine.leave() }, ended: ended)
            } else {
                CookingScreen(isAnother: another, ended: ended)
            }
        } else if let notice = engine.notice {
            ContentUnavailableView {
                Label("Cooking Stopped", systemImage: "frying.pan")
            } description: {
                Text(notice)
            } actions: {
                Button("Close") { close() }
                    .prominentButton()
            }
            .navigationTitle("Cooking")
        } else if isJoining {
            ProgressView("Looking for a session").frame(maxWidth: .infinity, maxHeight: .infinity)
                .navigationTitle("Cooking")
        } else if request.dishes.isEmpty {
            CookingChooser { engine.startAlone(.stepByStep([$0])) }
        } else if needsPlan {
            CookingReview(dishes: request.dishes, plan: shared, errorText: errorText)
        } else {
            Color.clear
        }
    }

    private var needsPlan: Bool { request.atSetTime || isPlanning || shared != nil }

    private func start(_ dishes: [CookingDish]) {
        if engine.state == nil, !dishes.isEmpty, !needsPlan { engine.startAlone(.stepByStep(dishes)) }
    }

    private func close() {
        engine.notice = nil
        dismiss()
    }

    private func open() async {
        engine.restore()
        start(request.dishes)
        guard engine.state == nil, let plan = shared, let me = supabase.currentUserId else { return }
        isJoining = true
        defer { isJoining = false }
        try? await sync.refreshMembers(listID: plan.id)
        do throws(CookRefusal) {
            _ = try await engine.join(project: plan.id, me: me, names: CookingPeople.names(of: plan),
                                      canTap: !plan.isSharedViewer)
        } catch {
            errorText = error.message
        }
    }
}

/// A shared project's people, as cooking names them.
@MainActor
enum CookingPeople {
    static func names(of plan: ClearList) -> [String: String] {
        Dictionary(SharedListSyncEngine.shared.members(of: plan.id).map {
            ($0.userId.lowercased(), $0.displayName?.isEmpty == false ? $0.displayName! : CookingText.someone)
        }, uniquingKeysWith: { first, _ in first })
    }

    /// Who can edit, this person first.
    static func cooks(of plan: ClearList, me: String) -> [String] {
        let others = SharedListSyncEngine.shared.members(of: plan.id)
            .filter { $0.role == "owner" || $0.role == "editor" }
            .map { $0.userId.lowercased() }
            .filter { $0 != me.lowercased() }
        return Array(([me.lowercased()] + Set(others).sorted()).prefix(CookPlan.maxCooks))
    }
}

// MARK: - Choosing

private struct CookingChooser: View {
    let choose: (CookingDish) -> Void
    @Query(sort: \Recipe.name) private var stored: [Recipe]

    private var recipes: [Recipe] { stored.filter(\.isVisibleToCurrentAccount) }

    var body: some View {
        Group {
            if recipes.isEmpty {
                ContentUnavailableView("No Recipes", systemImage: "book.closed",
                                       description: Text("Save a recipe first, then start cooking it from here."))
            } else {
                PageScroll {
                    PageTitle("What are you cooking?")
                    PageRows(items: recipes, hex: { RecipeHue.hex($0.name) }) { recipe in
                        Button { if let dish = CookingDish(recipe: recipe) { choose(dish) } } label: {
                            PageRow(title: recipe.name) {
                                if Theme.current.style != .ledger { ColorMarker(hex: RecipeHue.hex(recipe.name), symbol: "fork.knife", size: 34) }
                            } trailing: { PageChevron() }
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("cooking-choose-\(recipe.name)")
                    }
                }
            }
        }
        .navigationTitle(CookingText.start)
    }
}

// MARK: - Before starting

/// The order, when to start for the serving time, and what stands in the way. Times or "needs me" answered here are for
/// this session only; the recipe isn't changed.
private struct CookingReview: View {
    let plan: ClearList?
    let errorText: String?

    @State private var dishes: [CookingDish]
    /// nil: the suggested time, which follows the plan.
    @State private var serveAt: Date?
    @State private var equipment: [String: Int] = [:]
    @State private var startError: String?
    @State private var isStarting = false
    @State private var opened = Date()

    @ObservedObject private var supabase = SupabaseManager.shared
    private let engine = CookingEngine.shared

    init(dishes: [CookingDish], plan: ClearList?, errorText: String?) {
        self.plan = plan
        self.errorText = errorText
        _dishes = State(initialValue: dishes)
    }

    private var canTap: Bool { !(plan?.isSharedViewer ?? false) }

    private var cooks: [String] {
        guard let plan, let me = supabase.currentUserId else { return [CookingEngine.alone] }
        return CookingPeople.cooks(of: plan, me: me)
    }

    private struct Question: Identifiable {
        let number: Int
        let dish: Int
        let step: Int
        var id: String { "\(dish)/\(step)" }
    }

    /// Steps the recipe doesn't answer for, as they were when the screen opened plus those answered since.
    private var questions: [Question] {
        var result: [Question] = []
        for (d, dish) in dishes.enumerated() {
            for (s, step) in dish.document.steps.enumerated() where step.minutes == nil || step.handsOn == nil || step.extra["asked"] != nil {
                result.append(Question(number: result.count, dish: d, step: s))
            }
        }
        return result
    }

    private struct Draft {
        var payload: CookPayload
        var plan: CookPlan.Plan?
        var problem: String?
        var suggested: Int64
    }

    private var draft: Draft {
        var payload = CookPayload.make(dishes)
        for (name, count) in equipment where payload.equipment[name] != nil { payload.equipment[name] = count }
        let now = Int64(opened.timeIntervalSince1970)
        var state = CookSessionState(payload: payload, startedAt: now, cooks: cooks, me: cooks[0],
                                     anchor: CookAnchor(time: now, clock: CookClock(wall: now, mono: 0, boot: "")))
        guard payload.isComplete, !payload.steps.isEmpty else {
            state.payload.serveAt = now
            return Draft(payload: state.payload, plan: nil, suggested: now)
        }
        state.payload.serveAt = now
        switch CookPlan.plan(state.input) {
        case .failure(let failure):
            return Draft(payload: state.payload, plan: nil, problem: CookingText.problem(failure, payload), suggested: now)
        case .success(let soonest):
            // The earliest it can be served, to the next five minutes.
            let suggested = (soonest.finish + 299) / 300 * 300
            state.payload.serveAt = serveAt.map { Int64($0.timeIntervalSince1970) } ?? suggested
            guard case .success(let plan) = CookPlan.plan(state.input) else {
                return Draft(payload: state.payload, plan: nil, suggested: suggested)
            }
            return Draft(payload: state.payload, plan: plan, suggested: suggested)
        }
    }

    var body: some View {
        let theme = Theme.current
        let draft = draft
        PageScroll {
            if let message = startError ?? errorText { PageNote(message, isWarning: true) }
            what(draft, theme)
            if plan != nil { together(theme) }
            if draft.plan == nil, !draft.payload.steps.isEmpty {
                VStack(spacing: 4) {
                    PageNote(draft.problem == nil ? CookingText.noSchedule : CookingText.badPlan)
                    if let problem = draft.problem { PageNote(problem) }
                }
            }
            questionSection(theme)
            equipmentSection(draft)
            orderSection(draft, theme)
        }
        .environment(\.pageHex, dishes.first.map { RecipeHue.hex($0.document.title) })
        .navigationTitle("Cook for a Set Time")
        .pageFoot { startBar(draft) }
        .task { if let plan { try? await SharedListSyncEngine.shared.refreshMembers(listID: plan.id) } }
    }

    private func what(_ draft: Draft, _ theme: Theme) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            PageTitle(draft.payload.dishes.map(\.title).joined(separator: ", "),
                      detail: draft.payload.dishes.count == 1 ? draft.payload.dishes[0].servings.map { "Serves \($0)" } : nil)
            if let plan = draft.plan {
                PageCard {
                    PageField("Serve at") {
                        DatePicker("Serve at", selection: Binding(
                            get: { Date(timeIntervalSince1970: TimeInterval(draft.payload.serveAt)) },
                            set: { serveAt = $0 }), in: opened...opened.addingTimeInterval(6 * 86_400))
                            .labelsHidden()
                            .accessibilityIdentifier("cooking-serve-at")
                    }
                    PageField("Start at") { Text(time(plan.start)).appNumberFont(size: theme.bodySize, weight: .semibold).foregroundStyle(theme.text) }
                }
                if plan.lateBy > 0 {
                    PageNote("That's too soon. The plan ends \(CookingText.duration(plan.lateBy)) after it.", isWarning: true)
                } else if serveAt == nil {
                    PageNote("Suggested: the soonest this plan allows.")
                }
            }
        }
    }

    private func together(_ theme: Theme) -> some View {
        VStack(spacing: 4) {
            PageNote(CookingText.seenByAll)
            if let plan {
                let names = CookingPeople.names(of: plan)
                PageNote("Cooking: " + cooks.map { $0 == supabase.currentUserId?.lowercased() ? CookingText.you : names[$0] ?? CookingText.someone }
                    .joined(separator: ", "))
            }
        }
    }

    @ViewBuilder private func questionSection(_ theme: Theme) -> some View {
        ForEach(Array(dishes.filter { $0.document.steps.isEmpty }.enumerated()), id: \.offset) { _, dish in
            PageNote("\(dish.document.title) has no steps.")
        }
        if !questions.isEmpty {
            PageSection("For a schedule", note: "For this time only. Your recipe isn't changed.") {
                ForEach(questions) { question in questionRow(question, theme) }
            }
        }
    }

    private func questionRow(_ question: Question, _ theme: Theme) -> some View {
        let step = dishes[question.dish].document.steps[question.step]
        let suggestion = RecipeReading.durations(step.text).first
        func answer(_ change: (inout RecipeDocument.Step) -> Void) {
            var changed = dishes[question.dish].document.steps[question.step]
            // Keeps the row where it is once answered. Never sent or saved: the plan takes named fields only.
            changed.extra["asked"] = .bool(true)
            change(&changed)
            dishes[question.dish].document.steps[question.step] = changed
        }
        return VStack(alignment: .leading, spacing: 8) {
            Text(step.text).appFont(size: theme.bodySize).foregroundStyle(theme.text).lineLimit(4)
            PageField("Minutes") {
                TextField("Minutes", value: Binding(get: { step.minutes }, set: { value in
                    answer { $0.minutes = value.flatMap { (1...CookPlan.maxMinutes).contains($0) ? $0 : nil } }
                }), format: .number)
                    .numberKeyboard()
                    .multilineTextAlignment(.trailing)
                    .appNumberFont(size: theme.bodySize)
                    .frame(minWidth: 80, minHeight: 44)
                    .fixedSize(horizontal: true, vertical: false)
                    .accessibilityIdentifier("cooking-minutes-\(question.number)")
            }
            if step.minutes == nil, let suggestion {
                Button { answer { $0.minutes = suggestion.high } } label: {
                    PageTag("Use \(CookingText.duration(Int64(suggestion.high) * 60))").frame(minHeight: 44).contentShape(Rectangle())
                }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("cooking-suggest-\(question.number)")
            }
            Picker("Needs someone there", selection: Binding(get: { step.handsOn }, set: { value in answer { $0.handsOn = value } })) {
                Text("Hands on").tag(Bool?.some(true))
                Text("Just waiting").tag(Bool?.some(false))
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("cooking-hands-\(question.number)")
        }
        .padding(.vertical, 12)
    }

    @ViewBuilder private func equipmentSection(_ draft: Draft) -> some View {
        if draft.plan != nil, !draft.payload.equipment.isEmpty {
            PageSection("What you have", note: CookingText.sharing(draft.payload).first) {
                ForEach(draft.payload.equipment.keys.sorted(), id: \.self) { name in
                    let count = draft.payload.equipment[name, default: 0]
                    PageField(name.capitalized) {
                        PageStepper(text: "\(count)", identifier: "cooking-have-\(name)", value: Binding(get: { count }, set: { equipment[name] = $0 }), range: 1...10)
                    }
                }
            }
        }
    }

    @ViewBuilder private func orderSection(_ draft: Draft, _ theme: Theme) -> some View {
        if !draft.payload.steps.isEmpty {
            let starts = Dictionary((draft.plan?.steps ?? []).map { ($0.id, $0.start) }, uniquingKeysWith: { a, _ in a })
            let ordered = draft.payload.steps.enumerated().sorted {
                let a = starts[$0.element.id] ?? 0, b = starts[$1.element.id] ?? 0
                return a != b ? a < b : $0.offset < $1.offset
            }.map(\.element)
            PageSection("In this order") {
                ForEach(ordered) { step in
                    let detail = [step.minutes.map { CookingText.duration(Int64($0) * 60) }, step.handsOn == false ? "Waiting" : nil,
                                  draft.payload.dishes.count > 1 ? draft.payload.dishTitle(step.dish) : nil].compactMap { $0 }.joined(separator: " · ")
                    PageRow(step.text, detail: detail.isEmpty ? nil : detail) {
                        if let start = starts[step.id] { Text(time(start)).appNumberFont(size: 14).foregroundStyle(theme.textSecondary) }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
    }

    private func startBar(_ draft: Draft) -> some View {
        let together = plan != nil && draft.payload.isComplete
        let title = together ? CookingText.together : draft.plan != nil ? CookingText.start : CookingText.stepByStep
        return VStack(spacing: 6) {
            if plan != nil && !together {
                Text("Add the times to cook together. Step by step stays on this phone.")
                    .appFont(size: 13).foregroundStyle(Theme.current.textSecondary).multilineTextAlignment(.center)
            }
            if together && !canTap {
                Text(CookingText.watching).appFont(size: 14).foregroundStyle(Theme.current.textSecondary)
                    .multilineTextAlignment(.center)
            } else {
                PageButton(title: title, isPrimary: true) { start(draft, together: together) }
                    .disabled(draft.payload.steps.isEmpty || isStarting)
                    .accessibilityIdentifier("cooking-start")
            }
        }
    }

    private func start(_ draft: Draft, together: Bool) {
        engine.restore()
        var payload = draft.plan == nil ? CookPayload.stepByStep(dishes) : draft.payload
        // A suggested time that has passed while the plan was read.
        if draft.plan != nil && serveAt == nil {
            payload.serveAt = max(payload.serveAt, engine.wall)
        }
        guard together, let plan, let me = supabase.currentUserId else {
            engine.startAlone(payload)
            return
        }
        isStarting = true
        startError = nil
        Task {
            defer { isStarting = false }
            do throws(CookRefusal) {
                try await engine.startTogether(payload, project: plan.id, me: me, cooks: cooks,
                                               names: CookingPeople.names(of: plan))
            } catch {
                startError = error.message
            }
        }
    }

    private func time(_ seconds: Int64) -> String {
        let date = Date(timeIntervalSince1970: TimeInterval(seconds))
        return Calendar.current.isDateInToday(date) ? date.formatted(date: .omitted, time: .shortened)
            : date.formatted(.dateTime.weekday(.abbreviated).hour().minute())
    }
}

// MARK: - The way back

/// Shown above the tabs while something is cooking.
struct CookingBar: View {
    let open: () -> Void
    private let engine = CookingEngine.shared

    var body: some View {
        if let state = engine.state {
            let theme = Theme.current
            Button(action: open) {
                HStack(spacing: 10) {
                    Image(systemName: "frying.pan").foregroundStyle(theme.accent)
                    Text("Cooking \(state.payload.dishes.map(\.title).joined(separator: ", "))").lineLimit(1).foregroundStyle(theme.text)
                    Spacer(minLength: 4)
                    TimelineView(.periodic(from: .now, by: 1)) { _ in
                        if let left = nextTimer(state) {
                            Text(left > 0 ? CookingText.clock(left) : "Time's up").monospacedDigit()
                                .foregroundStyle(left > 0 ? theme.text : Color.warningText)
                        }
                    }
                    PageChevron()
                }
                .appFont(size: 15, weight: .semibold)
                .padding(.horizontal, theme.pageInset)
                .frame(minHeight: 48)
                .frame(maxWidth: .infinity)
                .background(theme.surface)
                .overlay(alignment: .bottom) { Rectangle().fill(theme.rule).frame(height: 1) }
                .contentShape(Rectangle())
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Back to cooking")
            .accessibilityIdentifier("cooking-bar")
        }
    }

    /// Seconds left on the running timer that ends first.
    private func nextTimer(_ state: CookSessionState) -> Int64? {
        state.live(plan: state.plan, now: engine.now).steps.filter { $0.status == .running && state.isTimed($0.id) }
            .map { $0.overdue ? 0 : $0.remaining ?? 0 }.min()
    }
}
