//
//  ViewsGrocerySplitSheet.swift
//  Clearlist
//
//  Automatic grocery splits, the screens (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md
//  §1.2, §1.7): the offer after a scan and from Receipt details, the "already split" alert, the `Split With` list,
//  and the split sheet that matches a saved receipt's lines to the people they're for (`GrocerySplit`), then shows
//  the bill editor with `Who Had What` and, once saved, the claim screen.
//
//  `GrocerySplitFlow` holds everything that decides something (the receipt as values, the list's items and members,
//  the matching, the offer's routing), so it is tested without a screen.
//

import SwiftUI
import SwiftData

// MARK: - The flow (pure decisions)

/// What the offer and the split sheet need once the lines are matched to people.
struct GrocerySplitPrepared {
    /// The bill draft with each line's claimants (`GrocerySplit.Draft.prefilled`).
    var draft: BillDraft
    /// The bill's people: the device's user, the other members, then the guests the lines name.
    var people: [BillPerson]
    /// The names the editor shows, by person (the device's user is "You").
    var names: [BillPerson: String]
    /// Lines with at least one matched list item, of all the lines.
    var matchedLines: Int
    /// The adders couldn't be asked, so items were matched to who added them by name.
    var offline: Bool

    var note: BillEditorForm.GroceryNote {
        .init(matchedLines: matchedLines, totalLines: draft.lines.count, offline: offline)
    }

    var formPeople: [BillEditorForm.Person] {
        people.map { person in
            BillEditorForm.Person(key: BillEditorForm.Person.Key(person), name: names[person] ?? "Member")
        }
    }
}

enum GrocerySplitFlow {
    /// What the split offer shows for a receipt on its target list.
    enum Offer {
        /// No offer: not a shared list you can bill, no extras server, or nothing to owe.
        case none
        /// "Split This Shop?".
        case offer
        /// "Receipt Already Split".
        case alreadySplit(BillSnapshot)
    }

    // MARK: The receipt as values

    /// `receipt` with `items` as given (right after a scan: the order the review saved them).
    static func snapshot(of receipt: Receipt, items: [ReceiptItem]) -> GrocerySplit.Receipt {
        GrocerySplit.Receipt(
            id: receipt.id, storeName: receipt.storeName, receiptDate: receipt.receiptDate, currency: receipt.currency,
            total: receipt.total, tax: receipt.tax,
            items: items.map {
                .init(id: $0.id, name: $0.name, normalizedName: $0.normalizedName.isEmpty ? ProductName.canonical($0.name) : $0.normalizedName,
                      quantity: $0.quantity, unitPrice: $0.unitPrice, totalPrice: $0.totalPrice)
            })
    }

    /// A saved receipt from Receipt details: `uniqueItems` has no stable order, so by (name, lowercase id).
    static func snapshot(of receipt: Receipt) -> GrocerySplit.Receipt {
        snapshot(of: receipt, items: receipt.uniqueItems.sorted {
            ($0.name, $0.id.uuidString.lowercased()) < ($1.name, $1.id.uuidString.lowercased())
        })
    }

    static func draft(of receipt: GrocerySplit.Receipt) -> GrocerySplit.Draft {
        GrocerySplit.draft(receipt: receipt, deviceCurrency: CurrencyFormat.currencyCode)
    }

    // MARK: The list

    /// The target list's live items, as the matching reads them.
    static func candidates(of list: ClearList) -> [GrocerySplit.Candidate] {
        list.items.filter { !$0.isDeleted }.map {
            .init(id: $0.id, name: $0.name, sortOrder: $0.sortOrder, isChecked: $0.isChecked, checkedAt: $0.checkedAt,
                  assignedTo: $0.assignedTo, assignedToUserID: $0.assignedToUserID, addedBy: $0.addedBy)
        }
    }

