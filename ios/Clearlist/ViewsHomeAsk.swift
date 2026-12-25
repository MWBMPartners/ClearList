//
//  ViewsHomeAsk.swift
//  Clearlist
//
//  "Add or ask anything…" on V2's Home (ClearList V2 P5-1; BRIEF §2.5): plain words are added as quick add adds them; a
//  command `NativeCommand` understands is carried out here, with no network; anything else opens Ask ClearList, only
//  while `status` says it is there. Also the Settings row that withdraws the agreement.
//
//  Identifiers: `ask-card`, `ask-card-<button title>`, `ask-button`, `ask-withdraw`. Words are OWNER REVIEW.
//

import Observation
import SwiftData
import SwiftUI

@MainActor
@Observable
final class AskHome {
    private(set) var status: AskStatus?
    var card: AskCommandCard?
    var session: AskSession?
    /// Receipts, open over Home.
    var receipts: ReceiptsOpening?
    /// The keyboard stays for the next item, but not over an answer.
    var keepsTyping: Bool { card?.rows.isEmpty != false && session == nil && receipts == nil }
    private var openRequest: UUID?
    /// The account that the status, the card and the sheet belong to.
    private var scope: String?
    /// Tests stand in their own.
    var makeClient: @MainActor () -> AskClient? = { AskHome.client() }
    var readLocks: @MainActor (AskClient) async -> Void = { await ListAboutReader.shared.readLocks(with: $0) }

    var available: Bool { AskConsentText.offersAsk(status) }

    /// Switched off, signed out, offline, no function or any error: no Ask.
    static func client() -> AskClient? {
        guard V2Flags.shell() else { return nil }
        #if DEBUG
        if UITestAskService.isActive { return AskClient(transport: UITestAskService.shared) }
        #endif
        guard SupabaseManager.shared.isAuthenticated else { return nil }
        return AskClient(transport: SupabaseAskTransport(supabase: .shared))
    }

    /// One account's status, card and sheet are never shown, or undone, under another.
    func accountChanged(to scope: String) {
        if let old = self.scope, old != scope {
            status = nil
            card = nil
            session = nil
            receipts = nil
            openRequest = nil
        }
        self.scope = scope
    }

    func refresh() async {
        guard let client = makeClient() else { status = nil; return }
        let asked = scope
        let answer = try? await client.status()
        // The account's private lists, before Ask can be opened.
        if scope == asked, AskConsentText.offersAsk(answer) { await readLocks(client) }
        if scope == asked { status = answer }
    }

    // MARK: The box

    /// Return in the box. True clears the field. `spoken`: dictated words that are no command are each an item, as
    /// dictation on a list adds them.
    func submit(_ text: String, to list: ClearList, spoken: Bool = false, actions: AskActions) -> Bool {
        if var move = actions.bookingMove(text) {
            move.buttons.append(.init(title: "Add as Item", press: .addAsItem))
            show(move)
            return true
        }
        let input = actions.commandInput(text, defaultListID: list.id)
        let outcome = NativeCommand.read(input)
        if AskRouting.mayBeReceipts(outcome), let found = AskReceipts(actions: actions).result(for: text, askAvailable: available) {
            show(found, for: text)
            return true
        }
        switch AskRouting.route(text, outcome, askAvailable: available) {
        case .add:
            return spoken ? addPlain(ItemNameSplitting.names(in: text), to: list, actions: actions)
                : addPlain(text, to: list, actions: actions)
        case .ask:
            return ask(text, actions: actions)
        case .command(let outcome):
            run(outcome, boxListID: list.id, actions: actions, chosen: false)
            offerAsItem(text, outcome)
        }
        return true
    }

    /// The Ask button: what the person's own receipts answer needs no AI.
    func askFirst(_ text: String, actions: AskActions) -> Bool {
        if let found = AskReceipts(actions: actions).result(for: text, askAvailable: true), !found.opens {
            show(found, for: text)
            return true
        }
        return ask(text, actions: actions)
    }

    private func show(_ found: AskReceipts.Found, for text: String) {
        var next = found.card
        next.text = text
        next.buttons.append(.init(title: "Add as Item", press: .addAsItem))
        show(next)
        // Only what is seen changes, and Done undoes it: it just opens.
        if found.opens { receipts = ReceiptsOpening() }
    }

