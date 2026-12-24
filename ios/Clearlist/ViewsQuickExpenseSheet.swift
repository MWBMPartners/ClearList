//
//  ViewsQuickExpenseSheet.swift
//  Clearlist
//
//  Add Expense (holiday plan M8, docs/plans/designs/M8-balances.md §9.5): "I paid £40 for the taxi, split between
//  Sam, Alex and me". An expense is a bill, not a settlement: it's saved closed, so nobody picks anything and
//  nobody has to confirm it. Shown inside a navigation stack the caller owns.
//

import SwiftUI
import SwiftData

struct QuickExpenseSheet: View {
    /// The list it goes on (nil: a personal expense that belongs to no list).
    let list: ClearList?
    /// A saved expense being edited (managers).
    var editing: BillRef? = nil
    let onDone: () -> Void

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared

    @State private var form: ExpenseForm
    @State private var billID: UUID
    @State private var showAddGuest = false
    @State private var guestName = ""
    @State private var errorMessage: String?
    @State private var saved = false
    @State private var loaded = false
    /// F3 §8: a new expense starts in its name, and Return moves to the amount.
    private enum Field: Hashable { case name, amount }
    @FocusState private var focus: Field?
    /// The fields the person has been in, so a fresh form isn't red.
    @State private var visited: Set<Field> = []

    init(list: ClearList?, editing: BillRef? = nil, onDone: @escaping () -> Void) {
        self.list = list
        self.editing = editing
        self.onDone = onDone
        _billID = State(initialValue: editing?.id ?? UUID())
        let shared = list?.isSharedRemotely == true
        _form = State(initialValue: ExpenseForm(currency: CurrencyFormat.currencyCode, date: RecurrenceDates.today(),
                                                people: Self.people(of: shared ? list?.id : nil)))
    }

    private var isShared: Bool { list?.isSharedRemotely == true }
    private var store: BillStore { BillStores.store(for: list, context: modelContext) }

    /// You first, then a shared list's other members (a stop's are its trip's).
    @MainActor static func people(of sharedListID: UUID?) -> [ExpenseForm.Person] {
        var people = [ExpenseForm.Person(key: .me, name: "You")]
        guard let sharedListID else { return people }
        let me = SupabaseManager.shared.currentUserId?.lowercased()
        for member in SharedListSyncEngine.shared.members(of: sharedListID) where member.userId.lowercased() != me {
            let name = member.displayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            people.append(.init(key: .member(userID: member.userId.lowercased()), name: name.isEmpty ? "Member" : name))
        }
        return people
    }

