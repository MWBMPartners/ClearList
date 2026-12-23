//
//  ViewsBillClaimView.swift
//  Clearlist
//
//  The claim screen (holiday plan M7, docs/plans/designs/M7-bills.md §5.5): a bill's lines to tap what you
//  had, how much is still unclaimed, and your total with its breakdown. Managers claim for anyone, edit,
//  close and delete. Every change goes through the bill's store, which refuses what the rules refuse; the
//  reason shows as a toast.
//

import SwiftUI
import SwiftData

/// Which bill a screen is about, and which store holds it.
struct BillRef: Identifiable, Hashable {
    let id: UUID
    var listID: UUID?
    /// True for a bill of a shared list (server rows); false for a personal one (SwiftData).
    var isShared: Bool

    /// The store that holds this bill.
    @MainActor func store(in context: ModelContext) -> BillStore {
        isShared ? SharedBills.shared : LocalBillStore(context: context)
    }
}

extension BillNames {
    /// The names of `listID`'s members, with the signed-in user's id for "You". A stop's members are its trip's.
    @MainActor static func forList(_ listID: UUID?, engine: SharedListSyncEngine? = nil) -> BillNames {
        let engine = engine ?? .shared
        var members: [String: String] = [:]
        if let listID {
            for member in engine.members(of: listID) {
                if let name = member.displayName, !name.isEmpty { members[member.userId] = name }
            }
        }
        return BillNames(members: members, myUserID: SupabaseManager.shared.currentUserId)
    }
}

/// Who a tap claims for: the device's user, or the person a manager chose. Someone who isn't (or is no longer)
/// a manager always claims for themselves.
enum BillClaimTarget {
    static func resolve(claimingFor: UUID?, manages: Bool, in bill: BillSnapshot, myID: UUID?) -> UUID? {
        guard manages, let claimingFor, bill.participant(claimingFor) != nil else { return myID }
        return claimingFor
    }
}

struct BillClaimView: View {
    let ref: BillRef
    /// True when a navigation stack already holds this screen (the bills list); false as a sheet of its own.
    var embedded = false

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    /// Keeps a personal bill's screen live when SwiftData changes under it.
    @Query private var localBills: [Bill]
    @ObservedObject private var engine = SharedListSyncEngine.shared

    /// Who taps claim for (a manager's choice); nil is the device's user.
    @State private var claimingFor: UUID?
    @State private var shareAmongLine: LineRef?
    @State private var editingLine: LineRef?
    @State private var showTotals = false
    @State private var showEditor = false
    @State private var showExpenseEditor = false
    @State private var showSplitRest = false
    @State private var showClose = false
    @State private var showDelete = false
    @State private var lineToDelete: LineRef?
    @State private var toast: String?
    @State private var toastTask: Task<Void, Never>?
    /// Bumped by each change made here, so a personal bill redraws.
    @State private var revision = 0
    @State private var shareImage: SharedImage?

    struct LineRef: Identifiable, Hashable { let id: UUID }

