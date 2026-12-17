//
//  ViewsInboxSettingsSection.swift
//  Clearlist
//
//  Settings ▸ Smart Inbox (S1-12): the one-time AI and privacy consent, the switch for smart filing, the default
//  lane (straight away or overnight) and the opt-in for automatic filing, which is off until the person turns it on.
//  Saved on the server, so every device follows. Learned Rules (S2-02) opens from here; Stage 2 adds a digest and retention.
//
//  OWNER REVIEW: the consent wording below (`consentTitle`, `consentMessage`) and the footer are drafts. They are
//  marked here and listed in the S1-12 hand-off; nothing else in the section is legal or privacy copy.
//
//  Identifiers: `inbox-smart-filing`, `inbox-lane`, `inbox-auto-file`, `inbox-withdraw-consent`, `inbox-settings-note`, `inbox-rules-link`.
//

import SwiftUI

struct InboxSettingsSection: View {
    @State private var model = InboxSettingsModel()
    @State private var askConsent = false
    @State private var confirmWithdraw = false

    // OWNER REVIEW: consent wording.
    static let consentTitle = "Let ClearList Read What You Send?"
    static let consentMessage = "To file a booking, receipt, recipe or link you send, ClearList reads it with an AI service. It keeps the original for 30 days, and nothing is filed until you confirm it, unless you turn on automatic filing. You can withdraw this at any time."

    var body: some View {
        Section {
            if !model.settings.ingestAvailable {
                Text("Smart Inbox isn't available on your account yet.")
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("inbox-settings-note")
            }
            Toggle(isOn: smartFiling) {
                Label("Smart Filing", systemImage: "tray.and.arrow.down")
            }
            .disabled(!model.isLoaded || model.isSaving || !model.settings.ingestAvailable)
            .accessibilityIdentifier("inbox-smart-filing")
            if model.settings.smartFiling {
                Picker("Reading", selection: lane) {
                    Text("Straight Away").tag("instant")
                    Text("Overnight").tag("overnight")
                }
                .disabled(model.isSaving)
                .accessibilityIdentifier("inbox-lane")
                Toggle("File Low-Risk Items Automatically", isOn: autoFile)
                    .disabled(model.isSaving || !model.settings.autoFileAvailable)
                    .accessibilityIdentifier("inbox-auto-file")
            }
            if model.settings.smartFiling {
                InboxRulesLink()
            }
            if model.settings.consentGiven {
                Button("Withdraw Consent", role: .destructive) { confirmWithdraw = true }
                    .accessibilityIdentifier("inbox-withdraw-consent")
            }
            if let message = model.message {
                Text(message)
                    .appFont(size: 13)
                    .foregroundStyle(Color.warningText)
                    .accessibilityIdentifier("inbox-settings-note")
            }
        } header: {
            Text("Smart Inbox")
        } footer: {
            // OWNER REVIEW: footer wording.
            Text(model.settings.smartFiling
                 ? "Things you send to ClearList are read and proposed for you to confirm. Automatic filing only covers low-risk items, and you can undo any of it."
                 : "Send a booking, receipt, recipe or link to ClearList and have it filed for you. Off by default.")
        }
        .task { await model.load() }
        .confirmationDialog(Self.consentTitle, isPresented: $askConsent, titleVisibility: .visible) {
            Button("Agree and Turn On") { Task { await turnOn() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(Self.consentMessage)
        }
        .confirmationDialog("Withdraw Consent?", isPresented: $confirmWithdraw, titleVisibility: .visible) {
            Button("Withdraw Consent", role: .destructive) { Task { await model.withdrawConsent() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Smart filing turns off. What's already filed stays.")
        }
    }

    private var smartFiling: Binding<Bool> {
        Binding(get: { model.settings.smartFiling }, set: { on in
            if !on { Task { await model.setSmartFiling(false) } }
            else if model.settings.consentGiven { Task { await turnOn() } }
            else { askConsent = true }
        })
    }

    private var lane: Binding<String> {
        Binding(get: { model.settings.defaultLane }, set: { value in Task { await model.setDefaultLane(value) } })
    }

    private var autoFile: Binding<Bool> {
        Binding(get: { model.settings.autoFile }, set: { value in Task { await model.setAutoFile(value) } })
    }

    /// Consent (once), the switch, then the first read of the inbox and the capture key.
    private func turnOn() async {
        await model.agreeAndEnable()
        if model.settings.smartFiling { await InboxStore.shared.foreground(scope: nil) }
    }
}
