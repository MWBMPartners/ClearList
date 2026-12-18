//
//  ViewsInboxSettingsSection.swift
//  Clearlist
//
//  Settings ▸ Smart Inbox (S1-12): the one-time AI and privacy consent, the switch for smart filing, the default
//  lane (straight away or overnight) and the opt-in for automatic filing, which is off until the person turns it on.
//  Saved on the server, so every device follows. Learned Rules (S2-02) opens from here; The daily digest (with its time) and urgent alerts (S2-13) save as notification preferences.
//
//  OWNER REVIEW: the consent wording below (`consentTitle`, `consentMessage`) and the footer are drafts. They are
//  marked here and listed in the S1-12 hand-off; nothing else in the section is legal or privacy copy.
//
//  Identifiers: `inbox-smart-filing`, `inbox-lane`, `inbox-auto-file`, `inbox-withdraw-consent`, `inbox-settings-note`, `inbox-rules-link`, `inbox-digest`, `inbox-digest-time`, `inbox-urgent-alerts`, `inbox-notify-note`.
//  Your data (S2-14): `inbox-settings-retention`, `inbox-settings-retention-note`, `inbox-settings-shortcuts-link` (help), `inbox-settings-export`, `inbox-settings-delete`, `inbox-settings-data-note`.
//

import SwiftUI

struct InboxSettingsSection: View {
    @State private var model = InboxSettingsModel()
    @State private var notify = InboxNotifyModel()
    @State private var askConsent = false
    @State private var confirmWithdraw = false
    @State private var data = InboxDataModel()
    @State private var confirmDelete = false

    // OWNER REVIEW: consent wording.
    static let consentTitle = "Let ClearList Read What You Send?"
    static let consentMessage = "To file a booking, receipt, recipe or link you send, ClearList reads it with an AI service. It keeps the original for 30 days, and nothing is filed until you confirm it, unless you turn on automatic filing. You can withdraw this at any time."

    static let retentionNote = "ClearList removes the originals and text you shared after this time. Records already filed stay in ClearList."
    static let deleteMessage = "This removes everything the Smart Inbox holds for you, on our servers and on this iPhone: what you sent, what ClearList read, proposals and learned rules. Records already filed into your lists and trips stay. This can't be undone."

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
                Toggle("Daily Digest", isOn: digest)
                    .disabled(!notify.isLoaded || notify.isSaving)
                    .accessibilityIdentifier("inbox-digest")
                if notify.prefs.digest {
                    DatePicker("Digest Time", selection: digestTime, displayedComponents: .hourAndMinute)
                        .disabled(notify.isSaving)
                        .accessibilityIdentifier("inbox-digest-time")
                }
                Toggle("Urgent Alerts", isOn: urgentAlerts)
                    .disabled(!notify.isLoaded || notify.isSaving)
                    .accessibilityIdentifier("inbox-urgent-alerts")
                if let message = notify.message {
                    Text(message)
                        .appFont(size: 13)
                        .foregroundStyle(Color.warningText)
                        .accessibilityIdentifier("inbox-notify-note")
                }
            }
            if model.isLoaded {
                Picker("Keep Originals", selection: retention) {
                    Text("Don't Keep").tag(0)
                    Text("30 Days").tag(30)
                    Text("90 Days").tag(90)
                }
                .disabled(model.isSaving)
                .accessibilityIdentifier("inbox-settings-retention")
                Text(Self.retentionNote)
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("inbox-settings-retention-note")
            }
            InboxCaptureHelpLink()
            Button { Task { await data.export() } } label: {
                // OWNER REVIEW: row title (was "Export Smart Inbox Data").
                Label("Download My Data", systemImage: "square.and.arrow.up")
            }
            .disabled(data.isBusy)
            .accessibilityIdentifier("inbox-settings-export")
            Button(role: .destructive) { confirmDelete = true } label: {
                Label("Delete Smart Inbox Data", systemImage: "trash")
            }
            .disabled(data.isBusy)
            .accessibilityIdentifier("inbox-settings-delete")
            if let message = data.message {
                Text(message)
                    .appFont(size: 13)
                    .foregroundStyle(data.isFailure ? Color.warningText : Color.secondary)
                    .accessibilityIdentifier("inbox-settings-data-note")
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
        .task { await model.load(); await notify.load() }
        .confirmationDialog(Self.consentTitle, isPresented: $askConsent, titleVisibility: .visible) {
            Button("Agree and Turn On") { Task { await turnOn() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(Self.consentMessage)
        }
        .sheet(isPresented: Binding(get: { data.shareFiles != nil }, set: { if !$0 { data.exportFinished() } })) {
            if let files = data.shareFiles { ShareSheetView(items: files.urls) }
        }
        .confirmationDialog("Delete Smart Inbox Data?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete Smart Inbox Data", role: .destructive) { Task { await data.deleteAll() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(Self.deleteMessage)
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

    private var retention: Binding<Int> {
        Binding(get: { model.settings.retentionDays }, set: { value in Task { await model.setRetention(value) } })
    }

    private var digest: Binding<Bool> {
        Binding(get: { notify.prefs.digest }, set: { value in Task { await notify.setDigest(value) } })
    }

    private var urgentAlerts: Binding<Bool> {
        Binding(get: { notify.prefs.urgentAlerts }, set: { value in Task { await notify.setUrgentAlerts(value) } })
    }

    /// The digest's time as a date today, so the picker shows hours and minutes; the server keeps "HH:MM" in the account's zone.
    private var digestTime: Binding<Date> {
        Binding(get: {
            let parts = InboxNotifyPrefs.parse(notify.prefs.digestTime) ?? (8, 0)
            return Calendar.current.date(bySettingHour: parts.hour, minute: parts.minute, second: 0, of: Date()) ?? Date()
        }, set: { value in
            let parts = Calendar.current.dateComponents([.hour, .minute], from: value)
            Task { await notify.setDigestTime(hour: parts.hour ?? 8, minute: parts.minute ?? 0) }
        })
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
