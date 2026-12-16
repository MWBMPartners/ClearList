//
//  ViewsComponentsListDeletionUndo.swift
//  Clearlist
//
//  Deleting a list takes one swipe or tap: the list disappears at once and an
//  Undo bar shows for a few seconds. The deletion only runs once the bar goes
//  (or the app leaves the foreground), so Undo has nothing to restore.
//

import SwiftUI
import SwiftData

/// The list waiting out its Undo window, plus shared lists whose deletion is
/// still reaching the server; Home and the archive hide both.
@MainActor @Observable
final class ListDeleter {
    struct Pending {
        let list: ClearList
        /// Captured up front: sync may delete the list during the Undo window.
        let id: UUID
        let message: String
        let context: ModelContext
    }

    static let undoWindow: Duration = .seconds(6)

    private(set) var pending: Pending?
    private(set) var hiddenIDs: Set<UUID> = []
    /// A shared list couldn't be deleted (e.g. offline), so it is back.
    var errorMessage: String?
    @ObservationIgnored private var timer: Task<Void, Never>?

    func isHidden(_ list: ClearList) -> Bool { hiddenIDs.contains(list.id) }

    /// Hides `list` now and deletes it when the Undo window ends.
    func delete(_ list: ClearList, in context: ModelContext) {
        guard ListViewSafety.isAvailable(list, in: context), !list.isPermanent else { return }
        commit() // One Undo at a time: the previous deletion goes ahead.
        let message = Self.message(for: list)
        pending = Pending(list: list, id: list.id, message: message, context: context)
        hiddenIDs.insert(list.id)
        timer = Task { [weak self] in
            try? await Task.sleep(for: Self.undoWindow)
            guard !Task.isCancelled else { return }
            self?.commit()
        }
        AccessibilityNotification.Announcement("\(message). Undo available.").post()
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.impact(.medium)
        #endif
    }

    func undo() {
        guard let pending else { return }
        endWindow()
        hiddenIDs.remove(pending.id)
    }

    /// Ends the Undo window now and deletes the waiting list. A shared list
    /// stays hidden until the server answers, and comes back if it refuses.
    func commit() {
        guard let pending else { return }
        endWindow()
        let id = pending.id
        guard let deletion = ListDeletion.delete(pending.list, in: pending.context, failed: { [weak self] in
            self?.errorMessage = $0
        }) else {
            hiddenIDs.remove(id)
            return
        }
        Task { [weak self] in
            await deletion.value
            self?.hiddenIDs.remove(id)
        }
    }

    private func endWindow() {
        timer?.cancel()
        timer = nil
        pending = nil
    }

    static func message(for list: ClearList) -> String {
        let name = "\u{201C}\(list.name)\u{201D}"
        guard list.isSharedRemotely, list.shareRole != "revoked" else { return "Deleted \(name)" }
        return list.shareRole == "owner" ? "Deleted \(name) and stopped sharing" : "Left \(name)"
    }
}

extension View {
    /// The Undo bar and the couldn't-delete alert, shown while this screen is
    /// `frontmost` (Home stands back while the archive sheet covers it). Leaving
    /// the foreground deletes a waiting list so it can't outlive the app.
    func listDeletionUndo(_ deleter: ListDeleter, frontmost: Bool = true) -> some View {
        modifier(ListDeletionUndo(deleter: deleter, frontmost: frontmost))
    }
}

private struct ListDeletionUndo: ViewModifier {
    let deleter: ListDeleter
    let frontmost: Bool
    @Environment(\.scenePhase) private var scenePhase

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if frontmost, let pending = deleter.pending {
                    ToastBar(message: pending.message, actionIdentifier: "undo-delete") { withAnimation { deleter.undo() } }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 12)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                        .id(pending.id)
                }
            }
            .animation(.spring(response: 0.35, dampingFraction: 0.85), value: deleter.pending?.id)
            .onChange(of: scenePhase) { _, phase in
                if phase == .background { deleter.commit() }
            }
            .alert("Couldn't Delete List", isPresented: .init(
                get: { frontmost && deleter.errorMessage != nil },
                set: { if !$0 { deleter.errorMessage = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(deleter.errorMessage ?? "")
            }
    }
}

/// The app's one toast: an icon, a message of up to two lines and, when there
/// is one, a single action (Undo, Rename) with a 44 pt target, on a floating
/// card. A deleted list, a deleted item, the link toast, List Detail's
/// confirmations and Balances' payments all draw it, so they look alike.
struct ToastBar: View {
    let message: String
    var systemImage = "trash"
    var actionTitle: LocalizedStringKey = "Undo"
    /// The message's identifier, for a screen whose tests find the toast's words (Balances' `balances-toast`).
    var messageIdentifier: String? = nil
    var actionIdentifier: String? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: systemImage)
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            messageText
            Spacer(minLength: 8)
            if let action {
                actionButton(action)
            }
        }
        .frame(minHeight: 44)
        .padding(.leading, 16)
        .padding(.trailing, 8)
        .padding(.vertical, 4)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .shadow(color: .black.opacity(0.15), radius: 12, y: 4)
    }

    @ViewBuilder
    private var messageText: some View {
        let text = Text(message)
            .font(.app(.subheadline, weight: .medium))
            .lineLimit(2)
        if let messageIdentifier {
            text.accessibilityIdentifier(messageIdentifier)
        } else {
            text
        }
    }

    @ViewBuilder
    private func actionButton(_ action: @escaping () -> Void) -> some View {
        let button = Button(actionTitle, action: action)
            .font(.app(.subheadline, weight: .bold))
            .foregroundStyle(AppTheme.brand)
            .frame(minWidth: 44, minHeight: 44)
        if let actionIdentifier {
            button.accessibilityIdentifier(actionIdentifier)
        } else {
            button
        }
    }
}
