//
//  ViewsComponentsDisplayNamePrompt.swift
//  Clearlist
//
//  "What should others call you?" — asked once per account, before the user
//  first shares a list or joins one, when their profile has no display name
//  (Sign in with Apple often withholds it). Shared lists show the name under
//  each item the user adds. Settings remains the place to change it.
//

import SwiftUI

/// An action that waits for the display-name prompt (if one is needed).
struct NameGatedAction: Identifiable {
    let id = UUID()
    let run: @MainActor () -> Void
}

enum DisplayNamePrompt {
    /// Ask only a signed-in user without a usable name, and only once.
    nonisolated static func isNeeded(signedIn: Bool, displayName: String?, alreadyAsked: Bool) -> Bool {
        signedIn && !alreadyAsked
            && (displayName?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
    }

    /// The text to prefill when the prompt should be shown now, else nil. An
    /// unreadable profile asks nothing: "no name" is never assumed from a
    /// failed request.
    static func prefillIfNeeded() async -> String? {
        let supabase = SupabaseManager.shared
        guard let userID = supabase.currentUserId, !wasAsked(userID) else { return nil }
        let name: String?
        do { name = try await supabase.fetchMyDisplayName() } catch { return nil }
        guard supabase.currentUserId == userID,
              isNeeded(signedIn: supabase.isAuthenticated, displayName: name, alreadyAsked: wasAsked(userID)) else { return nil }
        return supabase.appleProvidedName ?? ""
    }

    static func recordAsked() {
        if let userID = SupabaseManager.shared.currentUserId { UserDefaults.standard.set(true, forKey: key(userID)) }
    }

    private static func wasAsked(_ userID: String) -> Bool { UserDefaults.standard.bool(forKey: key(userID)) }
    /// Under the per-account prefix that account deletion sweeps.
    private static func key(_ userID: String) -> String { "clearlist.sharedSync.\(userID.lowercased()).displayNamePrompted" }
}

extension View {
    /// Runs each action assigned to `action`, after asking for a display name
    /// when `DisplayNamePrompt` says so. Save and Cancel both continue.
    func displayNamePrompt(before action: Binding<NameGatedAction?>) -> some View {
        modifier(DisplayNamePromptModifier(action: action))
    }
}

private struct DisplayNamePromptModifier: ViewModifier {
    @Binding var action: NameGatedAction?
    @State private var prompt: Prompt?
    /// Runs when the prompt goes away, however it is dismissed.
    @State private var deferred: NameGatedAction?

    struct Prompt: Identifiable {
        let id = UUID()
        let prefill: String
    }

    func body(content: Content) -> some View {
        content
            .task(id: action?.id) {
                guard let pending = action else { return }
                let prefill = await DisplayNamePrompt.prefillIfNeeded()
                // A newer request (a second tap) replaces this one.
                guard !Task.isCancelled, action?.id == pending.id else { return }
                action = nil
                if let prefill {
                    DisplayNamePrompt.recordAsked()
                    deferred = pending
                    prompt = Prompt(prefill: prefill)
                } else {
                    pending.run()
                }
            }
            .sheet(item: $prompt, onDismiss: {
                let pending = deferred
                deferred = nil
                pending?.run()
            }) { prompt in
                DisplayNamePromptSheet(prefill: prompt.prefill)
            }
    }
}

private struct DisplayNamePromptSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var isSaving = false
    @State private var errorMessage: String?

    init(prefill: String) {
        _name = State(initialValue: ServerBounds.text(prefill, limit: SupabaseManager.maxDisplayNameLength))
    }

    private var trimmed: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 14) {
                Text("What should others call you?")
                    .appFont(size: 22, weight: .bold, design: .rounded)
                    .accessibilityAddTraits(.isHeader)
                Text("People you share lists with see it under the items you add, like “Added 2 min ago by Sam”. You can change it in Settings.")
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
                TextField("Your name", text: $name)
                    #if canImport(UIKit)
                    .textInputAutocapitalization(.words)
                    .textContentType(.name)
                    #endif
                    .submitLabel(.done)
                    .onSubmit(save)
                    .onChange(of: name) {
                        errorMessage = nil
                        // The server takes 1–60 characters; longer can't be saved.
                        let capped = ServerBounds.text(name, limit: SupabaseManager.maxDisplayNameLength)
                        if capped != name { name = capped }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 12)
                    .background(Theme.current.field,
                                in: RoundedRectangle(cornerRadius: AppTheme.Radius.control, style: .continuous))
                if let errorMessage {
                    Text(errorMessage)
                        .appFont(size: 13)
                        .foregroundStyle(Color.warningText)
                }
                Spacer(minLength: 0)
            }
            .padding(20)
            .barsStayPut()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                        .disabled(isSaving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isSaving {
                        ProgressView()
                    } else {
                        BarButton("Save", systemImage: "checkmark", action: save)
                            .fontWeight(.semibold)
                            .disabled(trimmed.isEmpty)
                    }
                }
            }
        }
        .presentationDetents([.medium])
        .interactiveDismissDisabled(isSaving)
    }

    private func save() {
        guard !trimmed.isEmpty, !isSaving else { return }
        isSaving = true
        errorMessage = nil
        Task {
            defer { isSaving = false }
            do {
                try await SupabaseManager.shared.setDisplayName(trimmed)
                dismiss()
            } catch {
                errorMessage = ErrorText.message(for: error)
            }
        }
    }
}