    /// The list's members (lowercase ids) as the M7 editor builds them: `shared` (the engine's, which may or may
    /// not hold the device's user) with the device's user in, under their real name.
    static func members(_ shared: [ListShareMember], me: String, myName: String) -> [GrocerySplit.Member] {
        let me = me.lowercased()
        func name(_ member: ListShareMember) -> String {
            let name = member.displayName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return name.isEmpty ? "Member" : name
        }
        let mine = shared.first { $0.userId.lowercased() == me }.map(name) ?? myName
        var members = [GrocerySplit.Member(userID: me, name: mine)]
        var seen: Set<String> = [me]
        for member in shared where seen.insert(member.userId.lowercased()).inserted {
            members.append(.init(userID: member.userId.lowercased(), name: name(member)))
        }
        return members
    }

    // MARK: Matching

    /// How many of the draft's lines have at least one matched list item ("<m> of <n> lines matched to the list.").
    static func matchedLineCount(_ draft: GrocerySplit.Draft, candidates: [GrocerySplit.Candidate], receiptDate: Date,
                                 calendar: Calendar = BillDates.calendar) -> Int {
        let matched = GrocerySplit.matches(lines: draft.lines, candidates: candidates, receiptDate: receiptDate, calendar: calendar)
        return draft.lines.filter { !(matched[$0.lineID] ?? []).isEmpty }.count
    }

    /// The draft with each line pre-claimed for the people its matched items are for. `adders` is the server's
    /// answer (`itemAdders`), nil when it couldn't be asked; `adders` is only asked about the items the assignee
    /// rules leave open, and not at all when there are none.
    static func prepare(receipt: GrocerySplit.Receipt, candidates: [GrocerySplit.Candidate], members: [GrocerySplit.Member],
                        me: String, adders: [UUID: String]?, calendar: Calendar = BillDates.calendar) -> GrocerySplitPrepared {
        let draft = draft(of: receipt)
        let claimants = GrocerySplit.claimants(lines: draft.lines, candidates: candidates, members: members, me: me, adders: adders,
                                               receiptDate: receipt.receiptDate, calendar: calendar)
        let people = GrocerySplit.people(members: members, me: me, lines: draft.lines, claimants: claimants)
        var names: [BillPerson: String] = [.me: "You"]
        for member in members where member.userID.lowercased() != me.lowercased() {
            names[.member(userID: member.userID.lowercased())] = member.name
        }
        for person in people { if case let .guest(name) = person { names[person] = name } }
        return GrocerySplitPrepared(
            draft: draft.prefilled(claimants), people: people, names: names,
            matchedLines: matchedLineCount(draft, candidates: candidates, receiptDate: receipt.receiptDate, calendar: calendar),
            offline: adders == nil)
    }

    /// `prepare` with the adders fetched first: only for the matched items the assignee rules leave open, any
    /// failure (offline, a timeout) reads no adders for the whole split.
    static func prepare(receipt: GrocerySplit.Receipt, candidates: [GrocerySplit.Candidate], members: [GrocerySplit.Member], me: String,
                        calendar: Calendar = BillDates.calendar,
                        fetchAdders: ([UUID]) async throws -> [UUID: String]) async -> GrocerySplitPrepared {
        let draft = draft(of: receipt)
        let needing = GrocerySplit.itemsNeedingAdders(lines: draft.lines, candidates: candidates, members: members, me: me,
                                                      receiptDate: receipt.receiptDate, calendar: calendar)
        let adders: [UUID: String]? = needing.isEmpty ? [:] : try? await fetchAdders(needing)
        return prepare(receipt: receipt, candidates: candidates, members: members, me: me, adders: adders, calendar: calendar)
    }

    // MARK: Routing

    /// The offer for `receipt` on `target`: none, "Split This Shop?", or "Receipt Already Split" with the bill there.
    @MainActor static func offer(receipt: GrocerySplit.Receipt, target: ClearList?, bills: SharedBills) -> Offer {
        guard GrocerySplit.canOffer(target: target, draft: draft(of: receipt), bills: bills) else { return .none }
        if let existing = GrocerySplit.existingSplit(receiptID: receipt.id, in: target, bills: bills) { return .alreadySplit(existing) }
        return .offer
    }

    /// The lists Receipt details can split `receipt` on: shared, not templates, visible, where the device's user can
    /// start bills on an extras server, and the receipt has something to owe. Order as given (newest first).
    @MainActor static func eligibleLists(_ lists: [ClearList], receipt: GrocerySplit.Receipt, bills: SharedBills) -> [ClearList] {
        let draft = draft(of: receipt)
        return lists.filter { $0.isVisibleToCurrentAccount && GrocerySplit.canOffer(target: $0, draft: draft, bills: bills) }
    }

