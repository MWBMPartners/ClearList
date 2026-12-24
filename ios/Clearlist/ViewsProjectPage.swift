//
//  ViewsProjectPage.swift
//  Clearlist
//
//  A project's page (ClearList V2 A5, BRIEF §2.4), shown only with the V2 shell on: the next step and why, progress, the
//  tasks (the list's own rows and quick add), who has what, the budget against spending, and linked lists, trips and
//  recipes. What it says is `ProjectSummary`'s. "Open as List" is the list's own screen, with everything else a list does.
//  Also the offer to make a project again after an older app turned it into something else. Words are OWNER REVIEW.
//
//  Identifiers: `project-page`, `project-next-step`, `project-progress`, `project-add-task` (the quick add row),
//  `item-toggle-<task>`, `assign-<task>`, `project-suggestion-<task>`, `project-suggestions-hide`, `project-people`,
//  `project-budget-status`, `project-add-link`, `project-link-<name>` (`project-link-private`), `project-link-menu-<name>`,
//  `project-more`, `project-edit`, `project-open-list`, `project-share`, `project-restore`, `project-restore-later`.
//

import SwiftData
import SwiftUI

struct ProjectPage: View {
    let project: ClearList
    var onOpen: (ClearList) -> Void = { _ in }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query private var allLists: [ClearList]
    @Query(sort: \HouseholdMember.name) private var household: [HouseholdMember]
    @Query private var recipes: [Recipe]
    /// Only so the figures follow a personal bill as it changes.
    @Query private var localBills: [Bill]
    @AppStorage("clearlist.smartSuggestions") private var smartSuggestions = true
    @AppStorage("clearlist.v2.projectSuggestionsHidden") private var hiddenSuggestions = ""

    @State private var now = Date()
    @State private var subscribed = false
    @State private var showEdit = false
    @State private var showShare = false
    @State private var showAddLink = false
    @State private var showAsList = false
    @State private var detailItem: ListItem?
    @State private var opened: ClearList?
    @State private var openedRecipe: LinkRow?
    @State private var errorText: String?
    @State private var ask = AskHome()
    @State private var showReview = false
    @State private var capture = InboxCaptureModel()

    private var store: ProjectLinkStore { engine.projectLinks }
    private var readOnly: Bool { project.isSharedViewer }
    private var accent: Color { Theme.current.listBaseColor(project.accentColorHex) }

    private var people: [AssignablePerson] {
        ListAssignments.people(for: project, members: engine.members(of: project.id), household: household,
                               myUserID: SupabaseManager.shared.currentUserId, myName: SupabaseManager.shared.cachedDisplayName)
    }

    private var tasks: [ListItem] { ListViewSafety.uniqueByID(project.orderedItems).filter { ListViewSafety.isAvailable($0, in: modelContext) } }

    // MARK: Links

    private struct LinkRow: Identifiable, Hashable {
        var id: UUID
        var role: ProjectRole
        /// Nil for a private link: nothing else is shown.
        var name: String?
        var emoji: String = "🔒"
        var note: String = ""
        var list: ClearList? = nil
        var recipeID: UUID? = nil
    }

    private func visibleList(_ id: UUID?) -> ClearList? {
        allLists.first { $0.id == id && ListViewSafety.isAvailable($0, in: modelContext) && $0.isVisibleToCurrentAccount }
    }

