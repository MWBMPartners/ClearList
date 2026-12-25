//
//  ViewsInboxSheet.swift
//  Clearlist
//
//  The Smart Inbox's one surface (S1-12): a compact sheet, opened from a discreet toolbar icon on Home. No tab, no
//  banner, no alert; the icon carries a count of what needs the person and nothing else. Questions about where
//  something goes are grouped in one section.
//
//  S2-05 adds a "Heads Up" group (`ViewsInboxHeadsUp.swift`): suggestions from the proactive checks on this device's
//  own data, recomputed when the sheet opens, when the rows change (an apply) and when the app comes to the foreground.
//
//  Identifiers: `inbox-button` (Home toolbar; its VoiceOver value reads the count), `inbox-badge`, `inbox-sheet`,
//  `inbox-done`, `inbox-empty`, `inbox-refresh-error`, and the row identifiers in `ViewsInboxRow.swift`.
//

import SwiftData
import SwiftUI

extension View {
    /// The inbox button's count, seen and spoken. In Native the button is a system bar item, which an overlaid badge
    /// leaves dead to taps (iOS 27), so the bar's own badge is used there.
    @ViewBuilder
    func inboxCount(_ unresolved: Int, native: Bool) -> some View {
        if native {
            // The bar reads its badge itself ("2 items") and lets nothing replace that.
            badge(unresolved).accessibilityIdentifier("inbox-button")
        } else {
            accessibilityValue(InboxSheetModel.buttonValue(unresolved: unresolved) ?? "")
                .accessibilityIdentifier("inbox-button")
                .overlay(alignment: .topTrailing) { InboxBadge(count: unresolved) }
        }
    }
}

/// The count on the toolbar icon. Hidden from VoiceOver: the icon's value says the same.
struct InboxBadge: View {
    let count: Int

    var body: some View {
        if let text = InboxSheetModel.badge(count) {
            Text(text)
                .appFont(size: 11, weight: .bold)
                // Native keeps its white; the other styles' fills (Ledger's near-black, dark Tint's near-white) need their own.
                .foregroundStyle(Theme.current.style == .native ? Color.white : Theme.current.onAccentFill)
                .padding(.horizontal, 5)
                .frame(minWidth: 16, minHeight: 16)
                .background(Theme.current.accentFill, in: Capsule())
                .offset(x: 6, y: -4)
                .accessibilityHidden(true)
                .accessibilityIdentifier("inbox-badge")
        }
    }
}

/// The calendar entries of one choice, shown one after another.
struct InboxCalendarRequest: Identifiable {
    var action: UUID
    var drafts: [CalendarDraft]
    var index = 0
    var saved = false
    var id: String { "\(action.uuidString)-\(index)" }
}

/// The one question after the tap: Add Anyway or Don't Add.
struct InboxCalendarQuestion {
    var request: InboxCalendarRequest
    var notice: InboxCalendarNotice
}

struct InboxSheet: View {
    let store: InboxStore
    /// Opens a list or trip on Home; the sheet has closed by then.
    let openList: (UUID) -> Void
    /// A pending camera request (S2-06's "Scan with ClearList"): the sheet opens the scanner once.
    @Binding var launchScanner: Bool

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var receipt: Receipt?
    /// ClearList V2: a filed recipe opens its library page here.
    @State private var recipe: Recipe?
    @State private var headsUp: [InboxFinding] = []
    @State private var capture = InboxCaptureModel()
    @State private var calendar: InboxCalendarRequest?
    /// Something is at that time, and the line saying so wasn't seen: asked before the editor opens.
    @State private var calendarQuestion: InboxCalendarQuestion?
    @State private var preparingCalendar = false
    /// ClearList V2: places learned since the card was last dismissed.
    @State private var learned: [DestinationRule] = []

