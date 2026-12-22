//
//  ViewsComponentsDictationButton.swift
//  Clearlist
//
//  The microphone on V2's quick add (ClearList V2 G7), using the app's dictation (`VoiceInputService`). What is heard goes
//  into the field to be read and changed; nothing is added until the person confirms it as they would typed words.
//
//  Identifiers: `quick-add-mic`. Words are OWNER REVIEW.
//

import SwiftUI

/// The field's text while dictating: what was there, then what has been heard.
nonisolated enum DictationText {
    static func join(_ before: String, _ heard: String) -> String {
        let before = before.trimmingCharacters(in: .whitespacesAndNewlines)
        let heard = heard.trimmingCharacters(in: .whitespacesAndNewlines)
        if heard.isEmpty { return before }
        return before.isEmpty ? heard : "\(before), \(heard)"
    }
}

struct DictationButton: View {
    @Binding var text: String
    /// Set once words have been heard, so they can be added as several items.
    @Binding var heard: Bool

    #if canImport(UIKit)
    @StateObject private var voice = VoiceInputService()
    @State private var start: Task<Void, Never>?
    @State private var before = ""
    /// What this button last put in the field: any other change is the person's, and ends the dictation.
    @State private var written = ""
    @State private var denied = false
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    #endif

    var body: some View {
        #if canImport(UIKit)
        let theme = Theme.current
        Button(action: toggle) {
            Image(systemName: voice.isRecording ? "mic.fill" : "mic")
                .appFont(size: 16)
                .foregroundStyle(voice.isRecording ? Color.warningText : theme.textSecondary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(voice.isRecording ? "Stop voice input" : "Add by voice")
        .accessibilityIdentifier("quick-add-mic")
        .onChange(of: voice.transcript) { _, transcript in
            guard voice.isRecording, !transcript.isEmpty else { return }
            written = DictationText.join(before, transcript)
            text = written
            heard = true
        }
        .onChange(of: text) { if voice.isRecording && text != written { stop() } }
        .onChange(of: scenePhase) { if scenePhase != .active { stop() } }
        .onDisappear { stop() }
        .alert("Microphone Access Required", isPresented: $denied) {
            Button("Open Settings") {
                if let url = URL(string: "app-settings:") { openURL(url) }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Allow microphone access in Settings to add items by voice.")
        }
        #endif
    }

    #if canImport(UIKit)
    private func toggle() {
        if voice.isRecording { return stop() }
        start?.cancel()
        start = Task {
            before = text
            written = text
            voice.transcript = ""
            do {
                try await voice.start()
            } catch VoiceInputError.permissionDenied {
                denied = true
            } catch is CancellationError {
            } catch {
                HapticFeedback.notification(.error)
            }
        }
    }

    private func stop() {
        start?.cancel()
        start = nil
        if voice.isRecording { voice.stopRecording() }
    }
    #endif
}