    private var linkRows: [LinkRow] {
        let server: [LinkRow] = (store.isShared(project) ? store.links[project.id]?.links ?? [] : []).map { link in
            switch link.state {
            case .private: LinkRow(id: link.id, role: link.role, name: nil)
            case .gone: LinkRow(id: link.id, role: link.role, name: "Deleted item", emoji: "🗑️")
            case .open: LinkRow(id: link.id, role: link.role, name: link.name ?? "Item", emoji: link.emoji ?? "🔗",
                                note: link.kind.map { $0.prefix(1).uppercased() + $0.dropFirst() } ?? "",
                                list: link.kind == "recipe" ? nil : visibleList(link.targetID),
                                recipeID: link.kind == "recipe" ? link.targetID : nil)
            }
        }
        let local: [LinkRow] = project.localProjectLinks.map { link in
            let device = store.isShared(project) ? " · on this device only" : ""
            switch link.kind {
            case .list:
                guard let list = visibleList(link.target) else { return LinkRow(id: link.id, role: link.role, name: "Deleted item", emoji: "🗑️") }
                return LinkRow(id: link.id, role: link.role, name: list.name, emoji: list.emoji,
                               note: (list.isItinerary ? "Trip" : "List") + device, list: list)
            case .recipe:
                guard let recipe = recipes.first(where: { $0.id == link.target }) else {
                    return LinkRow(id: link.id, role: link.role, name: "Deleted item", emoji: "🗑️")
                }
                return LinkRow(id: link.id, role: link.role, name: recipe.name, emoji: "📖", note: "Recipe" + device,
                               recipeID: recipe.id)
            }
        }
        return server + local
    }

    // MARK: Summary

