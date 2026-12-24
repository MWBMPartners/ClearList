//
//  ViewsBillEditorView.swift
//  Clearlist
//
//  The bill editor (holiday plan M7, docs/plans/designs/M7-bills.md §5.4): a scan's lines to check, a bill
//  typed by hand, or a saved bill's lines, extras, people and payer for a manager to change. It holds a
//  `BillEditorForm` and saves through the bill's store. Shown inside a navigation stack the caller owns.
//

import SwiftUI
import SwiftData

struct BillEditorView: View {
    enum Mode {
        /// A new bill from a scan's or an empty draft, on `list` (nil: a personal bill from Receipts).
        case new(BillDraft, list: ClearList?)
        /// A saved bill, by its managers while it is open.
        case edit(BillRef)
    }

    let mode: Mode
    /// Why the AI didn't read the scan, shown above the form.
    var aiFallbackMessage: String? = nil
    /// A grocery split's people and what matched (M9.9): the editor then shows `Who Had What`.
    var grocery: GrocerySplitPrepared? = nil
    /// The server already has a split of this receipt: the caller shows "This receipt is already split."
    var onAlreadySplit: (() -> Void)? = nil
    /// Called once the bill is saved (a new bill: the caller dismisses; an edit: the editor does).
    let onSaved: (BillRef) -> Void

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query(sort: \HouseholdMember.createdAt) private var household: [HouseholdMember]

    @State private var form = BillEditorForm()
    @State private var loaded = false
    /// Once the bill is saved, Save Bill is off while the editor closes, so a second tap can't save it again.
    @State private var saveLatch = BillSaveLatch()
    @State private var showAddGuest = false
    @State private var guestName = ""
    @State private var removal: BillEditorForm.Person.Key?
    @State private var showDiscard = false
    @State private var errorMessage: String?
    /// What a save left out (someone else's change got there first); shown once, then the editor closes.
    @State private var skippedNote: String?

    init(mode: Mode, aiFallbackMessage: String? = nil, grocery: GrocerySplitPrepared? = nil,
         onAlreadySplit: (() -> Void)? = nil, onSaved: @escaping (BillRef) -> Void) {
        self.mode = mode
        self.aiFallbackMessage = aiFallbackMessage
        self.grocery = grocery
        self.onAlreadySplit = onAlreadySplit
        self.onSaved = onSaved
        if case let .new(draft, list) = mode {
            if let grocery {
                _form = State(initialValue: BillEditorForm(draft: draft, people: grocery.formPeople, grocery: grocery.note))
            } else {
                _form = State(initialValue: BillEditorForm(draft: draft, people: Self.members(of: list?.isSharedRemotely == true ? list?.id : nil)))
            }
            _loaded = State(initialValue: true)
        }
    }

    private var isNew: Bool { if case .new = mode { true } else { false } }
    private var listID: UUID? {
        switch mode {
        case .new(_, let list): list?.id
        case .edit(let ref): ref.listID
        }
    }
    /// A new bill that holds a scan or typing is kept behind a question; a grocery split's receipt stays on its list.
    private var needsDiscardCheck: Bool { isNew && grocery == nil && form.hasEntries }
    private var editedBillID: UUID? { if case .edit(let ref) = mode { ref.id } else { nil } }
    private var isShared: Bool {
        switch mode {
        case .new(_, let list): list?.isSharedRemotely == true
        case .edit(let ref): ref.isShared
        }
    }

    /// The people a new bill starts with: the device's user, and a shared list's other members (a stop's are its
    /// trip's).
    @MainActor private static func members(of sharedListID: UUID?) -> [BillEditorForm.Person] {
        var people = [BillEditorForm.Person(key: .me, name: "You")]
        guard let sharedListID else { return people }
        let me = SupabaseManager.shared.currentUserId?.lowercased()
        for member in SharedListSyncEngine.shared.members(of: sharedListID) where member.userId.lowercased() != me {
            let name = member.displayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            people.append(.init(key: .member(member.userId.lowercased()), name: name.isEmpty ? "Member" : name))
        }
        return people
    }