    var body: some View {
        let amounts = form.amounts(billID: billID)
        let problems = form.problems()
        Form {
            Section {
                TextField("What was it for?", text: $form.name)
                    .focused($focus, equals: .name)
                    .submitLabel(.next)
                    .onSubmit { focus = .amount }
                    .accessibilityIdentifier("expense-name")
                if problems.contains(.name) && visited.contains(.name) {
                    FieldHint(text: ExpenseForm.nameHint, id: "expense-name-hint")
                }
                HStack {
                    Text("Amount")
                    Spacer(minLength: 8)
                    TextField("0.00", text: $form.amountText)
                        #if canImport(UIKit)
                        .keyboardType(.decimalPad)
                        #endif
                        .focused($focus, equals: .amount)
                        .multilineTextAlignment(.trailing)
                        .accessibilityLabel("Amount")
                        .accessibilityIdentifier("expense-amount")
                }
                if problems.contains(.amount) && (visited.contains(.amount) || !form.amountText.isEmpty) {
                    FieldHint(text: ExpenseForm.amountHint(currency: form.currency), id: "expense-amount-hint")
                }
                NavigationLink {
                    Pushed { CurrencyPickerView(selection: $form.currency) }
                } label: {
                    LabeledContent("Currency", value: form.currency)
                }
                .accessibilityIdentifier("expense-currency")
                DatePicker("Date", selection: Binding(
                    get: { BillDates.date(from: form.date) ?? Date() },
                    set: { form.date = BillDates.string(from: $0) ?? form.date }),
                           in: BillDates.earliest..., displayedComponents: .date)
                    .accessibilityIdentifier("expense-date")
            }
            .styledRow()
            Section {
                Picker("Paid By", selection: Binding(get: { form.effectivePayer ?? .me }, set: { form.payer = $0 })) {
                    ForEach(form.people) { person in Text(person.name).tag(person.key) }
                }
                .accessibilityIdentifier("expense-payer")
            }
            .styledRow()
            Section {
                ForEach($form.people) { $person in personRow($person, amounts: amounts) }
                Button { showAddGuest = true } label: { Label("Add Guest…", systemImage: "person.badge.plus") }
                    .accessibilityIdentifier("expense-add-guest")
                Picker("Split", selection: $form.byShares) {
                    Text("Equally").tag(false)
                    Text("By Shares").tag(true)
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("expense-split")
            } header: {
                Text("Split Between")
            } footer: {
                Text(form.footer { person in form.people.first { $0.key == person }?.name ?? "Member" })
            }
            .styledRow()
        }
        .styledList()
        .scrollDismissesKeyboard(.interactively)
        .navigationTitle(editing == nil ? "Add Expense" : "Edit Expense")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                BarButton("Cancel", systemImage: "xmark") { dismiss(); onDone() }
                    .accessibilityIdentifier("expense-cancel")
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save", action: save)
                    .fontWeight(.semibold)
                    .disabled(!problems.isEmpty || saved)
                    .accessibilityIdentifier("expense-save")
            }
        }
        .onAppear(perform: loadIfNeeded)
        .onChange(of: focus) { old, _ in if let old { visited.insert(old) } }
        .alert("Add Guest", isPresented: $showAddGuest) {
            TextField("Name", text: $guestName)
            Button("Add") {
                form.addGuest(guestName)
                guestName = ""
            }
            Button("Cancel", role: .cancel) { guestName = "" }
        }
        .alert("Couldn't Save This Expense", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(errorMessage ?? "")
        }
    }

    @ViewBuilder
    private func personRow(_ person: Binding<ExpenseForm.Person>, amounts: [BillPerson: Int64]) -> some View {
        let value = person.wrappedValue
        VStack(alignment: .leading, spacing: 4) {
            Toggle(isOn: person.included) {
                HStack(spacing: 6) {
                    Text(value.name)
                    if value.isGuest { GuestBadge() }
                    Spacer(minLength: 8)
                    if value.included, let amount = amounts[value.key] {
                        Text(MinorUnits.text(amount, code: form.currency)).monospacedDigit()
                            .foregroundStyle(Theme.current.textSecondary)
                    }
                }
            }
            .accessibilityIdentifier("expense-person-\(value.name)")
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
                .accessibilityIdentifier("expense-shares-\(value.name)")
            }
        }
        .swipeActions {
            if form.addedGuests.contains(value.key) {
                Button(role: .destructive) { form.people.removeAll { $0.key == value.key } } label: {
                    Label("Remove", systemImage: "trash")
                }
            }
        }
    }

    private func loadIfNeeded() {
        guard !loaded else { return }
        loaded = true
        // Once, as the sheet first shows (not on coming back from the currency list); editing focuses nothing.
        if editing == nil { focus = .name }
        // A new expense starts in the currency of the scope's newest bill.
        if editing == nil, let list, let newest = store.bills(listID: list.id).first?.currency { form.currency = newest }
        guard let editing, let bill = editing.store(in: modelContext).bill(id: editing.id) else { return }
        let names = BillNames.forList(editing.listID, engine: engine)
        let others = Self.people(of: editing.isShared ? editing.listID : nil).map { person -> ExpenseForm.Person in
            var other = person
            other.included = false
            return other
        }
        form = ExpenseForm(editing: bill, names: names, others: others, today: RecurrenceDates.today())
    }

    private func save() {
        guard !saved, var expense = form.expense() else { return }
        do {
            if let editing {
                try editing.store(in: modelContext).updateExpense(expense, bill: editing.id)
            } else {
                // Saved under the bill id its pennies were previewed with (§9.5).
                expense.billID = billID
                try store.createExpense(expense, listID: list?.id)
            }
            saved = true
            dismiss()
            onDone()
        } catch {
            errorMessage = ErrorText.message(for: error)
        }
    }
}

/// A reason Save is off, under the field that needs changing: warning-coloured footnote text.
struct FieldHint: View {
    let text: String
    let id: String

    var body: some View {
        Text(text)
            .font(.app(.footnote))
            .foregroundStyle(Color.warningText)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier(id)
    }
}