    /// Quick add, as it has always worked (F3 §1: a typed amount), with an Undo.
    func addPlain(_ text: String, to list: ClearList, actions: AskActions) -> Bool { addPlain([text], to: list, actions: actions) }

    func addPlain(_ names: [String], to list: ClearList, actions: AskActions) -> Bool {
        let items = names.compactMap {
            ListDetailView.addItem(named: $0, to: list, smartSuggestions: actions.smartSuggestions, in: actions.context)
        }
        guard !items.isEmpty else { return false }
        let change = actions.added(items, to: list)
        show(AskCommandCard(title: change.message, buttons: [.init(title: "Open", press: .open(list.id)), .init(title: "Undo", press: .undo)],
                            undo: change.undo))
        return true
    }

    func move(itemID: String, tripID: String, actions: AskActions) {
        let text = card?.text ?? ""
        if case .card(var next) = AskCommands(actions: actions).applied(actions.moveBooking(itemID: itemID, tripID: tripID)) {
            next.text = text
            show(next)
        }
    }

    /// False when Ask can't open: the words stay in the box. `pickedIDs` are records already chosen; `composes` opens
    /// the field with the words in it, and nothing is prepared until the person says.
    @discardableResult
    func ask(_ text: String, actions: AskActions, pickedIDs: [String] = [], composes: Bool = false) -> Bool {
        guard let status, available, let client = makeClient() else { return false }
        card = nil
        let asked = scope
        session = AskSession(question: text, status: status, client: client, actions: actions,
                             ledger: AskAppliedLedger(scope: SupabaseManager.shared.accountScope), pickedIDs: pickedIDs,
                             composes: composes) { [weak self] in
            if self?.scope == asked { self?.status = $0 }
        }
        return true
    }

    /// Words that were read as something else can still be an item. Adding commands already are.
    private func offerAsItem(_ text: String, _ outcome: NativeCommand.Outcome) {
        switch outcome {
        case .add: return
        case .choose(let reason, _) where reason == .list || reason == .split: return
        default: break
        }
        // Opening happens at once; the card waits on Home for when the person comes back.
        if card == nil { card = AskCommandCard(title: "Opened") }
        card?.text = text
        card?.buttons.append(.init(title: "Add as Item", press: .addAsItem))
    }

    func run(_ outcome: NativeCommand.Outcome, boxListID: UUID?, actions: AskActions, chosen: Bool = true) {
        let text = card?.text ?? ""
        switch AskCommands(actions: actions).result(for: outcome, boxListID: boxListID, chosen: chosen) {
        case .open(let id):
            card = nil
            openRequest = id
        case .card(var next):
            next.text = text
            show(next)
        }
    }

    /// The list a command opens, once.
    func takeOpenRequest() -> UUID? {
        defer { openRequest = nil }
        return openRequest
    }

    func undo() {
        guard let undo = card?.undo else { return }
        show(AskCommandCard(title: undo()))
    }

    func instead(_ items: [NativeCommand.NewItem], listID: UUID, actions: AskActions) {
        guard let list = actions.list(AskActions.id(listID)) else { return }
        _ = card?.undo?()
        if case .done(let change) = actions.add(items, to: list, typed: true) {
            show(AskCommandCard(title: change.message, buttons: [.init(title: "Open", press: .open(listID)), .init(title: "Undo", press: .undo)],
                                undo: change.undo))
        }
    }

    private func show(_ next: AskCommandCard) {
        card = next
        AccessibilityNotification.Announcement(next.title).post()
        if next.needsNotifications {
            Task {
                if await !NotificationService.shared.requestAuthorizationIfNeeded() {
                    card?.rows.append(.init(text: "Notifications are off for ClearList, so it won't ring."))
                }
            }
        }
    }
}

// MARK: - A command's card

