//
//  ViewsAskEntry.swift
//  Clearlist
//
//  The Ask field with dictation, and the way into Ask ClearList from a list, a project or a shortcut (ClearList V2 G4).
//  Opening it sends nothing. Words are OWNER REVIEW.
//
//  Identifiers: `ask-field`, `ask-dictate`.
//

import SwiftData
import SwiftUI

/// A text field with a microphone. Dictation only fills the field.
struct AskField: View {
    @Binding var text: String
    let prompt: String
    let onSubmit: () -> Void

    #if canImport(UIKit)
    @StateObject private var voice = VoiceInputService()
    @State private var before = ""
    @State private var start: Task<Void, Never>?
    #endif
    @State private var problem: String?

    var body: some View {
        let theme = Theme.current
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .bottom, spacing: 4) {
                TextField(prompt, text: $text, axis: .vertical)
                    .appFont(size: 16)
                    .foregroundStyle(theme.text)
                    .lineLimit(1...6)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("ask-field")
                #if canImport(UIKit)
                Button(action: dictate) {
                    Image(systemName: voice.isRecording ? "stop.circle.fill" : "mic")
                        .appFont(size: 18, weight: .semibold)
                        .foregroundStyle(theme.accent)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(voice.isRecording ? "Stop dictating" : "Dictate")
                .accessibilityIdentifier("ask-dictate")
                #endif
            }
            if let problem {
                Text(problem).appFont(size: 13).foregroundStyle(theme.textSecondary)
            }
        }
        #if canImport(UIKit)
        .onChange(of: voice.transcript) { _, words in
            guard voice.isRecording, !words.isEmpty else { return }
            text = before.isEmpty ? words : "\(before) \(words)"
        }
        .onDisappear(perform: stop)
        #endif
    }

    #if canImport(UIKit)
    private func stop() {
        start?.cancel()
        voice.stopRecording()
    }

    private func dictate() {
        if voice.isRecording { return stop() }
        problem = nil
        before = text.trimmingCharacters(in: .whitespacesAndNewlines)
        start?.cancel()
        start = Task {
            do { try await voice.start() } catch is CancellationError {
            } catch VoiceInputError.permissionDenied {
                problem = "To dictate, allow Microphone and Speech Recognition for ClearList in Settings."
            } catch {
                problem = "Dictation isn't available right now."
            }
        }
    }
    #endif
}

/// A shortcut's words, waiting to fill the field. They are never sent by being here.
nonisolated enum AskShortcut {
    static let openKey = "clearlist.ask.open"
    static let draftKey = "clearlist.ask.draft"

    static func request(_ words: String, in defaults: UserDefaults = .standard) {
        defaults.set(String(words.prefix(AskContext.maxQuestion)), forKey: draftKey)
        defaults.set(true, forKey: openKey)
    }

    /// The words, once.
    static func take(in defaults: UserDefaults = .standard) -> String {
        let words = defaults.string(forKey: draftKey) ?? ""
        defaults.removeObject(forKey: draftKey)
        defaults.removeObject(forKey: openKey)
        return words
    }
}

/// Presents Ask over any screen. `home` holds the status; `onOpen` takes the person to a list.
struct AskPresenter: ViewModifier {
    @Bindable var home: AskHome
    let isOn: Bool
    let onOpen: (UUID) -> Void
    let onAddAsItem: (String) -> Void

    func body(content: Content) -> some View {
        content
            .task(id: isOn) {
                guard isOn else { return }
                home.accountChanged(to: SupabaseManager.shared.accountScope)
                await home.refresh()
            }
            .sheet(item: $home.session) { session in
                AskSheet(session: session, onOpen: onOpen, onAddAsItem: onAddAsItem)
            }
    }
}