    var body: some View {
        Form {
            #if canImport(UIKit)
            if let aiFallbackMessage {
                Section { ReceiptAIFallbackBanner(message: aiFallbackMessage, isBill: true) }
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets())
            }
            #endif
            whereAndWhen
            linesSection
            if form.isGrocerySplit { whoHadWhatSection }
            extrasSection
            totalsSection
            peopleSection
            payingSection
        }
        .stage { $0
            .styledList()
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(isNew ? (form.isGrocerySplit ? "Split Receipt" : "New Bill") : "Edit Bill")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") {
                        if needsDiscardCheck { showDiscard = true } else { dismiss() }
                    }
                    .accessibilityIdentifier("bill-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save Bill", action: save)
                        .fontWeight(.semibold)
                        .disabled(!saveLatch.allows(form))
                        .accessibilityIdentifier("bill-save")
                }
            }
            .onAppear(perform: loadIfNeeded)
        }
        .stage { $0
            .interactiveDismissDisabled(needsDiscardCheck)
            .confirmationDialog("Discard This Bill?", isPresented: $showDiscard, titleVisibility: .visible) {
                Button("Discard Bill", role: .destructive) { dismiss() }
                Button("Keep Editing", role: .cancel) {}
            }
            .onChange(of: form) { _, new in
                // An amount past the bound shows the bound it is stored as, not what was typed.
                var clamped = new
                clamped.clampOversizedAmounts()
                if clamped != new { form = clamped }
            }
            .billRefusals(listID: listID, billID: isNew ? nil : editedBillID, enabled: !isNew) { errorMessage = $0 }
            .alert("Add Guest", isPresented: $showAddGuest) {
                TextField("Name", text: $guestName)
                Button("Add") {
                    form.addGuest(guestName)
                    guestName = ""
                }
                Button("Cancel", role: .cancel) { guestName = "" }
            }
            .alert("Remove \(removalName)?", isPresented: Binding(
                get: { removal != nil }, set: { if !$0 { removal = nil } })
            ) {
                Button("Remove", role: .destructive) {
                    if let removal { apply(removal: removal) }
                    removal = nil
                }
                Button("Cancel", role: .cancel) { removal = nil }
            } message: {
                Text("Their claims become unclaimed.")
            }
        }
        .stage { $0
            .alert("Saved, With a Note", isPresented: Binding(
                get: { skippedNote != nil }, set: { if !$0 { skippedNote = nil } })
            ) {
                Button("OK", role: .cancel) { dismiss() }
            } message: {
                Text(skippedNote ?? "")
            }
            .alert("Couldn't Save This Bill", isPresented: Binding(
                get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })
            ) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(errorMessage ?? "")
            }
        }
    }

    // MARK: Sections

    private var whereAndWhen: some View {
        Section {
            TextField("Restaurant or shop", text: $form.merchant)
                .accessibilityIdentifier("bill-merchant")
            if let date = form.date {
                HStack {
                    DatePicker("Date", selection: Binding(get: { date }, set: { form.date = $0 }),
                               in: BillDates.earliest..., displayedComponents: .date)
                        .accessibilityIdentifier("bill-date")
                    Button { form.date = nil } label: {
                        Image(systemName: "xmark.circle.fill").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                    }
                        .buttonStyle(.borderless)
                        .foregroundStyle(Theme.current.textSecondary)
                        .accessibilityLabel("Remove Date")
                        .accessibilityIdentifier("bill-date-remove")
                }
            } else {
                Button("Add Date") { form.date = Date() }
                    .accessibilityIdentifier("bill-date")
            }
            NavigationLink {
                Pushed { CurrencyPickerView(selection: $form.currency) }
            } label: {
                LabeledContent("Currency", value: form.currency)
            }
            .accessibilityIdentifier("bill-currency")
        } header: {
            Text("Where and When")
        } footer: {
            if form.source == .scan, !form.currencyFromReceipt {
                Text("Check the currency: it wasn't printed on the bill.")
            }
        }
        .styledRow()
    }

    private var linesSection: some View {
        Section("Lines") {
            ForEach(Array(form.lines.enumerated()), id: \.element.id) { index, line in
                lineRow(index: index, id: line.id)
                    .swipeActions {
                        Button(role: .destructive) { form.lines.removeAll { $0.id == line.id } } label: {
                            Label("Delete Line", systemImage: "trash")
                        }
                    }
            }
            Button { form.lines.append(.init()) } label: { Label("Add Line", systemImage: "plus.circle.fill") }
                .accessibilityIdentifier("bill-add-line")
            if form.hasTooManyLines {
                Text(BillStoreError.tooManyLines.errorDescription ?? "")
                    .font(.app(.footnote))
                    .foregroundStyle(Color.warningText)
                    .accessibilityIdentifier("bill-too-many-lines")
            }
        }
        .styledRow()
    }

    private func lineBinding(_ id: UUID) -> Binding<BillEditorForm.Line> {
        Binding(
            get: { form.lines.first { $0.id == id } ?? .init(id: id) },
            set: { new in if let index = form.lines.firstIndex(where: { $0.id == id }) { form.lines[index] = new } })
    }

    private func lineRow(index: Int, id: UUID) -> some View {
        let line = lineBinding(id)
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 12))
        return VStack(alignment: .leading, spacing: 8) {
            TextField("Item", text: line.name)
                .accessibilityIdentifier("bill-line-name-\(index)")
            layout {
                HStack(spacing: 8) {
                    TextField("Qty", value: Binding(
                        get: { line.wrappedValue.quantity },
                        set: { line.wrappedValue.quantity = min(max($0, 1), 999) }), format: .number.grouping(.never))
                        #if canImport(UIKit)
                        .keyboardType(.numberPad)
                        #endif
                        .multilineTextAlignment(.center)
                        .frame(minWidth: 40, maxWidth: 56)
                        .accessibilityLabel("Quantity")
                        .accessibilityIdentifier("bill-line-quantity-\(index)")
                    Stepper("Quantity", value: Binding(
                        get: { line.wrappedValue.quantity }, set: { line.wrappedValue.quantity = $0 }), in: 1...999)
                        .styledStepper()
                        .labelsHidden()
                        .accessibilityIdentifier("bill-line-stepper-\(index)")
                }
                if !typeSize.isAccessibilitySize { Spacer(minLength: 0) }
                TextField("Price", text: line.totalText)
                    #if canImport(UIKit)
                    .keyboardType(.decimalPad)
                    #endif
                    .multilineTextAlignment(typeSize.isAccessibilitySize ? .leading : .trailing)
                    .accessibilityIdentifier("bill-line-total-\(index)")
            }
        }
    }

    private var extrasSection: some View {
        Section {
            extraRow("Service", text: $form.serviceText, split: $form.serviceSplit, id: "service")
            extraRow("Tip", text: $form.tipText, split: $form.tipSplit, id: "tip")
            extraRow("Tax Added", text: $form.taxText, split: $form.taxSplit, id: "tax")
            extraRow("Discount", text: $form.discountText, split: $form.discountSplit, id: "discount")
        } header: {
            Text("Extras")
        } footer: {
            if let included = form.taxIncludedMinor, included > 0 {
                Text("VAT of \(MinorUnits.text(included, code: form.currency)) is already in the prices.")
            }
        }
        .styledRow()
    }

    // MARK: Who had what (grocery split, M9.9)

    private var whoHadWhatSection: some View {
        Section {
            ForEach(Array(form.namedLines.enumerated()), id: \.element.id) { index, line in
                assignRow(index: index, line: line)
            }
        } header: {
            Text("Who Had What")
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                if let note = form.grocery {
                    Text("\(note.matchedLines) of \(note.totalLines) lines matched to the list.")
                        .accessibilityIdentifier("bill-split-matched")
                }
                Text("Items go to whoever they're assigned to, or whoever added them. The rest stay unclaimed for people to pick.")
                if form.grocery?.offline == true {
                    Text("You're offline, so items are matched to who added them by name.")
                        .accessibilityIdentifier("bill-split-offline")
                }
            }
        }
        .styledRow()
    }

    /// One element per line: its name, the menu's label as the value, and the hint.
    private func assignRow(index: Int, line: BillEditorForm.Line) -> some View {
        let text = form.assignmentText(for: line)
        let unclaimed = form.assignees(of: line).isEmpty
        let stacked = typeSize.isAccessibilitySize
        let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6)) : AnyLayout(HStackLayout(spacing: 12))
        return Menu {
            Button { form.assign(line.id, to: []) } label: {
                if unclaimed { Label("Unclaimed", systemImage: "checkmark") } else { Text("Unclaimed") }
            }
            ForEach(form.included) { person in
                Button { form.assign(line.id, to: [person.key]) } label: {
                    if form.isOnlyAssignee(person, of: line) { Label(person.name, systemImage: "checkmark") } else { Text(person.name) }
                }
            }
            Button { form.assignEveryone(line.id) } label: {
                if form.isEveryoneAssigned(line) { Label("Everyone", systemImage: "checkmark") } else { Text("Everyone") }
            }
        } label: {
            layout {
                Text(line.name)
                    .foregroundStyle(Theme.current.text)
                    .lineLimit(stacked ? nil : 2)
                    .truncationMode(.tail)
                if !stacked { Spacer(minLength: 8) }
                Text(text)
                    .foregroundStyle(unclaimed ? Color.warningText : Theme.current.textSecondary)
                    .multilineTextAlignment(stacked ? .leading : .trailing)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        // The menu is already one element (a button that opens it); a new element over it would read as text, not
        // as something VoiceOver can open.
        .accessibilityLabel(line.name)
        .accessibilityValue(text)
        .accessibilityHint("Double-tap to choose who had it.")
        .accessibilityIdentifier("bill-assign-\(index)")
    }

    private func extraRow(_ title: String, text: Binding<String>, split: Binding<BillSplit>, id: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(title)
                Spacer(minLength: 8)
                TextField("0", text: text)
                    #if canImport(UIKit)
                    .keyboardType(.decimalPad)
                    #endif
                    .multilineTextAlignment(.trailing)
                    .accessibilityLabel(title)
                    .accessibilityIdentifier("bill-\(id)")
            }
            Picker("Split", selection: split) {
                Text("By What They Had").tag(BillSplit.proRata)
                Text("Equally").tag(BillSplit.equal)
            }
            .pickerStyle(.menu)
            .font(.app(.subheadline))
            .accessibilityIdentifier("bill-split-\(id)")
        }
    }

    private var totalsSection: some View {
        let problems = form.problems()
        return Section {
            HStack {
                Text("Lines Total")
                Spacer(minLength: 8)
                Text(MinorUnits.text(form.linesTotal(), code: form.currency)).monospacedDigit()
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("bill-lines-total")
            HStack {
                Text("Bill Total").fontWeight(.semibold)
                Spacer(minLength: 8)
                Text(form.billTotal().map { MinorUnits.text($0, code: form.currency) } ?? "—")
                    .fontWeight(.semibold).monospacedDigit()
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("bill-total")
            ForEach(problems, id: \.self) { problem in
                switch problem {
                case .totalMismatch(let printed, _):
                    Text("The receipt says \(MinorUnits.text(printed, code: form.currency)). Check the lines and extras.")
                        .font(.app(.footnote))
                        .foregroundStyle(Color.warningText)
                        .accessibilityIdentifier("bill-total-mismatch")
                case .discountExceedsItems:
                    Text("The discount can't be more than the lines.")
                        .font(.app(.footnote))
                        .foregroundStyle(Color.warningText)
                        .accessibilityIdentifier("bill-discount-too-big")
                case .tooLarge:
                    Text(BillStoreError.tooLarge.errorDescription ?? "")
                        .font(.app(.footnote))
                        .foregroundStyle(Color.warningText)
                        .accessibilityIdentifier("bill-too-large")
                default:
                    EmptyView()
                }
            }
        }
        .styledRow()
    }

    private var peopleSection: some View {
        Section("Who Was There?") {
            ForEach($form.people) { $person in
                personRow($person)
            }
            Button { showAddGuest = true } label: { Label("Add Guest…", systemImage: "person.badge.plus") }
                .accessibilityIdentifier("bill-add-guest")
            if !suggestions.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(suggestions, id: \.self) { name in
                            Button("+ \(name)") { form.addGuest(name) }
                                .buttonStyle(.bordered)
                                .accessibilityIdentifier("bill-suggest-\(name)")
                        }
                    }
                }
            }
        }
        .styledRow()
    }

    @ViewBuilder
    private func personRow(_ person: Binding<BillEditorForm.Person>) -> some View {
        let value = person.wrappedValue
        if value.isGuest {
            HStack {
                Text(value.name)
                GuestBadge()
                Spacer()
            }
            .accessibilityElement(children: .combine)
            .swipeActions {
                Button(role: .destructive) { requestRemoval(value.key) } label: { Label("Remove", systemImage: "trash") }
            }
        } else {
            Toggle(isOn: Binding(get: { person.wrappedValue.included }, set: { on in
                if on { person.wrappedValue.included = true } else { requestRemoval(value.key) }
            })) {
                Text(value.name)
            }
            .disabled(value.isMe && isNew)
            .accessibilityIdentifier("bill-person-\(value.name)")
        }
    }

    private var payingSection: some View {
        Section("Who's Paying?") {
            Picker("Who's Paying?", selection: $form.mode) {
                Text("One Person Paid").tag(BillMode.onePaid)
                Text("Everyone Pays at the Table").tag(BillMode.payAtTable)
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .accessibilityIdentifier("bill-mode")
            if form.mode == .onePaid {
                Picker("Paid By", selection: Binding(get: { form.effectivePayer }, set: { form.payer = $0 })) {
                    ForEach(form.included) { person in
                        Text(person.name).tag(person.key)
                    }
                }
                .accessibilityIdentifier("bill-payer")
            }
        }
        .styledRow()
    }

    // MARK: People

    private var removalName: String { form.people.first { $0.key == removal }?.name ?? "" }

    /// Guest names worth offering: those on this list's other bills, or (personal) the household's.
    private var suggestions: [String] {
        let taken = Set(form.people.map { $0.name.lowercased() })
        var names: [String] = []
        if isShared, let listID {
            for bill in SharedBills.shared.bills(listID: listID) {
                for place in bill.participants where place.isGuest { if let name = place.name { names.append(name) } }
            }
        } else {
            names = household.filter { !$0.isCurrentUser }.map(\.name)
        }
        var seen = Set<String>()
        return names.filter { !$0.isEmpty && !taken.contains($0.lowercased()) && seen.insert($0.lowercased()).inserted }.prefix(6).map { $0 }
    }

    private func requestRemoval(_ key: BillEditorForm.Person.Key) {
        guard let person = form.people.first(where: { $0.key == key }) else { return }
        if person.participantID != nil, person.hasClaims {
            removal = key
        } else {
            apply(removal: key)
        }
    }

    private func apply(removal key: BillEditorForm.Person.Key) {
        guard let index = form.people.firstIndex(where: { $0.key == key }) else { return }
        if form.people[index].isGuest, form.people[index].participantID == nil {
            form.people.remove(at: index)
        } else {
            form.people[index].included = false
        }
    }

    // MARK: Loading and saving

    private func loadIfNeeded() {
        guard !loaded, case let .edit(ref) = mode else { return }
        loaded = true
        guard let bill = ref.store(in: modelContext).bill(id: ref.id) else { return }
        let names = BillNames.forList(ref.listID, engine: engine)
        var others: [BillEditorForm.Person] = []
        if ref.isShared, let listID = ref.listID {
            for member in engine.members(of: listID) {
                let id = member.userId.lowercased()
                if id == names.myUserID { continue }
                others.append(.init(key: .member(id), name: member.displayName ?? "Member", included: false))
            }
        }
        form = BillEditorForm(bill: bill, names: names, others: others)
    }

    private func save() {
        guard saveLatch.allows(form) else { return }
        do {
            switch mode {
            case .new(_, let list):
                let store = BillStores.store(for: list, context: modelContext)
                let payer = form.mode == .onePaid ? form.included.first { $0.key == form.effectivePayer }?.person : nil
                let bill = try store.create(draft: form.draft(), listID: list?.id, people: form.billPeople,
                                            payer: payer, mode: form.mode)
                saveLatch.landed()
                onSaved(BillRef(id: bill.id, listID: list?.id, isShared: list?.isSharedRemotely == true))
            case .edit(let ref):
                let outcome = try form.save(through: ref.store(in: modelContext), bill: ref.id)
                saveLatch.landed()
                onSaved(ref)
                if outcome.skipped.isEmpty {
                    dismiss()
                } else {
                    skippedNote = outcome.skipped.joined(separator: "\n")
                }
            }
        } catch BillStoreError.alreadySplit where onAlreadySplit != nil {
            onAlreadySplit?()
        } catch {
            errorMessage = ErrorText.message(for: error)
        }
    }
}