struct AskCommandCardView: View {
    let card: AskCommandCard
    let onPress: (AskCommandCard.Press) -> Void
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let theme = Theme.current
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .top, spacing: 4) {
                Text(card.title)
                    .appFont(size: 15, weight: .semibold)
                    .foregroundStyle(theme.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 12)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
                Button { onPress(.dismiss) } label: {
                    Image(systemName: "xmark")
                        .appFont(size: 13, weight: .semibold)
                        .foregroundStyle(theme.textTertiary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Close")
            }
            ForEach(Array(card.rows.enumerated()), id: \.offset) { _, row in
                if let press = row.listID.map({ AskCommandCard.Press.open($0) }) ?? row.receiptID.map({ .receipts(ReceiptsOpening(receipt: $0)) }) {
                    Button { onPress(press) } label: { line(row, theme).frame(minHeight: 44).contentShape(Rectangle()) }
                        .buttonStyle(.plain)
                } else {
                    line(row, theme)
                }
            }
            AskFlow {
                ForEach(Array(card.buttons.enumerated()), id: \.offset) { _, button in
                    AskButton(button.title, prominent: button.prominent) { onPress(button.press) }
                        .accessibilityIdentifier("ask-card-\(button.title)")
                }
            }
            .padding(.top, card.rows.isEmpty ? 0 : 6)
        }
        .padding(.leading, 14)
        .padding(.trailing, 6)
        .padding(.bottom, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .styledCard()
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("ask-card")
    }

    /// An amount stands at the end of its line, as on a receipt; under it at the largest text sizes.
    @ViewBuilder
    private func line(_ row: AskCommandCard.Row, _ theme: Theme) -> some View {
        if let amount = row.amount {
            let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 12))
            layout {
                rowText(row.text, theme)
                Text(amount).appNumberFont(size: 14, weight: .semibold).foregroundStyle(theme.text)
            }
            .padding(.trailing, 8)
            .accessibilityElement(children: .combine)
        } else {
            rowText(row.text, theme)
        }
    }

    private func rowText(_ text: String, _ theme: Theme) -> some View {
        Text(text)
            .appFont(size: 14)
            .foregroundStyle(theme.textSecondary)
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

// MARK: - Shared pieces

/// Buttons side by side while they fit, else one under another (the largest text sizes).
struct AskFlow<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { content }
            VStack(alignment: .leading, spacing: 8) { content }
        }
    }
}

struct AskButton: View {
    let title: String
    var prominent = false
    let action: () -> Void

    init(_ title: String, prominent: Bool = false, action: @escaping () -> Void) {
        self.title = title
        self.prominent = prominent
        self.action = action
    }

    var body: some View {
        let theme = Theme.current
        Button(action: action) {
            Text(title)
                .appFont(size: 15, weight: .semibold)
                .multilineTextAlignment(.center)
                .foregroundStyle(prominent ? theme.onAccentFill : theme.accent)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .frame(minWidth: 44, minHeight: 44)
                .bigButtonShape(fill: prominent ? theme.accentFill : nil)
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Settings: the agreement

@MainActor
@Observable
final class AskConsentModel {
    private(set) var status: AskStatus?
    private(set) var message: String?
    private(set) var isWithdrawing = false

    func load() async {
        status = try? await AskHome.client()?.status()
    }

    func withdraw() async {
        guard let client = AskHome.client(), !isWithdrawing else { return }
        isWithdrawing = true
        defer { isWithdrawing = false }
        do {
            status = try await client.consent(version: nil)
            message = "Withdrawn. Ask ClearList will ask you again before anything is sent."
        } catch {
            message = "ClearList couldn't withdraw it. Check your connection and try again."
        }
    }
}

/// Shown once there is an agreement to withdraw. Withdrawing works while Ask is off.
struct AskSettingsSection: View {
    let model: AskConsentModel

    var body: some View {
        if model.status?.consent == true || model.message != nil {
            Section {
                if model.status?.consent == true {
                    Button("Withdraw Agreement", role: .destructive) { Task { await model.withdraw() } }
                        .disabled(model.isWithdrawing)
                        .accessibilityIdentifier("ask-withdraw")
                }
            } header: {
                Text("Ask ClearList")
            } footer: {
                Text(model.message ?? "You agreed that questions, and what is shown before you send them, may be shared with Anthropic.").sectionNote()
            }
        }
    }
}