    @MainActor static func ref(of bill: BillSnapshot, in list: ClearList) -> BillRef {
        BillRef(id: bill.id, listID: list.id, isShared: true)
    }

    /// The receipt's split the server kept instead of the one just `saved` (another phone's, which arrived with the
    /// list's pull after the server refused this one `23505`), once `saved` is gone; nil while `saved` is there, or when
    /// no other split of the receipt is on the list.
    @MainActor static func replacement(of saved: UUID, receiptID: UUID, in list: ClearList, bills: SharedBills) -> BillSnapshot? {
        guard bills.bill(id: saved) == nil else { return nil }
        return GrocerySplit.existingSplit(receiptID: receiptID, in: list, bills: bills)
    }
}

// MARK: - Presenting the offer

/// What the split offer is showing.
enum GrocerySplitStage: Equatable {
    case offer
    case alreadySplit
}

/// What the split sheet is for.
struct GrocerySplitRequest: Identifiable {
    enum Kind {
        /// Match the receipt to people and split it.
        case split(GrocerySplit.Receipt)
        /// The receipt's bill is already there: open it.
        case open(BillRef)
    }
    let id = UUID()
    let target: ClearList
    let kind: Kind
}

/// The two alerts and the sheet of the offer, shared by the review and Receipt details.
private struct GrocerySplitPresentation: ViewModifier {
    @Binding var stage: GrocerySplitStage?
    @Binding var request: GrocerySplitRequest?
    /// Split Receipt.
    let split: () -> Void
    /// Open Split.
    let openSplit: () -> Void
    /// Not Now, or OK on "Receipt Already Split".
    let declined: () -> Void
    /// The split sheet closed.
    let sheetClosed: () -> Void

    func body(content: Content) -> some View {
        content
            .alert("Split This Shop?", isPresented: Binding(get: { stage == .offer }, set: { if !$0 && stage == .offer { stage = nil } })) {
                Button("Split Receipt", action: split)
                    .accessibilityIdentifier("receipt-split")
                Button("Not Now", role: .cancel, action: declined)
                    .accessibilityIdentifier("receipt-split-skip")
            } message: {
                Text("Items go to whoever they're assigned to, or whoever added them. You can check before saving.")
            }
            .alert("Receipt Already Split",
                   isPresented: Binding(get: { stage == .alreadySplit }, set: { if !$0 && stage == .alreadySplit { stage = nil } })) {
                Button("Open Split", action: openSplit)
                    .accessibilityIdentifier("receipt-open-split")
                Button("OK", role: .cancel, action: declined)
            } message: {
                Text("This receipt has a split on this list. Open it to see who had what.")
            }
            .sheet(item: $request, onDismiss: sheetClosed) { request in
                GrocerySplitSheet(request: request)
            }
    }
}

extension View {
    /// The offer's alerts ("Split This Shop?", "Receipt Already Split") and the split sheet.
    func grocerySplitPresentation(stage: Binding<GrocerySplitStage?>, request: Binding<GrocerySplitRequest?>,
                                  split: @escaping () -> Void, openSplit: @escaping () -> Void,
                                  declined: @escaping () -> Void, sheetClosed: @escaping () -> Void) -> some View {
        modifier(GrocerySplitPresentation(stage: stage, request: request, split: split, openSplit: openSplit,
                                          declined: declined, sheetClosed: sheetClosed))
    }
}

// MARK: - The split sheet

/// Matching items to people, then the bill editor with `Who Had What`, then the saved bill's claim screen.
struct GrocerySplitSheet: View {
    let request: GrocerySplitRequest

    @Environment(\.dismiss) private var dismiss
    @State private var prepared: GrocerySplitPrepared?
    @State private var saved: BillRef?
    @State private var showAlreadySplit = false
    @State private var existing: BillRef?

