//
//  ViewsRecurringBillsView.swift
//  Clearlist
//
//  Recurring bills (holiday plan M8, docs/plans/designs/M8-balances.md §7, §9.7): rent or a bill a shared list
//  splits the same way every time. The template is the server's; whichever owner's or editor's phone is next
//  online makes each bill on its date. Pushed from the bills screen's More menu.
//

import SwiftUI

struct RecurringBillsView: View {
    let list: ClearList

    @State private var editing: EditorRequest?
    @State private var errorMessage: String?

    struct EditorRequest: Identifiable {
        let id = UUID()
        /// Nil for a new template.
        var template: RecurrenceSnapshot?
    }

    private var shared: SharedBills { SharedBills.shared }

    var body: some View {
        let templates = shared.recurrences(listID: list.id)
        Group {
            if templates.isEmpty {
                ContentUnavailableView("No Recurring Bills", systemImage: "repeat",
                                       description: Text("Add rent or a bill you share the same way every time."))
                    .accessibilityIdentifier("recurring-empty")
            } else {
                List {
                    ForEach(templates) { template in row(template) }
                        .styledRow()
                }
                .styledList()
            }
        }
        .navigationTitle("Recurring Bills")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            if shared.canCreateRecurrence(listID: list.id) {
                #if canImport(UIKit)
                ToolbarItem(placement: .topBarTrailing) {
                    Button { editing = EditorRequest(template: nil) } label: { BarIcon("Add Recurring Bill", systemImage: "plus") }
                        .accessibilityIdentifier("recurring-add")
                }
                #else
                ToolbarItem(placement: .automatic) {
                    Button { editing = EditorRequest(template: nil) } label: { Label("Add Recurring Bill", systemImage: "plus") }
                        .accessibilityIdentifier("recurring-add")
                }
                #endif
            }
        }
        .sheet(item: $editing) { request in
            NavigationStack { RecurringBillEditor(list: list, template: request.template) { editing = nil } }
        }
        .billRefusals(listID: list.id, billID: nil, enabled: editing == nil) { errorMessage = $0 }
        .alert("Couldn't Change This Recurring Bill", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(errorMessage ?? "")
        }
        .task { shared.open(listID: list.id) }
    }

    private func row(_ template: RecurrenceSnapshot) -> some View {
        let interval = RecurringInterval(rawValue: template.repeats)?.displayName ?? template.repeats
        let amount = MinorUnits.text(template.amountMinor, code: template.currency)
        let second = template.paused
            ? "\(amount) · \(interval) · Paused"
            : "\(amount) · \(interval) · Next \(BillText.dateText(template.nextDue) ?? template.nextDue)"
        return Button { editing = EditorRequest(template: template) } label: {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(template.name).font(.app(.body, weight: .semibold)).foregroundStyle(Theme.current.text)
                    Text(second).font(.app(.subheadline)).foregroundStyle(Theme.current.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.forward")
                    .font(.app(.footnote, weight: .semibold))
                    .foregroundStyle(Theme.current.textTertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(template.name), \(second)")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("recurring-row-\(template.name)")
    }
}

/// One template: a new one, or an existing one its managers edit (others see it read-only).
struct RecurringBillEditor: View {
    let list: ClearList
    let template: RecurrenceSnapshot?
    let onDone: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var form: ExpenseForm
    @State private var repeats = RecurringInterval.monthly.rawValue
    @State private var paused = false
    @State private var showAddGuest = false
    @State private var guestName = ""
    @State private var showDelete = false
    @State private var errorMessage: String?
    @State private var loaded = false

    init(list: ClearList, template: RecurrenceSnapshot?, onDone: @escaping () -> Void) {
        self.list = list
        self.template = template
        self.onDone = onDone
        _form = State(initialValue: ExpenseForm(currency: CurrencyFormat.currencyCode, date: RecurrenceDates.today(),
                                                people: QuickExpenseSheet.people(of: list.id)))
    }

    private enum Field: Hashable { case name, amount }
    @FocusState private var focus: Field?
    /// The fields the person has been in, so a fresh form isn't red.
    @State private var visited: Set<Field> = []

    private var shared: SharedBills { SharedBills.shared }
    private var canEdit: Bool { template.map(shared.canManage) ?? shared.canCreateRecurrence(listID: list.id) }

    private var draft: RecurrenceDraft? {
        guard let amount = form.amountMinor else { return nil }
        let split = form.included
        return RecurrenceDraft(name: form.name, amountMinor: amount, currency: form.currency, repeats: repeats, anchorDate: form.date,
                               payer: form.effectivePayer, people: split.map(\.key), weights: form.byShares ? split.map(\.shares) : nil,
                               paused: paused)
    }

    /// An edit that keeps the schedule keeps the first date, however long ago (only a new schedule needs a recent one).
    private var problems: [RecurrenceDraft.Problem] { draft?.validate(today: RecurrenceDates.today(), editing: template) ?? [.amount] }

    var body: some View {
        Form {
            Section {
                TextField("Rent", text: $form.name)
                    .accessibilityLabel("Name")
                    .accessibilityIdentifier("recurring-name")
                    .focused($focus, equals: .name)
                if problems.contains(.name) && visited.contains(.name) {
                    FieldHint(text: ExpenseForm.nameHint, id: "recurring-name-hint")
                }
                HStack {
                    Text("Amount")
                    Spacer(minLength: 8)
                    TextField("0.00", text: $form.amountText)
                        #if canImport(UIKit)
                        .keyboardType(.decimalPad)
                        #endif
                        .multilineTextAlignment(.trailing)
                        .accessibilityLabel("Amount")
                        .accessibilityIdentifier("recurring-amount")
                        .focused($focus, equals: .amount)
                }
                if problems.contains(.amount) && (visited.contains(.amount) || !form.amountText.isEmpty) {
                    FieldHint(text: ExpenseForm.amountHint(currency: form.currency), id: "recurring-amount-hint")
                }
                NavigationLink {
                    Pushed { CurrencyPickerView(selection: $form.currency) }
                } label: {
                    LabeledContent("Currency", value: form.currency)
                }
                .accessibilityIdentifier("recurring-currency")
                Picker("Repeats", selection: $repeats) {
                    ForEach(RecurringInterval.allCases) { Text($0.displayName).tag($0.rawValue) }
                }
                .pickerStyle(.menu)
                .accessibilityIdentifier("recurring-repeats")
                DatePicker("First Bill", selection: Binding(
                    get: { BillDates.date(from: form.date) ?? Date() },
                    set: { form.date = BillDates.string(from: $0) ?? form.date }),
                           in: firstBillRange, displayedComponents: .date)
                    .accessibilityIdentifier("recurring-first")
            }
            .styledRow()
            Section {
                Picker("Paid By", selection: Binding(get: { form.effectivePayer ?? .me }, set: { form.payer = $0 })) {
                    ForEach(form.people) { Text($0.name).tag($0.key) }
                }
                .accessibilityIdentifier("recurring-payer")
            }
            .styledRow()
            Section {
                ForEach($form.people) { $person in personRow($person) }
                Button { showAddGuest = true } label: { Label("Add Guest…", systemImage: "person.badge.plus") }
                    .accessibilityIdentifier("recurring-add-guest")
                Picker("Split", selection: $form.byShares) {
                    Text("Equally").tag(false)
                    Text("By Shares").tag(true)
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("recurring-split")
            } header: {
                Text("Split Between")
            } footer: {
                Text("Each bill is added on its date, the next time someone on the list opens it.")
            }
            .styledRow()
            if template != nil, canEdit {
                Section {
                    Toggle("Pause", isOn: $paused).accessibilityIdentifier("recurring-paused")
                    Button("Delete Recurring Bill", role: .destructive) { showDelete = true }
                        .accessibilityIdentifier("recurring-delete")
                }
                .styledRow()
            }
        }
        .styledList()
        .onChange(of: focus) { old, _ in if let old { visited.insert(old) } }
        .disabled(!canEdit)
        .navigationTitle(template == nil ? "New Recurring Bill" : "Edit Recurring Bill")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                BarButton("Cancel", systemImage: "xmark") { dismiss(); onDone() }
            }
            if canEdit {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save)
                        .fontWeight(.semibold)
                        .disabled(!problems.isEmpty)
                        .accessibilityIdentifier("recurring-save")
                }
            }
        }
        .onAppear(perform: load)
        .alert("Add Guest", isPresented: $showAddGuest) {
            TextField("Name", text: $guestName)
            Button("Add") {
                form.addGuest(guestName)
                guestName = ""
            }
            Button("Cancel", role: .cancel) { guestName = "" }
        }
        .alert("Delete This Recurring Bill?", isPresented: $showDelete) {
            Button("Delete", role: .destructive) { delete() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Bills it already added stay.")
        }
        .alert("Couldn't Save This Recurring Bill", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(errorMessage ?? "")
        }
    }

    /// From 62 days ago to a year ahead (§7: "Choose a first date within a year").
    private var firstBillRange: ClosedRange<Date> {
        let today = BillDates.date(from: RecurrenceDates.today()) ?? Date()
        let calendar = BillDates.calendar
        let low = calendar.date(byAdding: .day, value: RecurrenceDraft.earliestDays, to: today) ?? today
        let high = calendar.date(byAdding: .day, value: RecurrenceDraft.latestDays, to: today) ?? today
        // An existing template may already be older than the window.
        let own = BillDates.date(from: form.date) ?? today
        return min(low, own)...max(high, own)
    }

    @ViewBuilder
    private func personRow(_ person: Binding<ExpenseForm.Person>) -> some View {
        let value = person.wrappedValue
        VStack(alignment: .leading, spacing: 4) {
            Toggle(isOn: person.included) {
                HStack(spacing: 6) {
                    Text(value.name)
                    if value.isGuest { GuestBadge() }
                }
            }
            .accessibilityIdentifier("recurring-person-\(value.name)")
            if form.byShares, value.included {
                Stepper(value: person.shares, in: 1...QuickExpense.maxShares) {
                    HStack {
                        Text("Shares")
                        Spacer(minLength: 8)
                        Text(ExpenseForm.sharesText(value.shares)).foregroundStyle(Theme.current.textSecondary)
                    }
                }
                .styledStepper()
                .accessibilityValue(ExpenseForm.sharesText(value.shares))
                .accessibilityIdentifier("recurring-shares-\(value.name)")
            }
        }
    }

    private func load() {
        guard !loaded else { return }
        loaded = true
        guard let template else { return }
        let me = SupabaseManager.shared.currentUserId?.lowercased()
        let draft = RecurrenceDraft(template)
        func person(_ value: BillPerson) -> BillPerson {
            if case .member(let id) = value, id == me { return .me }
            return value
        }
        form.name = draft.name
        form.amountText = PaymentLinks.amountText(draft.amountMinor, code: draft.currency)
        form.currency = draft.currency
        form.date = draft.anchorDate
        repeats = draft.repeats
        paused = draft.paused
        for index in form.people.indices { form.people[index].included = false }
        for (offset, entry) in draft.people.enumerated() {
            let key = person(entry)
            if !form.people.contains(where: { $0.key == key }), case .guest(let name) = key { form.addGuest(name) }
            if let index = form.people.firstIndex(where: { $0.key == key }) {
                form.people[index].included = true
                form.people[index].shares = min(max(draft.weights?[offset] ?? 1, 1), QuickExpense.maxShares)
            }
        }
        if let weights = draft.weights, Set(weights).count > 1 { form.byShares = true }
        if let payer = draft.payer { form.payer = person(payer) }
    }

    private func save() {
        guard let draft else { return }
        do {
            if let template {
                try shared.updateRecurrence(draft, id: template.id)
            } else {
                try shared.createRecurrence(draft, listID: list.id)
            }
            dismiss()
            onDone()
        } catch {
            errorMessage = ErrorText.message(for: error)
        }
    }

    private func delete() {
        guard let template else { return }
        do {
            try shared.deleteRecurrence(template.id)
            dismiss()
            onDone()
        } catch {
            errorMessage = ErrorText.message(for: error)
        }
    }
}