    init(ref: BillRef, embedded: Bool = false) {
        self.ref = ref
        self.embedded = embedded
        let id = ref.id
        _localBills = Query(filter: #Predicate<Bill> { $0.id == id })
    }

    private var store: BillStore { ref.store(in: modelContext) }
    /// Whether the device's user manages this bill now (it can change while the screen is open).
    private var manages: Bool { store.bill(id: ref.id).map(store.canManage) ?? false }
    private var names: BillNames { BillNames.forList(ref.listID, engine: engine) }

    var body: some View {
        let _ = revision
        let _ = localBills.count
        Group {
            if embedded {
                screen
            } else {
                NavigationStack {
                    screen
                        .barsStayPut()
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) {
                                BarButton("Done", systemImage: "checkmark") { dismiss() }
                                    .accessibilityIdentifier("bill-done")
                            }
                        }
                }
            }
        }
        .task {
            if ref.isShared, let listID = ref.listID { SharedBills.shared.open(listID: listID) }
        }
        // A sheet over this screen explains its own refusals; the toast would be hidden under it.
        .billRefusals(listID: ref.listID, billID: ref.id,
                      enabled: !(showTotals || showEditor || shareAmongLine != nil || editingLine != nil)) { show($0) }
        .onChange(of: manages) { _, now in if !now { claimingFor = nil } }
        .sensoryFeedback(.selection, trigger: revision)
    }

    @ViewBuilder private var screen: some View {
        if let bill = store.bill(id: ref.id) {
            content(bill)
        } else {
            ContentUnavailableView("Bill", systemImage: "person.2",
                                   description: Text(BillStoreError.notFound.errorDescription ?? ""))
                .navigationTitle("Bill")
                #if canImport(UIKit)
                .navigationBarTitleDisplayMode(.inline)
                #endif
        }
    }

    // MARK: Screen

    private func content(_ bill: BillSnapshot) -> some View {
        let names = self.names
        let result = bill.result
        let manages = store.canManage(bill)
        let myID = store.myParticipantID(in: bill)
        let target = BillClaimTarget.resolve(claimingFor: claimingFor, manages: manages, in: bill, myID: myID)
        let context = BillRowContext(bill, names: names)
        return ScrollView {
            VStack(spacing: 14) {
                header(bill)
                if let result { progress(bill, result: result) }
                if manages, bill.isOpen { claimingForChips(bill, names: names, myID: myID, target: target) }
                lines(bill, context: context, manages: manages, target: target, canMark: canMark(bill, target: target))
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, 16)
            .readableWidth()
        }
        .stage { $0
            .background(Theme.current.canvas.ignoresSafeArea())
            .safeAreaInset(edge: .bottom, spacing: 0) { totalCard(bill, result: result, names: names, target: target) }
            .overlay(alignment: .bottom) { toastView }
            .navigationTitle(bill.merchant ?? "Bill")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { optionsMenu(bill, result: result, names: names, manages: manages) }
        }
        .stage { $0
            .sheet(item: $shareAmongLine) { line in
                if let current = store.bill(id: ref.id), let model = current.line(line.id) {
                    BillShareAmongSheet(
                        lineName: model.name,
                        people: names.ordered(current).map { (id: $0.id, name: names.name($0), isGuest: $0.isGuest) },
                        hadNone: BillMath.countedHadNone(current.input)[line.id] ?? [],
                        preselected: claimingFor ?? store.myParticipantID(in: current),
                        refusals: (listID: current.listID, billID: current.id)
                    ) { group in
                        act { store in
                            let input = current.input
                            try store.setClaims(BillMath.shareAmong(group, line: line.id, in: input), bill: current.id)
                        }
                    }
                }
            }
            .sheet(item: $editingLine) { line in
                if let current = store.bill(id: ref.id), let model = current.line(line.id) {
                    BillEditLineSheet(line: model, currency: current.currency) { edited in
                        // Only what was changed here, onto the line as it is now.
                        act { store in try BillLineChange.save(original: model, edited: edited, bill: current.id, through: store) }
                    }
                }
            }
            .sheet(isPresented: $showTotals) {
                if let current = store.bill(id: ref.id) { BillTotalsSheet(bill: current, names: names) }
            }
            .sheet(isPresented: $showEditor) {
                NavigationStack {
                    BillEditorView(mode: .edit(ref)) { _ in revision += 1 }
                }
            }
            .sheet(isPresented: $showExpenseEditor) {
                NavigationStack { QuickExpenseSheet(list: nil, editing: ref) { revision += 1; showExpenseEditor = false } }
            }
            .alert("Split the Rest Evenly?", isPresented: $showSplitRest) {
                Button("Split Evenly") {
                    act { store in
                        guard let current = store.bill(id: ref.id) else { return }
                        try store.setClaims(BillMath.splitTheRestEvenly(current.input), bill: current.id)
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(BillText.splitRestMessage(bill, result: result))
            }
        }
        .stage { $0
            .alert("Close This Bill?", isPresented: $showClose) {
                Button("Close Bill") { act { store in try store.close(bill: ref.id) } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("\(MinorUnits.text(result?.unclaimed.total ?? 0, code: bill.currency)) is still unclaimed. Close it anyway?")
            }
            .alert("Delete This Bill?", isPresented: $showDelete) {
                Button("Delete Bill", role: .destructive) {
                    act { store in try store.delete(bill: ref.id) }
                    dismiss()
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(ref.isShared ? "It's removed for everyone on the list." : "This can't be undone.")
            }
            .alert("Delete This Line?", isPresented: Binding(get: { lineToDelete != nil }, set: { if !$0 { lineToDelete = nil } })) {
                Button("Delete Line", role: .destructive) {
                    if let line = lineToDelete { act { store in try store.removeLine(line.id, bill: ref.id) } }
                    lineToDelete = nil
                }
                Button("Cancel", role: .cancel) { lineToDelete = nil }
            } message: {
                Text("Its claims are removed with it.")
            }
            .task(id: summaryKey(bill, result: result)) { await renderShareImage(bill, result: result, names: names) }
        }
    }

    // MARK: Header and progress

    private func header(_ bill: BillSnapshot) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            let when = [BillText.dateText(bill.billDate),
                        bill.mode == .onePaid ? "One Person Paid" : "Everyone Pays at the Table"]
                .compactMap { $0 }.joined(separator: " · ")
            Text(when)
                .font(.app(.subheadline))
                .foregroundStyle(Theme.current.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
            if !bill.isOpen {
                Label("This bill is closed.", systemImage: "lock.fill")
                    .font(.app(.footnote, weight: .semibold))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(Theme.current.field, in: Capsule())
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("bill-closed")
            }
            if let compliance = BillText.compliance(for: bill.source) {
                Label(compliance, systemImage: "info.circle")
                    .font(.app(.footnote))
                    .foregroundStyle(Theme.current.textSecondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("bill-compliance")
            }
        }
    }

    private func progress(_ bill: BillSnapshot, result: BillMath.Result) -> some View {
        let text = BillText.progress(result, currency: bill.currency)
        return VStack(alignment: .leading, spacing: 6) {
            ProgressView(value: min(max(result.claimedFraction, 0), 1))
                .tint(Theme.current.accent)
            Text(text)
                .font(.app(.subheadline, weight: .semibold))
                .foregroundStyle(Theme.current.text)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(text)
        .accessibilityIdentifier("bill-progress")
    }

    // MARK: Claiming For

    private func claimingForChips(_ bill: BillSnapshot, names: BillNames, myID: UUID?, target: UUID?) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Claiming For")
                .font(.app(.footnote, weight: .semibold))
                .foregroundStyle(Theme.current.textSecondary)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    if myID == nil { chip("You", selected: target == nil, id: "bill-claiming-for-You") { claimingFor = nil } }
                    ForEach(names.ordered(bill)) { person in
                        let name = names.name(person)
                        chip(name, selected: target == person.id, id: "bill-claiming-for-\(name)") {
                            claimingFor = person.id == myID ? nil : person.id
                        }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func chip(_ name: String, selected: Bool, id: String, action: @escaping () -> Void) -> some View {
        let theme = Theme.current
        return Button(action: action) {
            Text(name)
                .font(.app(.subheadline, weight: .semibold))
                .foregroundStyle(selected ? theme.onSelection : theme.text)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .frame(minHeight: 44)
                .background(selected ? theme.selection : theme.surface, in: Capsule())
                .overlay(Capsule().strokeBorder(selected ? Color.clear : theme.separator, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier(id)
    }

    // MARK: Lines

    private func lines(_ bill: BillSnapshot, context: BillRowContext, manages: Bool, target: UUID?, canMark: Bool) -> some View {
        LazyVStack(spacing: 8) {
            ForEach(bill.lines) { line in
                let unclaimed = context.unclaimedParts(line: line.id)
                let mine = target.map { context.parts(of: $0, line: line.id) } ?? 0
                let title = BillText.lineTitle(line, currency: bill.currency)
                let total = MinorUnits.text(line.totalMinor, code: bill.currency)
                let highlights = bill.isOpen && unclaimed > 0
                let caption = context.hadNoneCaption(line: line.id)
                let none = context.noneState(line: line, for: target, canMark: canMark)
                BillLineRow(
                    content: .init(
                        title: title, total: total,
                        claimers: context.claimers(line: line.id),
                        unclaimed: unclaimed > 0 ? BillText.unclaimed(unclaimed) : nil,
                        hadNone: caption?.text,
                        hadNoneIsWarning: caption?.isWarning ?? false,
                        noneToggle: none.map {
                            .init(isOn: $0.isOn, showsCapsule: $0.showsCapsule, label: $0.label,
                                  identifier: "bill-had-none-\(line.name)")
                        },
                        accessibilityLabel: "\(title), \(total)",
                        accessibilityValue: context.lineValue(line: line, for: target),
                        identifier: "bill-line-\(line.name)"),
                    isInteractive: bill.isOpen,
                    highlightsUnclaimed: highlights,
                    actions: .init(
                        tap: { claim(line.id) { BillMath.nextTapParts(current: $0.current, available: $0.available) } },
                        claimAll: { claim(line.id) { BillMath.claimAllParts(available: $0.available) } },
                        claimPart: { divisor in claim(line.id) { BillMath.claimPartParts(divisor, available: $0.available) } },
                        unclaim: mine > 0 ? { claim(line.id) { _ in 0 } } : nil,
                        shareAmong: manages ? { shareAmongLine = LineRef(id: line.id) } : nil,
                        edit: manages ? { editingLine = LineRef(id: line.id) } : nil,
                        delete: manages ? { lineToDelete = LineRef(id: line.id) } : nil,
                        toggleNone: none.map { state in { toggleNone(line.id, isOn: state.isOn) } },
                        increment: { claim(line.id) { BillMath.nextWholeUnitParts(current: $0.current, available: $0.available) } },
                        decrement: { claim(line.id) { BillMath.previousWholeUnitParts(current: $0.current) } }))
            }
        }
    }

    // MARK: Your total

    @ViewBuilder
    private func totalCard(_ bill: BillSnapshot, result: BillMath.Result?, names: BillNames, target: UUID?) -> some View {
        if let result {
            let theme = Theme.current
            let share = target.flatMap { result.shares[$0] } ?? BillMath.Share()
            let person = target.flatMap { bill.participant($0) }
            let others = person.map { !names.isMe($0) } ?? false
            let currency = bill.currency
            let accessibilitySize = typeSize.isAccessibilitySize
            let card = VStack(alignment: .leading, spacing: 6) {
                Text(BillText.totalTitle(share.total, currency: currency, name: others ? person.map(names.name) : nil))
                    .font(.app(.title3, weight: .bold))
                    .foregroundStyle(theme.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("bill-your-total")
                breakdownRow("Items", share.items, id: "items", currency: currency)
                breakdownRow("Service", share.service, id: "service", currency: currency)
                breakdownRow("Tip", share.tip, id: "tip", currency: currency)
                breakdownRow("Tax", share.tax, id: "tax", currency: currency)
                breakdownRow("Discount", -share.discount, id: "discount", currency: currency, isDiscount: true)
                if let target, let owe = BillText.oweLine(bill, result: result, person: target, names: names) {
                    noteRow(owe, id: "bill-owe")
                }
                if bill.mode == .payAtTable, let cash = BillText.cashLine(share.total, currency: currency) {
                    noteRow(cash, id: "bill-put-in")
                }
                if result.unclaimed.total > 0 {
                    Text("\(MinorUnits.text(result.unclaimed.total, code: currency)) still unclaimed")
                        .font(.app(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.warningText)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("bill-unclaimed")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            Group {
                if accessibilitySize {
                    ScrollView { card }.frame(maxHeight: 150)
                } else {
                    card
                }
            }
            .background(theme.surface.shadow(.drop(color: .black.opacity(0.12), radius: 8, y: -2)))
            .overlay(alignment: .top) { Rectangle().fill(theme.separator).frame(height: 0.5) }
        }
    }

    @ViewBuilder
    private func breakdownRow(_ title: String, _ amount: Int64, id: String, currency: String, isDiscount: Bool = false) -> some View {
        if amount != 0 {
            HStack(alignment: .firstTextBaseline) {
                Text(title).font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
                Spacer(minLength: 8)
                Text(isDiscount ? "−" + MinorUnits.text(-amount, code: currency) : MinorUnits.text(amount, code: currency))
                    .font(.app(.subheadline)).monospacedDigit()
                    .foregroundStyle(Theme.current.text)
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("bill-breakdown-\(id)")
        }
    }

    private func noteRow(_ text: String, id: String) -> some View {
        Text(text)
            .font(.app(.subheadline, weight: .semibold))
            .foregroundStyle(Theme.current.text)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier(id)
    }

    // MARK: Options

    @ToolbarContentBuilder
    private func optionsMenu(_ bill: BillSnapshot, result: BillMath.Result?, names: BillNames, manages: Bool) -> some ToolbarContent {
        ToolbarItem(placement: .primaryAction) {
            Menu {
                if manages, bill.source == .expense {
                    Button { showExpenseEditor = true } label: { Label("Edit Expense…", systemImage: "pencil") }
                        .accessibilityIdentifier("bill-edit-expense")
                } else if manages, bill.isOpen {
                    Button { showEditor = true } label: { Label("Edit Bill…", systemImage: "pencil") }
                        .accessibilityIdentifier("bill-edit")
                }
                if BillText.offersSplitTheRest(bill, manages: manages) {
                    Button { showSplitRest = true } label: { Label("Split the Rest Evenly", systemImage: "divide.circle") }
                        .accessibilityIdentifier("bill-split-rest")
                }
                Button { showTotals = true } label: { Label("Everyone's Totals", systemImage: "person.2") }
                    .accessibilityIdentifier("bill-people")
                if !ref.isShared, let result {
                    Menu {
                        ShareLink(item: BillText.summary(bill, result: result, names: names)) {
                            Label("Share as Text", systemImage: "text.alignleft")
                        }
                        #if canImport(UIKit)
                        if let shareImage {
                            ShareLink(item: shareImage.image, preview: SharePreview("Bill summary", image: shareImage.image)) {
                                Label("Share as Image", systemImage: "photo")
                            }
                        }
                        #endif
                    } label: {
                        Label("Share Summary", systemImage: "square.and.arrow.up")
                    }
                    .accessibilityIdentifier("bill-share-summary")
                }
                if manages {
                    if bill.isOpen {
                        Button {
                            if let result, result.unclaimed.total > 0 { showClose = true } else { act { store in try store.close(bill: ref.id) } }
                        } label: { Label("Close Bill", systemImage: "lock") }
                            .accessibilityIdentifier("bill-close")
                    } else {
                        Button { act { store in try store.reopen(bill: ref.id) } } label: {
                            Label("Reopen Bill", systemImage: "lock.open")
                        }
                        .accessibilityIdentifier("bill-reopen")
                    }
                    // Destructive, so last, in a section of its own.
                    Section {
                        Button(role: .destructive) { showDelete = true } label: { Label("Delete Bill", systemImage: "trash") }
                            .accessibilityIdentifier("bill-delete")
                    }
                }
            } label: {
                Image(systemName: "ellipsis.circle")
            }
            .accessibilityLabel("Bill Options")
            .accessibilityIdentifier("bill-menu")
        }
    }

    // MARK: Changes

    /// What a claim action needs: what the target has now and could have.
    private struct ClaimState { var current: Int64; var available: Int64 }

    /// Sets the claiming-for person's parts on a line to what `parts` works out (joining the bill first when
    /// the device's user isn't on it yet).
    private func claim(_ line: UUID, _ parts: (ClaimState) -> Int64) {
        act { store in
            guard var bill = store.bill(id: ref.id) else { throw BillStoreError.notFound }
            var who = BillClaimTarget.resolve(claimingFor: claimingFor, manages: store.canManage(bill), in: bill,
                                              myID: store.myParticipantID(in: bill))
            if who == nil {
                guard bill.isOpen else { throw BillStoreError.closed }
                who = try store.addParticipant(.me, bill: bill.id)
                bill = store.bill(id: ref.id) ?? bill
            }
            guard let who else { return }
            guard store.canClaim(for: who, in: bill) else { throw bill.isOpen ? BillStoreError.forbidden : BillStoreError.closed }
            let state = ClaimState(current: bill.parts(of: who, line: line), available: bill.available(for: who, line: line))
            try store.setClaim(parts: parts(state), line: line, participant: who, bill: bill.id)
        }
    }

    /// Whether the claiming-for person may say "I didn't have any" (M9.10): the store's rule (who may mark, the
    /// open bill, the shared extras probe); for the device's user not on the bill yet, an open bill and the probe.
    private func canMark(_ bill: BillSnapshot, target: UUID?) -> Bool {
        if let target { return store.canMarkHadNone(for: target, in: bill) }
        return bill.isOpen && (!ref.isShared || SharedBills.shared.extrasAvailable == true)
    }

    /// Marks or unmarks the claiming-for person (joining the bill first when the device's user isn't on it).
    private func toggleNone(_ line: UUID, isOn: Bool) {
        act { store in
            guard var bill = store.bill(id: ref.id) else { throw BillStoreError.notFound }
            var who = BillClaimTarget.resolve(claimingFor: claimingFor, manages: store.canManage(bill), in: bill,
                                              myID: store.myParticipantID(in: bill))
            if who == nil {
                guard bill.isOpen else { throw BillStoreError.closed }
                who = try store.addParticipant(.me, bill: bill.id)
                bill = store.bill(id: ref.id) ?? bill
            }
            guard let who else { return }
            try store.setHadNone(!isOn, line: line, participant: who, bill: bill.id)
        }
    }

    private func act(_ work: (BillStore) throws -> Void) {
        do {
            try work(store)
            revision += 1
        } catch {
            show(ErrorText.message(for: error))
        }
    }

    private func show(_ message: String) {
        withAnimation { toast = message }
        toastTask?.cancel()
        toastTask = Task {
            try? await Task.sleep(for: .seconds(3.5))
            guard !Task.isCancelled else { return }
            withAnimation { toast = nil }
        }
    }

    @ViewBuilder private var toastView: some View {
        if let toast {
            Text(toast)
                .font(.app(.subheadline, weight: .semibold))
                .foregroundStyle(Color.white)
                .multilineTextAlignment(.leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .background(Color.black.opacity(0.85), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .padding(.horizontal, 16)
                .padding(.bottom, 150)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .accessibilityIdentifier("bill-toast")
                .accessibilityAddTraits(.updatesFrequently)
        }
    }

    // MARK: Share as image

    struct SharedImage {
        #if canImport(UIKit)
        let image: Image
        #endif
    }

    private func summaryKey(_ bill: BillSnapshot, result: BillMath.Result?) -> String {
        guard !ref.isShared, let result else { return "" }
        return BillText.summary(bill, result: result, names: names)
    }

    private func renderShareImage(_ bill: BillSnapshot, result: BillMath.Result?, names: BillNames) async {
        #if canImport(UIKit)
        guard !ref.isShared, let result else { shareImage = nil; return }
        let renderer = ImageRenderer(content: BillSummaryCard(text: BillText.summary(bill, result: result, names: names)))
        renderer.scale = 3
        shareImage = renderer.uiImage.map { SharedImage(image: Image(uiImage: $0)) }
        #endif
    }
}

// MARK: - Edit Line

/// A manager's edit of one line: its name, quantity and price (the line's total).
struct BillEditLineSheet: View {
    let line: BillSnapshot.Line
    let currency: String
    let onSave: (BillSnapshot.Line) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var quantity = 1
    @State private var price = ""
    @State private var loaded = false

    private var minor: Int64? { MinorUnits.parse(price, code: currency) }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    TextField("Item", text: $name)
                        .accessibilityIdentifier("bill-edit-line-name")
                    Stepper(value: $quantity, in: 1...Int(BillMath.maxQuantity)) {
                        Text("Quantity: \(quantity)").monospacedDigit()
                    }
                    .styledStepper()
                    .accessibilityIdentifier("bill-edit-line-quantity")
                    TextField("Price", text: $price)
                    #if canImport(UIKit)
                        .keyboardType(.decimalPad)
                    #endif
                        .accessibilityIdentifier("bill-edit-line-price")
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Edit Line")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        guard let total = minor else { return }
                        var edited = line
                        edited.name = name
                        edited.quantity = Int64(quantity)
                        edited.totalMinor = total
                        if let unit = line.unitPriceMinor, unit * edited.quantity != total { edited.unitPriceMinor = nil }
                        onSave(edited)
                        dismiss()
                    }
                    .fontWeight(.semibold)
                    .disabled(minor == nil || name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .onAppear {
                guard !loaded else { return }
                loaded = true
                name = line.name
                quantity = Int(line.quantity)
                price = BillAmountText.plain(line.totalMinor, code: currency)
            }
        }
        .presentationDetents([.medium])
    }
}