    private func summary(_ rows: [LinkRow], _ people: [AssignablePerson]) -> ProjectSummary {
        let me = engine.myUserIDForRules
        var seen: Set<UUID> = []
        let lists = ([project] + rows.compactMap(\.list).flatMap { TripBills.scope(of: $0, in: allLists) })
            .filter { seen.insert($0.id).inserted }
        let tomorrow = Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: now)) ?? now
        let states = store.isShared(project) ? (store.links[project.id]?.links ?? []).map(\.state.rawValue) : []
        return ProjectSummary.make(
            me: me, now: Int64(now.timeIntervalSince1970), startOfTomorrow: Int64(tomorrow.timeIntervalSince1970),
            tasks: ProjectFacts.tasks(of: project, people: people, me: me),
            costs: ProjectFacts.costs(lists: lists) { BillStores.store(for: $0, context: modelContext).bills(listID: $0.id) },
            budget: project.projectBudget, linkStates: states)
    }

    var body: some View {
        let theme = Theme.current
        let people = people
        let rows = linkRows
        let summary = summary(rows, people)
        List {
            if let errorText {
                Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
            }
            overview(summary, theme)
            if project.projectKind == .dinnerParty && !readOnly {
                Section {
                    Button { showReview = true } label: {
                        Label("Review Project", systemImage: "checklist").frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("project-review")
                }
                .styledRow()
            }
            taskSection(people, theme)
            suggestionSection(theme)
            peopleSection(summary, theme)
            budgetSection(summary, theme)
            linkSection(rows, theme)
        }
        .stage { $0
            .styledList()
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
            .styledCanvas()
            .accessibilityIdentifier("project-page")
            .smartCapture(capture)
        }
        .stage { $0
            .navigationTitle("\(project.emoji) \(project.name)")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { ToolbarItem(placement: .primaryAction) { moreMenu } }
            .sheet(isPresented: $showEdit) { ProjectSheet(project: project) }
            .sheet(isPresented: $showReview) { DinnerReviewSheet(project: project) }
            .modifier(AskPresenter(home: ask, isOn: true, onOpen: { id in
                if id != project.id, let list = allLists.first(where: { $0.id == id }) { onOpen(list) }
            }, onAddAsItem: { _ = ask.addPlain($0, to: project, actions: AskActions(context: modelContext, smartSuggestions: smartSuggestions)) }))
        }
        .stage { $0
            .sheet(isPresented: $showShare) { ShareEntrySheet(list: project) }
            .sheet(isPresented: $showAddLink) { ProjectLinkSheet(project: project) }
            .sheet(item: $detailItem) { item in
                ItemDetailSheet(item: item, accentColor: accent, people: people, onAssign: { assign(item, to: $0) })
            }
            .insideList(isPresented: $showAsList) { ListDetailView(list: project) }
            .insideList(item: $opened) { ListDestination(list: $0, onOpen: onOpen) }
            .insideList(item: $openedRecipe) { row in
                if let recipe = recipes.first(where: { $0.id == row.recipeID }) {
                    RecipePage(subject: .mine(recipe))
                } else if let id = row.recipeID {
                    RecipePage(subject: .shared(recipeID: id, name: row.name ?? "Recipe"))
                }
            }
        }
        .stage { $0
            .task(id: project.isSharedRemotely) {
                guard store.isShared(project) else { return }
                await store.uploadPending(project)
                await store.refresh(project.id)
            }
            // The project's channel while its page is open: tasks, people and the touch a link change makes.
            .onAppear {
                now = .now
                if project.isSharedRemotely, project.shareRole != "revoked", !subscribed { engine.subscribe(to: project); subscribed = true }
            }
            .onDisappear { if subscribed { engine.unsubscribe(from: project.id); subscribed = false } }
        }
    }

    private var moreMenu: some View {
        Menu {
            if !readOnly {
                Button { showEdit = true } label: { Label("Edit Project…", systemImage: "pencil") }
                    .accessibilityIdentifier("project-edit")
            }
            if ask.available {
                Button {
                    ask.ask("", actions: AskActions(context: modelContext, smartSuggestions: smartSuggestions),
                            pickedIDs: [AskActions.id(project.id)], composes: true)
                } label: { Label("Ask ClearList…", systemImage: "bubble.left.and.text.bubble.right") }
                    .accessibilityIdentifier("project-ask")
            }
            Button { showShare = true } label: { Label("Share…", systemImage: "person.2") }
                .accessibilityIdentifier("project-share")
            Button { showAsList = true } label: { Label("Open as List", systemImage: "list.bullet") }
                .accessibilityIdentifier("project-open-list")
        } label: {
            Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("More options")
        .accessibilityIdentifier("project-more")
    }

    // MARK: Next step and progress

    private func overview(_ summary: ProjectSummary, _ theme: Theme) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 4) {
                Text("Next step").appFont(size: 13, weight: .semibold).foregroundStyle(theme.textSecondary)
                if let step = summary.nextStep, let item = tasks.first(where: { $0.id.uuidString.lowercased() == step.taskID }) {
                    Text(item.name).appFont(size: 20, weight: .semibold).foregroundStyle(theme.text)
                    Text(why(step, item)).appFont(size: 13)
                        .foregroundStyle(step.when == .overdue ? Color.warningText : theme.textSecondary)
                } else {
                    Text(summary.progress.total == 0 ? "Add a task to get started"
                         : summary.progress.waiting > 0 ? "Everything left is waiting for approval" : "All done")
                        .appFont(size: 17).foregroundStyle(theme.text)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("project-next-step")

            let progress = summary.progress
            let text = "\(progress.done) of \(progress.total) done"
                + (progress.waiting > 0 ? " · \(progress.waiting) waiting for approval" : "")
            VStack(alignment: .leading, spacing: 6) {
                ProgressView(value: Double(progress.done), total: Double(max(progress.total, 1)))
                    .tint(accent)
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.3), value: progress.done)
                    .accessibilityHidden(true)
                Text(text).appFont(size: 13).foregroundStyle(theme.textSecondary)
            }
            .frame(minHeight: 44)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Progress, \(text)")
            .accessibilityIdentifier("project-progress")
        } header: {
            StyleSectionTitle(title: project.projectKind == .general ? "Overview" : project.projectKind.title,   // OWNER REVIEW
                              detail: project.eventDate?.formatted(date: .abbreviated, time: .shortened))
        }
        .styledRow()
    }

    private func why(_ step: ProjectSummary.NextStep, _ item: ListItem) -> String {
        let when = switch step.when {
        case .overdue: "Overdue"
        case .today: "Due today"
        case .later: "Due \(item.dueDate?.formatted(date: .abbreviated, time: .omitted) ?? "later")"
        case .undated: "No date"
        }
        let whose = switch step.whose {
        case .mine: "yours"
        case .unassigned: "nobody has it yet"
        case .someoneElse: "\(item.assignedTo ?? "someone else") has it"
        }
        return "\(when) · \(whose)"
    }

    // MARK: Tasks

    private func taskSection(_ people: [AssignablePerson], _ theme: Theme) -> some View {
        Section {
            ForEach(tasks, id: \.persistentModelID) { item in taskRow(item, people) }
            if !readOnly, engine.canAdd(to: project) {
                CompactQuickAdd(lists: [project], targetID: .constant(project.id), fallback: project, prompt: "Add a task…",
                                capture: capture, capturesFor: InboxOrigin(project)) { name, list in
                    addTask(name, to: list, smartSuggestions: smartSuggestions)
                }
                .accessibilityIdentifier("project-add-task")
            }
        } header: {
            StyleSectionTitle(title: "Tasks")
        }
        .styledRow()
    }

    @discardableResult
    private func addTask(_ name: String, to list: ClearList, smartSuggestions: Bool) -> Bool {
        guard ListDetailView.addItem(named: name, to: list, smartSuggestions: smartSuggestions, in: modelContext) != nil else { return false }
        try? modelContext.save()   // so the new row keeps its identity (see `AddHouseholdMemberSheet`)
        return true
    }

    private func taskRow(_ item: ListItem, _ people: [AssignablePerson]) -> some View {
        let assignee = item.assigneeKey.flatMap { key in people.first { $0.id == key } }
        let showsAssign = !readOnly && !item.isChecked && !item.isCrossedOut && (project.isSharedRemotely || people.contains { !$0.isMe })
        return Button { detailItem = item } label: {
            ItemRow(item: item, isShared: project.isSharedRemotely, assignee: assignee, assignControl: {
                if showsAssign {
                    Menu {
                        ForEach(people) { person in
                            Button(person.displayName) { assign(item, to: person) }
                        }
                        if assignee != nil { Button("Nobody", role: .destructive) { assign(item, to: nil) } }
                    } label: {
                        AssignButtonLabel(assignee: assignee)
                    }
                    .accessibilityLabel(assignee.map { "\(item.name): \($0.displayName)" } ?? "Who's doing \(item.name)")
                    .accessibilityIdentifier("assign-\(item.name)")
                }
            }) { toggle(item) }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(item.name), details")
        .accessibilityAction(named: item.isChecked ? "Uncollect" : "Collect") { toggle(item) }
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            if !readOnly {
                Button { toggle(item) } label: {
                    Label(item.isChecked ? "Uncollect" : "Collect", systemImage: item.isChecked ? "arrow.uturn.backward" : "checkmark.circle.fill")
                }
                .tint(item.isChecked ? .blue : .green)
            }
        }
    }

    private func toggle(_ item: ListItem) {
        guard !readOnly else { return }
        errorText = ListDetailView.toggleTick(item, in: project, actor: engine.itemActor(for: project), engine: engine,
                                              context: modelContext) ? nil : ItemRules.tickRefusal
    }

    private func assign(_ item: ListItem, to person: AssignablePerson?) {
        guard !readOnly, ListViewSafety.isAvailable(item, in: modelContext) else { return }
        item.assign(to: person)
        project.markAsUpdated()
        engine.itemAssigned(item, in: project)
    }

    // MARK: Suggestions

    @ViewBuilder
    private func suggestionSection(_ theme: Theme) -> some View {
        let had = Set(project.items.map { $0.name.lowercased() })
        let left = project.projectKind.suggestedTasks.filter { !had.contains($0.lowercased()) }
        if !left.isEmpty, !readOnly, engine.canAdd(to: project), !hiddenSuggestions.contains(project.id.uuidString) {
            Section {
                ForEach(left, id: \.self) { name in
                    HStack {
                        Text(name).appFont(size: 15).foregroundStyle(theme.textSecondary)
                        Spacer(minLength: 8)
                        Button("Add") {
                            addTask(name, to: project, smartSuggestions: false)
                        }
                        .appFont(size: 15, weight: .semibold)
                        .foregroundStyle(theme.accent)
                        .frame(minWidth: 52, minHeight: 44)
                        .buttonStyle(.plain)
                        .accessibilityLabel("Add \(name)")
                        .accessibilityIdentifier("project-suggestion-\(name)")
                    }
                }
                Button("Hide Suggestions") { hiddenSuggestions += project.id.uuidString + " " }
                    .appFont(size: 13)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("project-suggestions-hide")
            } header: {
                StyleSectionTitle(title: "Suggested")
            }
            .styledRow()
        }
    }

    // MARK: People

    @ViewBuilder
    private func peopleSection(_ summary: ProjectSummary, _ theme: Theme) -> some View {
        if !summary.people.isEmpty {
            Section {
                ForEach(Array(summary.people.enumerated()), id: \.offset) { _, person in
                    let text = "\(person.open) to do · \(person.done) done" + (person.overdue > 0 ? " · \(person.overdue) overdue" : "")
                    LabeledContent(person.isMe ? "You" : person.name ?? "Member") { Text(text).appFont(size: 13) }
                        .appFont(size: 15)
                        .frame(minHeight: 44)
                        .accessibilityElement(children: .combine)
                }
                if summary.unassigned > 0 {
                    Text(summary.unassigned == 1 ? "1 task has nobody yet" : "\(summary.unassigned) tasks have nobody yet")
                        .appFont(size: 13).foregroundStyle(theme.textSecondary).frame(minHeight: 44)
                }
            } header: {
                StyleSectionTitle(title: "Who has what")
            }
            .styledRow()
            .accessibilityIdentifier("project-people")
        }
    }

    // MARK: Budget

    @ViewBuilder
    private func budgetSection(_ summary: ProjectSummary, _ theme: Theme) -> some View {
        if summary.budget != nil || !summary.money.isEmpty || summary.unknownCosts > 0 || summary.privateLinks > 0 {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    if let budget = summary.budget {
                        Text(budget.left >= 0 ? "\(money(budget.left, budget.currency)) left"
                             : "\(money(-budget.left, budget.currency)) over budget")
                            .appFont(size: 20, weight: .semibold)
                            .foregroundStyle(budget.left >= 0 ? theme.text : Color.warningText)
                        Text("\(money(budget.spent, budget.currency)) spent of \(money(budget.minor, budget.currency))")
                            .appFont(size: 13).foregroundStyle(theme.textSecondary)
                    }
                    ForEach(summary.money, id: \.currency) { amount in
                        Text("Spent \(money(amount.spent, amount.currency)) · planned \(money(amount.planned, amount.currency))")
                            .appFont(size: 13).foregroundStyle(theme.textSecondary)
                    }
                    ForEach(moneyNotes(summary), id: \.self) { note in
                        Text(note).appFont(size: 13).foregroundStyle(theme.textSecondary)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("project-budget-status")
            } header: {
                StyleSectionTitle(title: summary.budget == nil ? "Spending" : "Budget")
            }
            .styledRow()
        }
    }

    private func money(_ minor: Int64, _ currency: String) -> String { MinorUnits.text(minor, code: currency) }

    private func moneyNotes(_ summary: ProjectSummary) -> [String] {
        var notes: [String] = []
        if summary.unknownCosts > 0 {
            notes.append(summary.unknownCosts == 1 ? "1 cost has no known amount and isn't counted."
                         : "\(summary.unknownCosts) costs have no known amount and aren't counted.")
        }
        if summary.privateLinks > 0 { notes.append("Private linked items may have costs that aren't shown here.") }
        if let budget = summary.budget, summary.money.contains(where: { $0.currency != budget.currency && $0.spent > 0 }) {
            notes.append("Spending in other currencies isn't taken off the budget.")
        }
        return notes
    }

    // MARK: Links

    private func linkSection(_ rows: [LinkRow], _ theme: Theme) -> some View {
        let shared = store.isShared(project)
        let canEdit = !readOnly && (!shared || (!store.isUnavailable && store.links[project.id]?.canEdit != false))
        return Section {
            ForEach(rows) { row in linkRow(row, canEdit: canEdit, theme) }
            if shared && store.isUnavailable {
                Text(ProjectWire.message(for: .unavailable)).appFont(size: 13).foregroundStyle(theme.textSecondary)
            } else if canEdit {
                Button { showAddLink = true } label: { Label("Add Link", systemImage: "link.badge.plus") }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("project-add-link")
            }
        } header: {
            StyleSectionTitle(title: "Linked")
        }
        .styledRow()
    }

    private func linkRow(_ row: LinkRow, canEdit: Bool, _ theme: Theme) -> some View {
        let title = row.name ?? "Private item"
        let detail = row.name == nil ? "" : [row.role.title, row.note].filter { !$0.isEmpty }.joined(separator: " · ")
        return HStack(spacing: 8) {
            Button {
                if row.recipeID != nil { openedRecipe = row } else { opened = row.list }
            } label: {
                HStack(spacing: 12) {
                    Text(row.emoji).appFont(size: 20).accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(title).appFont(size: 16).foregroundStyle(theme.text).lineLimit(2)
                        if !detail.isEmpty { Text(detail).appFont(size: 12).foregroundStyle(theme.textSecondary) }
                    }
                    Spacer(minLength: 6)
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(row.list == nil && row.recipeID == nil)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier(row.name == nil ? "project-link-private" : "project-link-\(title)")
            if canEdit {
                Menu {
                    Button(role: .destructive) { remove(row.id) } label: { Label("Remove Link", systemImage: "minus.circle") }
                } label: {
                    Image(systemName: "ellipsis").foregroundStyle(theme.textTertiary).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("More for \(title)")
                .accessibilityIdentifier("project-link-menu-\(title)")
            }
        }
    }

    private func remove(_ link: UUID) {
        errorText = nil
        Task {
            do {
                try await store.remove(link: link, from: project)
                try? modelContext.save()
            } catch { errorText = error.localizedDescription }
        }
    }
}

// MARK: - A project turned into something else

/// Offers to make `list` a project again. Nothing changes until the person says so.
struct ProjectRestoreBanner: ViewModifier {
    let list: ClearList
    let isOn: Bool

    @Environment(\.modelContext) private var modelContext
    @Query private var allLists: [ClearList]
    @AppStorage("clearlist.v2.projectRestoreDismissed") private var dismissed = ""

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .top, spacing: 0) {
            if isOn, ProjectEdits.canRestore(list, among: allLists), !dismissed.contains(list.id.uuidString) { banner }
        }
    }

    private var banner: some View {
        let theme = Theme.current
        return VStack(alignment: .leading, spacing: 4) {
            Text("This was a project. Another version of ClearList changed it.")
                .appFont(size: 13).foregroundStyle(theme.text)
            HStack(spacing: 16) {
                Button("Make It a Project Again") {
                    ProjectEdits.restore(list)
                    try? modelContext.save()
                }
                .appFont(size: 15, weight: .semibold)
                .frame(minHeight: 44)
                .accessibilityIdentifier("project-restore")
                Button("Not Now") { dismissed += list.id.uuidString + " " }
                    .appFont(size: 15)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("project-restore-later")
            }
            .foregroundStyle(theme.accent)
        }
        .padding(.horizontal, 16)
        .padding(.top, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(theme.surface)
    }
}
