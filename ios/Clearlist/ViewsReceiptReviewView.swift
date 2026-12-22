//
//  ViewsReceiptReviewView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

#if canImport(UIKit)
import SwiftUI
import SwiftData
import Combine

// MARK: - Receipt Review View

struct ReceiptReviewView: View {

    let parsed: ParsedReceipt
    let accentColor: Color
    /// The list the scan was started from; check-off targets it instead of the default grocery list.
    let targetList: ClearList?
    /// Why the AI parse failed, when the items came from on-device OCR instead.
    let aiFallbackMessage: String?
    /// The AI that read it was the person's own Anthropic key (GDPR sweep DEV-04): one line says so.
    let usedPersonalKey: Bool

    @Environment(\.dismiss)      private var dismiss
    @Environment(\.modelContext) private var modelContext

    // Editable header fields
    @State private var storeName: String
    @State private var receiptDate: Date
    @State private var paymentMethod: String

    // Editable items
    @State private var items: [EditableReceiptItem]

    // Editable totals
    @State private var subtotalText: String
    @State private var taxText: String
    @State private var totalText: String

    // UI state
    @State private var editingItemID: UUID?
    @State private var showGroceryCheckOff = false
    @State private var isSaving = false
    @State private var matchedGroceryCount = 0
    @State private var checkOffListName = ""
    @State private var selectedLoyaltyCardId: UUID?
    @State private var selectedHouseholdMemberId: UUID?

    // Grocery split (M9.9): the saved receipt as values, then the offer, the sheet or "already split".
    @State private var savedReceipt: GrocerySplit.Receipt?
    @State private var splitStage: GrocerySplitStage?
    @State private var splitRequest: GrocerySplitRequest?
    @State private var existingSplit: BillSnapshot?

    // Price alerts: item ID → % change vs historical median (positive = more expensive)
    @State private var priceDeltas: [UUID: Double] = [:]