    var body: some View {
        NavigationStack {
            Group {
                if InboxSheetModel.grouped(store.rows).isEmpty && headsUp.isEmpty && learned.isEmpty && store.offer == nil {
                    emptyState
                } else {
                    content
                }
            }
            .safeAreaInset(edge: .top, spacing: 0) { InboxCaptureStatus(model: capture) }
            .inboxCapturePresentations(capture, launchScanner: $launchScanner)
            .inboxCalendarAsk(store, active: true)
            .navigationTitle("Inbox")
            .inlineTitle()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    InboxAddButton(model: capture)
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                        .accessibilityIdentifier("inbox-done")
                }
            }
            .pushes(item: $receipt) { ReceiptDetailView(receipt: $0) }
            .pushes(item: $recipe) { RecipePage(subject: .mine($0)) }
        }
        .stage { $0
            .accessibilityIdentifier("inbox-sheet")
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .task {
                recomputeHeadsUp()
                recomputeLearned()
                await store.refresh()
            }
            .overlay(alignment: .bottom) { InboxFiledNoticeView(store: store, inSheet: true, covered: calendar != nil || calendarQuestion != nil).padding(.bottom, 8) }
            .alert(InboxCalendarText.askTitle,
                   isPresented: $calendarQuestion.isPresent(),
                   presenting: calendarQuestion) { question in
                Button(InboxCalendarText.addAnyway) { calendar = question.request }
                Button(InboxCalendarText.dontAdd, role: .cancel) { calendarClosed(question.request, saved: false) }
            } message: { question in
                Text(question.notice.message)
            }
        }
        .stage { $0
            .onAppear { store.isSheetOpen = true }
            .onDisappear { store.isSheetOpen = false }
            #if canImport(EventKitUI) && canImport(UIKit)
            .sheet(item: $calendar) { request in
                editor(request)
                    .ignoresSafeArea()
                    .interactiveDismissDisabled()
            }
            #endif
            .onChange(of: store.rows) {
                recomputeHeadsUp()
                recomputeLearned()
            }
            .onChange(of: store.learningRevision) { recomputeLearned() }
            .onChange(of: scenePhase) { if scenePhase == .active { recomputeHeadsUp() } }
        }
    }

    private var content: some View {
        List {
            if store.lastError != nil { refreshError.styledRow() }
            FilingOfferSection(store: store)
            headsUpSection
            InboxLearnedCardSection(news: learned, store: store) {
                let today = InboxLearningStore.today()
                store.learning.save(InboxLearnedCard.dismissing(
                    DestinationLearning.rules(store.learning.state, today: today), today: today))
                learned = []
            }
            ListAccessOfferSection()
            filedByItselfSection
            ForEach(InboxSheetModel.grouped(store.rows), id: \.group) { section in
                Section {
                    ForEach(section.rows) { row in
                        InboxRowView(row: row, store: store, openList: { id in
                            dismiss()
                            openList(id)
                        }, openReceipt: { receipt = $0 }, openRecipe: { recipe = $0 }, showCalendar: { action, drafts in
                            offerCalendar(InboxCalendarRequest(action: action, drafts: drafts))
                        })
                    }
                } header: {
                    StyleSectionTitle(title: section.group.title)
                } footer: {
                    if section.group == .questions {
                        Text("ClearList wasn't sure where these go. Nothing is filed until you answer.").sectionNote()
                    }
                }
                .styledRow()
            }
        }
        .styledList()
        .showsRowSheets()
        .refreshable { await store.refresh() }
    }

    #if canImport(EventKitUI) && canImport(UIKit)
    @ViewBuilder
    private func editor(_ request: InboxCalendarRequest) -> some View {
        let draft = request.drafts[request.index]
        let done = { (outcome: CalendarEventEditor.Outcome, eventID: String?) in
            calendarClosed(request, saved: outcome == .saved, eventID: eventID)
        }
        #if DEBUG
        // A UI test's seeded calendar has its own stand-in, so nothing is written to the simulator's.
        if let fake = UITestInboxSeed.seededCalendar {
            UITestCalendarEditor(calendar: fake, draft: draft, onFinish: done)
        } else {
            CalendarEventEditor(draft: draft, onFinish: done)
        }
        #else
        CalendarEventEditor(draft: draft, onFinish: done)
        #endif
    }
    #endif

    /// Before each entry's editor: access the first time (A9), and the one question when something is at that time.
    private func offerCalendar(_ request: InboxCalendarRequest) {
        guard !preparingCalendar else { return }
        preparingCalendar = true
        Task {
            defer { preparingCalendar = false }
            if let notice = await store.prepareCalendar(request.drafts[request.index]) {
                calendarQuestion = InboxCalendarQuestion(request: request, notice: notice)
            } else {
                calendar = request
            }
        }
    }

    /// One entry at a time, each in the system's editor. What the person saved is told as soon as they have.
    private func calendarClosed(_ request: InboxCalendarRequest, saved: Bool, eventID: String? = nil) {
        var next = request
        next.saved = request.saved || saved
        next.index += 1
        let more = next.index < next.drafts.count
        calendar = nil
        Task {
            // Kept before the choice reads as saved, so its Undo can take the entry back.
            if saved, let eventID { await store.calendarAdded(eventID, for: request.action) }
            if saved || (!more && !next.saved) { await store.calendarFinished(request.action, saved: saved) }
        }
        if more { offerCalendar(next) }
    }

    /// What was filed without asking in the last week, from what the inbox already holds. Each can be undone below.
    @ViewBuilder
    private var filedByItselfSection: some View {
        let filed = store.canChoose ? InboxSheetModel.filedByItself(store.rows, now: Date()) : []
        if !filed.isEmpty {
            Section {
                ForEach(filed, id: \.id) { row in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(InboxSheetModel.title(row))
                            .appFont(size: 15)
                            .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
                        if let about = store.filedAbout(row) { Text("You said yes to: \(about)").sectionNote() }
                    }
                }
            } header: {
                StyleSectionTitle(title: "Filed by Itself This Week")
            }
            .accessibilityIdentifier("inbox-filed-by-itself")
            .styledRow()
        }
    }

    @ViewBuilder
    private var headsUpSection: some View {
        if !headsUp.isEmpty {
            Section {
                ForEach(headsUp) { finding in
                    InboxHeadsUpRow(finding: finding, canOpen: canOpen(finding), open: { open(finding) }, dismiss: {
                        InboxHeadsUpDismissals.dismiss(finding.id)
                        recomputeHeadsUp()
                    })
                }
            } header: {
                StyleSectionTitle(title: "Heads Up")
            } footer: {
                Text("Suggestions only. ClearList never books, pays or sends anything for you.").sectionNote()
            }
            .styledRow()
        }
    }

    private func canOpen(_ finding: InboxFinding) -> Bool {
        guard finding.link.kind == "recipe" else { return true }
        guard let id = UUID(uuidString: finding.link.id) else { return false }
        let found = Recipe.find(id, in: modelContext)
        return V2Flags.shell() ? found != nil : found?.list != nil
    }

    private func recomputeLearned() {
        guard V2Flags.shell() else { return }
        let today = InboxLearningStore.today()
        learned = InboxLearnedCard.news(DestinationLearning.rules(store.learning.state, today: today), seen: store.learning.seen,
                                        today: today)
    }

    private func recomputeHeadsUp() { headsUp = InboxHeadsUp.findings(in: modelContext) }

    /// Opens what a heads-up is about: a trip or a recipe's list on Home (the sheet closes first), or a receipt here.
    private func open(_ finding: InboxFinding) {
        guard let id = UUID(uuidString: finding.link.id) else { return }
        switch finding.link.kind {
        case "receipt":
            receipt = (try? modelContext.fetch(FetchDescriptor<Receipt>(predicate: #Predicate { $0.id == id })))?.first
        case "recipe":
            if V2Flags.shell() {
                recipe = Recipe.find(id, in: modelContext)
            } else if let list = Recipe.find(id, in: modelContext)?.list {
                dismiss()
                openList(list.id)
            }
        default:
            dismiss()
            openList(id)
        }
    }

    /// An empty inbox may only be one that couldn't be read, so it says so and can be pulled down too.
    private var emptyState: some View {
        ScrollView {
            VStack(spacing: 0) {
                if store.lastError != nil { refreshError.padding(.horizontal, 16).padding(.top, 8) }
                ContentUnavailableView("Nothing to Review", systemImage: "tray",
                                       description: Text("Things you send to ClearList show up here while they're filed."))
                    .accessibilityIdentifier("inbox-empty")
                    .frame(maxHeight: .infinity)
            }
            .containerRelativeFrame(.vertical, alignment: .top) { height, _ in height }
        }
        .styledCanvas()
        .refreshable { await store.refresh() }
    }

    private var refreshError: some View {
        Text("ClearList couldn't refresh your inbox. Pull down to try again.")
            .appFont(size: 13)
            .foregroundStyle(Color.warningText)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier("inbox-refresh-error")
    }
}