    var body: some View {
        switch request.kind {
        case .open(let ref):
            BillClaimView(ref: ref)
                .interactiveDismissDisabled(true)
        case .split(let receipt):
            NavigationStack {
                Group {
                    if let prepared {
                        BillEditorView(mode: .new(prepared.draft, list: request.target), grocery: prepared,
                                       onAlreadySplit: { alreadySplit(receipt) },
                                       onSaved: { saved = $0 })
                    } else {
                        matching
                    }
                }
                .navigationDestination(item: $saved) { ref in
                    BillClaimView(ref: ref, embedded: true)
                        .navigationBarBackButtonHiddenIfAvailable()
                        .barsStayPut()
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) {
                                Button("Done") { dismiss() }
                                    .fontWeight(.semibold)
                                    .accessibilityIdentifier("bill-done")
                            }
                        }
                }
            }
            .task { await match(receipt) }
            .interactiveDismissDisabled(true)
            // Another phone split the receipt first: the server refused this save, so its claim screen would only say the
            // bill isn't there. Say why, and offer the split that's there.
            .onChange(of: replacedSplit(receipt)) { _, kept in
                guard let kept else { return }
                existing = BillRef(id: kept, listID: request.target.id, isShared: true)
                showAlreadySplit = true
            }
            .alert("Receipt Already Split", isPresented: $showAlreadySplit) {
                Button("Open Split") { saved = existing }
                    .accessibilityIdentifier("receipt-open-split")
                Button("OK", role: .cancel) { dismiss() }
            } message: {
                Text("This receipt has a split on this list. Open it to see who had what.")
            }
        }
    }

    private var matching: some View {
        ProgressView("Matching items to people…")
            .accessibilityIdentifier("bill-split-matching")
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .navigationTitle("Split Receipt")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                        .accessibilityIdentifier("bill-cancel")
                }
            }
    }

    /// Builds the draft: the list's items and members read here (SwiftData), the adders from the server.
    @MainActor private func match(_ receipt: GrocerySplit.Receipt) async {
        guard prepared == nil else { return }
        let list = request.target
        let me = (SharedBills.shared.currentUserID ?? SupabaseManager.shared.currentUserId ?? "").lowercased()
        let members = GrocerySplitFlow.members(SharedListSyncEngine.shared.members(of: list.id), me: me,
                                               myName: SharedListSyncEngine.shared.myName)
        let candidates = GrocerySplitFlow.candidates(of: list)
        prepared = await GrocerySplitFlow.prepare(receipt: receipt, candidates: candidates, members: members, me: me) { ids in
            try await SupabaseManager.shared.itemAdders(listID: list.id, itemIDs: ids)
        }
    }

    /// The split the server kept for this receipt after refusing the one saved here (`GrocerySplitFlow.replacement`).
    private func replacedSplit(_ receipt: GrocerySplit.Receipt) -> UUID? {
        guard let saved else { return nil }
        return GrocerySplitFlow.replacement(of: saved.id, receiptID: receipt.id, in: request.target, bills: .shared)?.id
    }

    /// The server (or this phone) already has a bill for the receipt: offer to open it.
    private func alreadySplit(_ receipt: GrocerySplit.Receipt) {
        existing = GrocerySplit.existingSplit(receiptID: receipt.id, in: request.target)
            .map { GrocerySplitFlow.ref(of: $0, in: request.target) }
        showAlreadySplit = true
    }
}

private extension View {
    /// The claim screen's Done replaces Back once the bill is saved.
    func navigationBarBackButtonHiddenIfAvailable() -> some View {
        #if canImport(UIKit)
        navigationBarBackButtonHidden(true)
        #else
        self
        #endif
    }
}

// MARK: - Split With

/// Which list to split a receipt on, when several shared lists can take it.
struct GrocerySplitWithSheet: View {
    let lists: [ClearList]
    let onPick: (ClearList) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(lists) { list in
                Button {
                    onPick(list)
                    dismiss()
                } label: {
                    HStack(spacing: 12) {
                        Text(list.emoji)
                        Text(list.name)
                            .foregroundStyle(Theme.current.text)
                        Spacer(minLength: 0)
                    }
                }
                .accessibilityIdentifier("receipt-split-list-\(list.name)")
                .styledRow()
            }
            .styledList()
            .navigationTitle("Split With")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}