    @Query(filter: #Predicate<ClearList> { $0.isPermanent == true }, sort: \ClearList.createdAt)
    private var permanentLists: [ClearList]

    @Query(sort: \LoyaltyCard.createdAt) private var loyaltyCards: [LoyaltyCard]
    @Query(sort: \HouseholdMember.createdAt) private var householdMembers: [HouseholdMember]

    /// Every choice has a tag, so a method the parser read is never an untagged selection.
    private let paymentOptions: [String]

    init(parsed: ParsedReceipt, accentColor: Color,
         targetList: ClearList? = nil, aiFallbackMessage: String? = nil, usedPersonalKey: Bool = false) {
        self.parsed = parsed
        self.accentColor = accentColor
        self.targetList = targetList
        self.aiFallbackMessage = aiFallbackMessage
        self.usedPersonalKey = usedPersonalKey

        _storeName = State(initialValue: parsed.storeName)
        _receiptDate = State(initialValue: ReceiptDates.clamped(parsed.receiptDate))
        _paymentMethod = State(initialValue: parsed.paymentMethod ?? "")
        paymentOptions = ReceiptReviewEditing.paymentOptions(including: parsed.paymentMethod)
        _items = State(initialValue: parsed.items.map { EditableReceiptItem(from: $0) })
        _subtotalText = State(initialValue: parsed.subtotal.map { String(format: "%.2f", $0) } ?? "")
        _taxText = State(initialValue: parsed.tax.map { String(format: "%.2f", $0) } ?? "")
        _totalText = State(initialValue: parsed.total.map { String(format: "%.2f", $0) } ?? "")
    }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                LazyVStack(spacing: 0) {
                    if let aiFallbackMessage {
                        ReceiptAIFallbackBanner(message: aiFallbackMessage)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 20)
                            .padding(.vertical, 10)
                    }
                    if usedPersonalKey {
                        Text(AIScanNotice.personalKeyLine)
                            .appFont(size: 12)
                            .foregroundStyle(Theme.current.textSecondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 20)
                            .padding(.bottom, 6)
                            .accessibilityIdentifier("receipt-personal-key-note")
                    }
                    headerSection
                    itemsSection
                    totalsSection
                    Color.clear.frame(height: 120)
                }
            }
            .scrollIndicators(.hidden)

            bottomBar
        }
        .background(Theme.current.canvas.ignoresSafeArea())
        .navigationTitle("Review Receipt")
        .navigationBarTitleDisplayMode(.inline)
        .keyboardDoneButton()
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                BarButton("Cancel", systemImage: "xmark") { dismiss() }
                    // Once the receipt is saved, leaving loses nothing: if the split offer that follows check-off
                    // never shows (an alert can't open over one still closing), the review can still be closed.
                    .disabled(isSaving && savedReceipt == nil)
            }
        }
        // A swipe must not throw away a reviewed receipt (or close mid-save); Cancel still leaves.
        .interactiveDismissDisabled(true)
        .task {
            await loadPriceDeltas()
        }
        .alert("Check Off Grocery Items?", isPresented: $showGroceryCheckOff) {
            // Resolved to a plain string, so "1 Item" agrees whatever the alert does with markdown.
            Button(String(AttributedString(localized: "Check Off ^[\(matchedGroceryCount) Item](inflect: true)").characters)) {
                checkOffGroceryItems()
                continueAfterCheckOff()
            }
            Button("Skip", role: .cancel) { continueAfterCheckOff() }
        } message: {
            // Only the count goes through the markdown: the list's name, the user's own words, is set in as it is.
            let found = String(AttributedString(localized: "^[\(matchedGroceryCount) matching item](inflect: true)").characters)
            Text(verbatim: "Found \(found) in \(checkOffListName).")
        }
        .grocerySplitPresentation(
            stage: $splitStage, request: $splitRequest,
            split: { beginSplit() },
            openSplit: { openExistingSplit() },
            declined: { dismiss() },
            sheetClosed: { dismiss() })
    }

    // MARK: - Header Section

    private var headerSection: some View {
        VStack(spacing: 0) {
            sectionLabel("Store Details")

            VStack(spacing: 12) {
                HStack {
                    Text("Store")
                        .appFont(size: 15)
                        .foregroundStyle(Theme.current.textSecondary)
                        .frame(minWidth: 70, alignment: .leading)
                    TextField("Store name", text: $storeName)
                        .appFont(size: 16)
                        .textFieldStyle(.plain)
                }

                Divider()

                HStack {
                    Text("Date")
                        .appFont(size: 15)
                        .foregroundStyle(Theme.current.textSecondary)
                        .frame(minWidth: 70, alignment: .leading)
                    DatePicker("", selection: $receiptDate, in: ...Date.now, displayedComponents: .date)
                        .labelsHidden()
                    Spacer()
                }

                Divider()

                HStack {
                    Text("Payment")
                        .appFont(size: 15)
                        .foregroundStyle(Theme.current.textSecondary)
                        .frame(minWidth: 70, alignment: .leading)
                    Picker("", selection: $paymentMethod) {
                        ForEach(paymentOptions, id: \.self) { option in
                            Text(option.isEmpty ? "Unknown" : option).tag(option)
                        }
                    }
                    .labelsHidden()
                    Spacer()
                }

                if !loyaltyCards.isEmpty {
                    Divider()

                    HStack {
                        Text("Loyalty Card")
                            .appFont(size: 15)
                            .foregroundStyle(Theme.current.textSecondary)
                            .frame(minWidth: 70, alignment: .leading)
                        Picker("", selection: $selectedLoyaltyCardId) {
                            Text("None").tag(UUID?.none)
                            ForEach(loyaltyCards) { card in
                                Text("\(card.emoji) \(card.cardName)").tag(UUID?.some(card.id))
                            }
                        }
                        .labelsHidden()
                        Spacer()
                    }
                }

                if householdMembers.count > 1 {
                    Divider()

                    HStack {
                        Text("Shopped By")
                            .appFont(size: 15)
                            .foregroundStyle(Theme.current.textSecondary)
                            .frame(minWidth: 70, alignment: .leading)
                        Picker("", selection: $selectedHouseholdMemberId) {
                            Text("—").tag(UUID?.none)
                            ForEach(householdMembers) { member in
                                Text("\(member.emoji) \(member.name)").tag(UUID?.some(member.id))
                            }
                        }
                        .labelsHidden()
                        Spacer()
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 14)
            .background(Theme.current.surface)
            .onAppear { autoSuggestLoyaltyCard() }
        }
    }

    // MARK: - Items Section

    private var itemsSection: some View {
        VStack(spacing: 0) {
            sectionLabel("Items (\(items.count))")

            VStack(spacing: 0) {
                // Rows bind by id, not index: removing a row (or a focused field committing
                // after its row is gone) can never write through a stale index.
                ForEach(items) { item in
                    let row = binding(for: item)
                    VStack(spacing: 0) {
                        receiptItemRow(item: row)

                        if editingItemID == item.id {
                            itemEditView(item: row)
                        }

                        Divider().padding(.leading, 52)
                    }
                }

                Button {
                    let newItem = EditableReceiptItem(
                        name: "",
                        unitPrice: 0,
                        confidence: 1.0,
                        needsReview: false
                    )
                    withAnimation {
                        items.append(newItem)
                        editingItemID = newItem.id
                    }
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "plus.circle.fill")
                            .foregroundStyle(accentColor)
                        Text("Add Missing Item")
                            .appFont(size: 15, weight: .medium)
                    }
                    .foregroundStyle(accentColor)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 14)
                }
                .buttonStyle(.plain)
            }
            .background(Theme.current.surface)
        }
    }

    /// A binding that reads and writes the row with `item.id`, wherever it now is.
    private func binding(for item: EditableReceiptItem) -> Binding<EditableReceiptItem> {
        let id = item.id
        return Binding(
            get: { items.first { $0.id == id } ?? item },
            set: { ReceiptReviewEditing.update(&items, id: id, to: $0) }
        )
    }

    private func receiptItemRow(item: Binding<EditableReceiptItem>) -> some View {
        Button {
            withAnimation(.spring(response: 0.25)) {
                editingItemID = editingItemID == item.id ? nil : item.id
            }
        } label: {
            HStack(spacing: 12) {
                Text(item.wrappedValue.emoji)
                    .appFont(size: 28)
                    .frame(minWidth: 36)

                VStack(alignment: .leading, spacing: 2) {
                    Text(item.wrappedValue.name.isEmpty ? "New Item" : item.wrappedValue.name)
                        .appFont(size: 16, weight: .medium)
                        .foregroundStyle(Color.primary)
                        .lineLimit(2)

                    if item.wrappedValue.quantity > 1 {
                        Text("\(item.wrappedValue.quantity) × \(item.wrappedValue.formattedUnitPrice)")
                            .appFont(size: 13)
                            .foregroundStyle(Theme.current.textSecondary)
                    }
                }

                Spacer()

                VStack(alignment: .trailing, spacing: 2) {
                    Text(item.wrappedValue.formattedTotalPrice)
                        .appFont(size: 16, weight: .semibold)
                        .monospacedDigit()

                    // Price alert badge — shown when price moved ≥ 5% vs historical median
                    // As Analytics' change: dearer in the warning colour, cheaper with a green arrow.
                    // VoiceOver reads it as one phrase, the direction in words.
                    if let delta = priceDeltas[item.wrappedValue.id] {
                        let percent = Text("\(abs(delta), specifier: "%.0f")%")
                        HStack(spacing: 2) {
                            Image(systemName: delta > 0 ? "arrow.up" : "arrow.down")
                                .appFont(size: 11, weight: .bold)
                                .foregroundStyle(delta > 0 ? Color.warningText : Color.green)
                            percent
                                .appFont(size: 12, weight: .semibold)
                        }
                        .foregroundStyle(delta > 0 ? Color.warningText : Color.primary)
                        .padding(.horizontal, 5)
                        .padding(.vertical, 2)
                        .background(
                            (delta > 0 ? Color.orange : Color.green).opacity(0.12),
                            in: Capsule()
                        )
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(delta > 0 ? Text("Up \(percent)") : Text("Down \(percent)"))
                    }
                }

                // Confidence indicator, named for VoiceOver
                if item.wrappedValue.isVerified {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                        .appFont(size: 18)
                        .accessibilityLabel("Verified")
                } else if item.wrappedValue.needsReview {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(.orange)
                        .appFont(size: 18)
                        .accessibilityLabel("Needs review")
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .background(
            item.wrappedValue.needsReview && !item.wrappedValue.isVerified
                ? Color.orange.opacity(0.06)
                : Color.clear
        )
    }

    private func itemEditView(item: Binding<EditableReceiptItem>) -> some View {
        VStack(spacing: 12) {
            HStack {
                Text("Name")
                    .appFont(size: 14)
                    .foregroundStyle(Theme.current.textSecondary)
                    .frame(minWidth: 60, alignment: .leading)
                TextField("Item name", text: item.name)
                    .appFont(size: 15)
                    .textFieldStyle(.roundedBorder)
                    .onChange(of: item.wrappedValue.name) { _, newValue in
                        (item.wrappedValue.emoji, item.wrappedValue.category) = CustomEmojiService.resolve(newValue, custom: nil)
                        item.wrappedValue.normalizedName = ProductName.canonical(newValue)
                    }
            }

            HStack {
                Text("Quantity")
                    .appFont(size: 14)
                    .foregroundStyle(Theme.current.textSecondary)
                    .frame(minWidth: 60, alignment: .leading)

                Button {
                    if item.wrappedValue.quantity > 1 {
                        item.wrappedValue.quantity -= 1
                        item.wrappedValue.recalcTotal()
                    }
                } label: {
                    Image(systemName: "minus.circle.fill")
                        .appFont(size: 24)
                        .foregroundStyle(item.wrappedValue.quantity > 1 ? accentColor : Color.systemGray4)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Decrease Quantity")

                Text("\(item.wrappedValue.quantity)")
                    .appFont(size: 17, weight: .semibold)
                    .monospacedDigit()
                    .frame(minWidth: 40)

                Button {
                    guard item.wrappedValue.quantity < ReceiptQuantity.range.upperBound else { return }
                    item.wrappedValue.quantity += 1
                    item.wrappedValue.recalcTotal()
                } label: {
                    Image(systemName: "plus.circle.fill")
                        .appFont(size: 24)
                        .foregroundStyle(accentColor)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Increase Quantity")

                Spacer()

                Text("Unit Price")
                    .appFont(size: 14)
                    .foregroundStyle(Theme.current.textSecondary)
                TextField("0.00", text: item.unitPriceText)
                    .appFont(size: 15)
                    .textFieldStyle(.roundedBorder)
                    .keyboardType(.decimalPad)
                    .accessibilityLabel("Unit Price")
                    .frame(minWidth: 80)
                    .onChange(of: item.wrappedValue.unitPriceText) { _, _ in
                        item.wrappedValue.recalcFromUnitPrice()
                    }
            }

            HStack {
                Text("Category")
                    .appFont(size: 14)
                    .foregroundStyle(Theme.current.textSecondary)
                    .frame(minWidth: 60, alignment: .leading)

                Picker("", selection: item.category) {
                    ForEach(AisleCategory.allCases) { cat in
                        Text("\(cat.emoji) \(cat.displayName)").tag(cat)
                    }
                }
                .labelsHidden()
                .tint(.primary)

                Spacer()

                Button {
                    item.wrappedValue.isVerified = true
                    item.wrappedValue.needsReview = false
                    HapticFeedback.notification(.success)
                    withAnimation(.spring(response: 0.25)) { editingItemID = nil }
                } label: {
                    // A green tick beside the word on a green tint: white on green is too faint to read.
                    Label {
                        Text("Verified").foregroundStyle(Color.primary)
                    } icon: {
                        Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
                    }
                    .appFont(size: 14, weight: .semibold)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(Color.green.opacity(0.15), in: Capsule())
                    // The capsule stays its size; the tap area is 44 pt tall.
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }

            Button(role: .destructive) {
                let id = item.wrappedValue.id
                // Close the editor (and its focused fields) before the row goes away.
                editingItemID = nil
                withAnimation {
                    ReceiptReviewEditing.remove(&items, id: id)
                }
            } label: {
                Label("Remove Item", systemImage: "trash")
                    .appFont(size: 14)
                    .foregroundStyle(.red)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 12)
        .background(Theme.current.canvas)
    }

    // MARK: - Totals Section

    private var totalsSection: some View {
        VStack(spacing: 0) {
            sectionLabel("Totals")

            VStack(spacing: 12) {
                totalRow(label: "Subtotal", text: $subtotalText)
                Divider()
                totalRow(label: "Tax/VAT", text: $taxText)
                Divider()
                totalRow(label: "Total", text: $totalText, bold: true)

                // Mismatch warning
                if let total = CurrencyFormat.parseInput(totalText), !items.isEmpty {
                    let itemSum = items.map(\.totalPrice).moneySum
                    let diff = abs(itemSum - total)
                    if diff > 0.02 {
                        HStack(spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundStyle(.yellow)
                            Text("Items total (\((itemSum).asCurrency)) doesn't match receipt total (\((total).asCurrency))")
                                .appFont(size: 13)
                                .foregroundStyle(Theme.current.textSecondary)
                            Spacer()
                            Button("Add as Miscellaneous") {
                                let miscItem = EditableReceiptItem(
                                    name: "Miscellaneous",
                                    unitPrice: total - itemSum,
                                    confidence: 1.0,
                                    needsReview: false
                                )
                                withAnimation { items.append(miscItem) }
                            }
                            .appFont(size: 13, weight: .medium)
                            .foregroundStyle(accentColor)
                            .multilineTextAlignment(.trailing)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                            .padding(.vertical, -10)
                        }
                        .padding(12)
                        .background(Color.yellow.opacity(0.1), in: RoundedRectangle(cornerRadius: 8))
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 14)
            .background(Theme.current.surface)
        }
    }

    private func totalRow(label: String, text: Binding<String>, bold: Bool = false) -> some View {
        HStack {
            Text(label)
                .appFont(size: 15, weight: bold ? .bold : .regular)
                .foregroundStyle(bold ? Color.primary : Theme.current.textSecondary)
                .frame(minWidth: 70, alignment: .leading)
            Text(CurrencyFormat.symbol)
                .appFont(size: 15)
                .foregroundStyle(Theme.current.textSecondary)
            TextField("0.00", text: text)
                .appFont(size: bold ? 18 : 16, weight: bold ? .bold : .regular)
                .keyboardType(.decimalPad)
                .textFieldStyle(.plain)
                .monospacedDigit()
                .accessibilityLabel(label)
        }
    }

    // MARK: - Bottom Bar

    private var bottomBar: some View {
        VStack(spacing: 0) {
            Divider()

            VStack(spacing: 10) {
                let reviewCount = items.filter { $0.needsReview && !$0.isVerified }.count
                if reviewCount > 0 {
                    HStack(spacing: 6) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                        Text("^[\(reviewCount) item](inflect: true) to review")
                            .appFont(size: 14)
                            .foregroundStyle(Theme.current.textSecondary)
                    }
                }

                HStack(spacing: 12) {
                    // Every line already verified: no button that does nothing, and Save takes the width. (Not
                    // "0 to review": the button also verifies the lines that were read with confidence, which
                    // is what earns the receipt its seal.)
                    if items.contains(where: { !$0.isVerified }) {
                        Button {
                            markAllVerified()
                        } label: {
                            Text("Mark All Verified")
                                .appFont(size: 15, weight: .medium)
                                .foregroundStyle(accentColor)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 14)
                                .background(accentColor.opacity(0.12),
                                            in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        }
                        .buttonStyle(.plain)
                    }

                    Button {
                        saveReceipt()
                    } label: {
                        Text("Save Receipt")
                            .appFont(size: 15, weight: .semibold)
                            .foregroundStyle(Theme.current.onAccentFill)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 14)
                            .background(Theme.current.accentFill,
                                        in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                    .buttonStyle(.tactile)
                    .disabled(isSaving)
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 14)
            .padding(.bottom, 28)
        }
        .background(Theme.current.surface)
    }

    // MARK: - Helpers

    /// A section's title, shown in capitals (as Receipt details' "Items" and "Totals").
    private func sectionLabel(_ title: LocalizedStringKey) -> some View {
        HStack {
            Text(title)
                .textCase(.uppercase)
                .appFont(size: 13, weight: .semibold)
                .foregroundStyle(Theme.current.textSecondary)
                .accessibilityAddTraits(.isHeader)
            Spacer()
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 8)
    }

    private func markAllVerified() {
        HapticFeedback.notification(.success)
        withAnimation {
            for i in items.indices {
                items[i].isVerified = true
                items[i].needsReview = false
            }
        }
    }

    // MARK: - Save

    /// Stores only what was read from the receipt: store, date, totals and lines.
    private func saveReceipt() {
        guard !isSaving else { return }
        isSaving = true
        HapticFeedback.notification(.success)

        let receipt = Receipt(
            storeName: storeName,
            receiptDate: receiptDate,
            total: CurrencyFormat.parseInput(totalText) ?? items.map(\.totalPrice).moneySum,
            subtotal: CurrencyFormat.parseInput(subtotalText),
            tax: CurrencyFormat.parseInput(taxText),
            currency: CurrencyFormat.currencyCode,
            paymentMethod: paymentMethod.isEmpty ? nil : paymentMethod,
            isFullyVerified: items.allSatisfy(\.isVerified),
            loyaltyCardId: selectedLoyaltyCardId,
            householdMemberId: selectedHouseholdMemberId
                ?? householdMembers.first(where: \.isCurrentUser)?.id
        )

        modelContext.insert(receipt)

        var savedItems: [ReceiptItem] = []
        for item in items where !item.name.isEmpty {
            let receiptItem = ReceiptItem(
                name: item.name,
                normalizedName: item.normalizedName.isEmpty ? ProductName.canonical(item.name) : item.normalizedName,
                emoji: item.emoji,
                category: item.category,
                quantity: item.quantity,
                unitPrice: item.unitPrice,
                totalPrice: item.totalPrice,
                confidence: item.confidence,
                needsReview: item.needsReview,
                isVerified: item.isVerified
            )
            receiptItem.receipt = receipt
            modelContext.insert(receiptItem)
            savedItems.append(receiptItem)
        }

        // The saved lines in the order they were saved: a grocery split reads them as they are.
        savedReceipt = GrocerySplitFlow.snapshot(of: receipt, items: savedItems)

        // Persist first so the receipt exists before the nutrition lookup runs.
        try? modelContext.save()
        Task { await NutritionService.fetchNutritionForReceipt(receipt, in: modelContext) }

        if let list = checkOffList {
            let matchCount = ReceiptCheckOff.matches(in: list, receiptKeys: receiptKeys).count
            if matchCount > 0 {
                matchedGroceryCount = matchCount
                checkOffListName = list.name
                showGroceryCheckOff = true
                return
            }
        }

        continueAfterCheckOff(afterAlert: false)
    }

    // MARK: - Grocery split (M9.9)

    /// After check-off (its buttons, or no matches): offer to split the shop when the list is a shared one the device's
    /// user can bill on, else the review closes. Checked-off items are ticked by now; the matching accepts recent ticks.
    private func continueAfterCheckOff(afterAlert: Bool = true) {
        guard let receipt = savedReceipt else { dismiss(); return }
        let offer = GrocerySplitFlow.offer(receipt: receipt, target: checkOffList, bills: .shared)
        if case .none = offer { dismiss(); return }
        // The check-off alert that called this is still closing; another can't open over it until it has.
        Task { @MainActor in
            if afterAlert { try? await Task.sleep(for: .milliseconds(450)) }
            switch offer {
            case .none:
                dismiss()
            case .offer:
                splitStage = .offer
            case .alreadySplit(let bill):
                existingSplit = bill
                splitStage = .alreadySplit
            }
        }
    }

    private func beginSplit() {
        guard let receipt = savedReceipt, let target = checkOffList else { dismiss(); return }
        splitRequest = GrocerySplitRequest(target: target, kind: .split(receipt))
    }

    private func openExistingSplit() {
        guard let bill = existingSplit, let target = checkOffList else { dismiss(); return }
        splitRequest = GrocerySplitRequest(target: target, kind: .open(GrocerySplitFlow.ref(of: bill, in: target)))
    }

    private var checkOffList: ClearList? {
        ReceiptCheckOff.targetList(targetList, candidates: permanentLists, in: modelContext)
    }

    private var receiptKeys: Set<String> {
        items.reduce(into: Set<String>()) {
            $0.formUnion(ReceiptScannerService.matchKeys(name: $1.name, normalizedName: $1.normalizedName))
        }
    }

    /// Checks off matching items like a tap in the list would, so shared lists
    /// sync and grocery purchases are recorded once.
    private func checkOffGroceryItems() {
        guard let list = checkOffList else { return }
        let userName = list.isSharedRemotely ? SharedListSyncEngine.shared.myName : nil
        for item in ReceiptCheckOff.matches(in: list, receiptKeys: receiptKeys) {
            item.toggleChecked(by: userName)
            SharedListSyncEngine.shared.itemToggled(item, in: list)
            ItemPlaces.ticked([item], in: modelContext)
            if list.listType == .grocery {
                PurchaseHistoryService.record(item, listName: list.name, in: modelContext)
            }
        }
        list.markAsUpdated()
    }

    private func autoSuggestLoyaltyCard() {
        guard selectedLoyaltyCardId == nil else { return }
        let store = storeName.lowercased()
        if let match = loyaltyCards.first(where: { store.contains($0.storeName.lowercased()) }) {
            selectedLoyaltyCardId = match.id
        }
        // Default household member to current user
        if selectedHouseholdMemberId == nil {
            selectedHouseholdMemberId = householdMembers.first(where: \.isCurrentUser)?.id
        }
    }

    /// Compares each item's price against its 6-month historical median: one receipt
    /// fetch for every name. Populates `priceDeltas` with moves of 5% or more.
    private func loadPriceDeltas() async {
        let names = Set(items.map(\.normalizedName).filter { !$0.isEmpty })
        let medians = AnalyticsService.recentMedianPrices(for: names, in: modelContext)
        priceDeltas = ReceiptReviewEditing.priceDeltas(items, medians: medians)
    }
}

// MARK: - Review Editing

/// Pure helpers behind the review screen, so row edits and price alerts stay testable.
enum ReceiptReviewEditing {
    /// Writes `value` to the row with `id`. A late write for a removed row is dropped.
    @discardableResult
    static func update(_ items: inout [EditableReceiptItem], id: UUID, to value: EditableReceiptItem) -> Bool {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return false }
        items[index] = value
        return true
    }

    static func remove(_ items: inout [EditableReceiptItem], id: UUID) {
        items.removeAll { $0.id == id }
    }

    static let standardPaymentOptions = [
        "", "Card", "Cash", "Contactless", "Apple Pay",
        "Card (Visa)", "Card (Mastercard)", "Debit Card", "Credit Card"
    ]

    /// The picker's choices, with a parsed method that isn't one of them added.
    static func paymentOptions(including parsed: String?) -> [String] {
        guard let parsed, !standardPaymentOptions.contains(parsed) else { return standardPaymentOptions }
        return standardPaymentOptions + [parsed]
    }

    /// % change of each priced row against its name's median, for moves of 5% or more.
    static func priceDeltas(_ items: [EditableReceiptItem], medians: [String: Double]) -> [UUID: Double] {
        var deltas: [UUID: Double] = [:]
        for item in items where item.unitPrice.isFinite {
            guard let median = medians[item.normalizedName], median.isFinite, median > 0 else { continue }
            let delta = ((item.unitPrice - median) / median) * 100
            if delta.isFinite, abs(delta) >= 5 { deltas[item.id] = delta }
        }
        return deltas
    }
}

// MARK: - Receipt Check-Off

enum ReceiptCheckOff {
    /// The list the scan came from, else the oldest active permanent grocery list.
    /// `candidates` must already be sorted oldest first.
    static func targetList(_ target: ClearList?, candidates: [ClearList], in context: ModelContext) -> ClearList? {
        func isEditable(_ list: ClearList) -> Bool {
            ListViewSafety.isAvailable(list, in: context) && list.isVisibleToCurrentAccount && !list.isSharedViewer
        }
        if let target { return isEditable(target) ? target : nil }
        return candidates.first {
            $0.isPermanent && !$0.isArchived && !$0.isTemplate && $0.listType == .grocery && isEditable($0)
        }
    }

    /// Unchecked items whose normalised name matches a receipt line's `matchKeys`.
    static func matches(in list: ClearList, receiptKeys: Set<String>) -> [ListItem] {
        list.items.filter {
            !$0.isChecked && receiptKeys.contains(ProductName.canonical($0.name))
        }
    }
}

// MARK: - Editable Receipt Item

struct EditableReceiptItem: Identifiable {
    let id: UUID
    var name: String
    /// Key shared with past receipts for price history and basket tracking.
    var normalizedName: String
    var emoji: String
    var category: AisleCategory
    var quantity: Int
    var unitPrice: Double
    var unitPriceText: String
    var totalPrice: Double
    var confidence: Double
    var needsReview: Bool
    var isVerified: Bool

    init(from parsed: ParsedReceiptItem) {
        self.id = parsed.id
        self.name = parsed.name
        self.normalizedName = parsed.normalizedName.isEmpty ? ProductName.canonical(parsed.name) : parsed.normalizedName
        self.emoji = parsed.emoji
        self.category = parsed.category
        self.quantity = parsed.quantity
        self.unitPrice = parsed.unitPrice
        self.unitPriceText = String(format: "%.2f", parsed.unitPrice)
        self.totalPrice = parsed.totalPrice
        self.confidence = parsed.confidence
        self.needsReview = parsed.needsReview
        self.isVerified = false
    }

    init(name: String, unitPrice: Double, confidence: Double, needsReview: Bool) {
        self.id = UUID()
        self.name = name
        self.normalizedName = ProductName.canonical(name)
        (self.emoji, self.category) = CustomEmojiService.resolve(name, custom: nil)
        self.quantity = 1
        self.unitPrice = unitPrice
        self.unitPriceText = String(format: "%.2f", unitPrice)
        self.totalPrice = unitPrice
        self.confidence = confidence
        self.needsReview = needsReview
        self.isVerified = false
    }

    mutating func recalcTotal() {
        totalPrice = Double(quantity) * unitPrice
    }

    mutating func recalcFromUnitPrice() {
        unitPrice = CurrencyFormat.parseInput(unitPriceText) ?? unitPrice
        recalcTotal()
    }

    var formattedTotalPrice: String { "\((totalPrice).asCurrency)" }
    var formattedUnitPrice: String { "\((unitPrice).asCurrency)" }
}

#endif
