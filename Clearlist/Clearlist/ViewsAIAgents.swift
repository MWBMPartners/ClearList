//
//  ViewsAIAgents.swift
//  Clearlist
//
//  The screens for bring-your-own AI agents (see ServicesAIAgents.swift):
//  a list's AI agent access, the first-time explanation, an item's AI state,
//  and Settings → Connect your AI, Connected AI apps and AI activity.
//

import SwiftUI
import SwiftData

// MARK: - List: AI agent access

struct AIAgentAccessSheet: View {
    let list: ClearList
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var settings = AIListSettingsValue()
    @State private var saved = AIListSettingsValue()
    @State private var slack: AISlackHook?
    @State private var slackURL = ""
    @State private var slackMention = ""
    @State private var showConsent = false
    @State private var working = false
    @State private var failure: String?

    private var agents: AIAgents { .shared }
    private var briefCount: Int { settings.brief?.count ?? 0 }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section {
                        Text("Let your own AI agent, such as Claude or ChatGPT, work through this list one item at a time. Clearlist doesn't run AI itself.")
                            .font(.app(.subheadline))
                            .foregroundStyle(.secondary)
                    }
                    if list.ownsAISettings { ownerControls } else { memberView }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("AI Agent Access")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
                if list.ownsAISettings {
                    ToolbarItem(placement: .confirmationAction) {
                        BarButton("Save", systemImage: "checkmark") { Task { await save() } }
                            .disabled(working || settings == saved || briefCount > AIListSettingsValue.briefLimit)
                            .accessibilityIdentifier("ai-save")
                    }
                }
            }
            .disabled(working)
            .sheet(isPresented: $showConsent) {
                AIConsentSheet { settings.enabled = true }
            }
            .alert("Couldn't save", isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(failure ?? "")
            }
            .task { await load() }
        }
    }

    @ViewBuilder private var ownerControls: some View {
        Section {
            Toggle(isOn: Binding(
                get: { settings.enabled },
                set: { on in
                    if on && !agents.hasConsented { showConsent = true } else { settings.enabled = on }
                }
            )) {
                Label("Let my AI agent work on this list", systemImage: "sparkles")
            }
            .accessibilityIdentifier("ai-access-toggle")
            if list.aiEnabled, let check = AIAgents.shared.lastCheck(for: list) {
                LabeledContent("Last checked", value: "\(check.agent), \(AIStripState.ago(check.checkedAt, now: Date()))")
            }
        } footer: {
            Text(settings.enabled
                 ? "New items are queued for your agent automatically. Connect your AI app in Settings → Connect your AI."
                 : "Your AI can't see this list.")
            .aiNote()
        }

        if settings.enabled {
            Section {
                Picker("What it can do", selection: $settings.mode) {
                    ForEach(AIMode.allCases) { mode in
                        Text(mode.title).tag(mode).accessibilityIdentifier("ai-mode-\(mode.rawValue)")
                    }
                }
                .pickerStyle(.inline)
                .labelsHidden()
            } header: {
                Text("What it can do").aiHeader()
            } footer: {
                Text(settings.mode.detail)
                    .aiNote()
            }

            Section {
                TextField("For example: Summarise in 5 bullets with links", text: Binding(
                    get: { settings.brief ?? "" },
                    set: { settings.brief = $0.isEmpty ? nil : $0 }
                ), axis: .vertical)
                .lineLimit(2...6)
                .accessibilityIdentifier("ai-brief")
            } header: {
                Text("Brief").aiHeader()
            } footer: {
                Text("Instructions your agent follows for this list. \(briefCount)/2,000")
                    .font(.app(.footnote))
                    .foregroundStyle(briefCount > AIListSettingsValue.briefLimit ? Color.red : Theme.current.textSecondary)
            }

            Section {
                Toggle("Only items I add", isOn: $settings.onlyOwnItems)
                    .accessibilityIdentifier("ai-only-own")
            } footer: {
                Text("On a shared list, your AI never sees items other people added.")
                    .aiNote()
            }

            if agents.capabilities?.slackBridge == true { slackSection }
        }

        Section {
            NavigationLink {
                ConnectYourAIView()
            } label: {
                Label("Connect your AI app", systemImage: "link.badge.plus")
            }
        }
    }

    @ViewBuilder private var slackSection: some View {
        Section {
            if let slack {
                LabeledContent("Webhook", value: "…\(slack.last4)")
                if let mention = slack.mention { LabeledContent("Mentions", value: mention) }
                Button("Disconnect Slack", role: .destructive) { Task { await disconnectSlack() } }
                    .foregroundStyle(.red)
            } else {
                SecureField("Incoming webhook URL", text: $slackURL)
                    #if canImport(UIKit)
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
                    #endif
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("ai-slack-url")
                TextField("Mention, for example @Claude", text: $slackMention)
                    .autocorrectionDisabled()
                Button("Connect Slack") { Task { await connectSlack() } }
                    .disabled(!slackURL.hasPrefix("https://hooks.slack.com/"))
            }
        } header: {
            Text("Slack (optional)").aiHeader()
        } footer: {
            Text("Posts each new task to a Slack channel, so an agent that lives in Slack starts straight away. The item's text is sent to Slack. The URL is stored encrypted and never shown again.")
                .aiNote()
        }
    }

    @ViewBuilder private var memberView: some View {
        Section {
            LabeledContent("AI agent", value: list.aiEnabled ? list.ai.title : "Off")
        } footer: {
            Text("Only the list's owner can change this. Their AI works only on items they add unless they choose otherwise.")
                .aiNote()
        }
    }

    private func load() async {
        settings = AIListSettingsValue(list)
        saved = settings
        await agents.refresh()
        if list.ownsAISettings, list.isSharedRemotely {
            slack = try? await agents.settings(for: list)
        }
    }

    private func save() async {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { dismiss(); return }
        working = true
        defer { working = false }
        do {
            var value = settings
            value.brief = value.brief?.trimmingCharacters(in: .whitespacesAndNewlines)
            if value.brief?.isEmpty == true { value.brief = nil }
            try await agents.save(value, for: list)
            dismiss()
        } catch {
            failure = AIErrors.message(error)
        }
    }

    private func connectSlack() async {
        working = true
        defer { working = false }
        do {
            if !list.isSharedRemotely || !list.aiEnabled {
                var value = settings
                value.enabled = true
                try await agents.save(value, for: list)
                saved = value
            }
            let mention = slackMention.trimmingCharacters(in: .whitespacesAndNewlines)
            slack = try await agents.connectSlack(slackURL.trimmingCharacters(in: .whitespacesAndNewlines),
                                                  mention: mention.isEmpty ? nil : mention, for: list)
            slackURL = ""
        } catch {
            failure = AIErrors.message(error)
        }
    }

    private func disconnectSlack() async {
        working = true
        defer { working = false }
        do {
            try await agents.disconnectSlack(for: list)
            slack = nil
        } catch {
            failure = AIErrors.message(error)
        }
    }
}

enum AIErrors {
    /// The server's own words where they're written for people.
    static func message(_ error: Error) -> String {
        if case SupabaseError.httpError(_, let message) = error {
            if message.contains("AI_CONSENT_REQUIRED") { return "Read and accept the explanation first." }
            if !message.hasPrefix("HTTP ") { return message }
        }
        if error is SharedListError { return error.localizedDescription }
        return "Check your connection and try again."
    }
}

// MARK: - First-time explanation

/// Shown before AI is switched on for any list the first time. Agreeing is
/// stored (with the time) in the account and on this device.
struct AIConsentSheet: View {
    let onAgree: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var working = false
    @State private var failed = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    Image(systemName: "sparkles")
                        .font(.app(size: 40, weight: .semibold))
                        .foregroundStyle(Theme.current.accent)
                        .accessibilityHidden(true)
                    Text("Before you turn on AI")
                        .font(.app(.title2, weight: .bold))
                    point("person.crop.circle.badge.checkmark", "Your AI agent, not Clearlist",
                          "Clearlist doesn't use AI itself. The AI app you connect, for example Claude (Anthropic) or ChatGPT (OpenAI), does the work through your own account with them.")
                    point("eye", "What it can see",
                          "Only lists you turn this on for: their names, items, notes and your brief. Nothing else in your account.")
                    point("arrow.up.forward.app", "Where your data goes",
                          "To work on a list, its items are sent to the AI app you connect and handled under that company's privacy policy. If you connect Slack, new tasks are posted to your Slack channel.")
                    point("hand.raised", "You're in control",
                          "Choose what it may do on each list, see everything it did in AI activity, and disconnect it any time in Settings → Connected AI apps.")
                    Button("Read Clearlist's privacy policy") { openURL(AIConnect.privacyURL) }
                        .font(.app(.subheadline, weight: .semibold))
                    if failed {
                        Text("Couldn't save that. Check your connection and try again.")
                            .font(.app(.footnote))
                            .foregroundStyle(.red)
                    }
                }
                .padding(24)
            }
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: 10) {
                    Button {
                        Task { await agree() }
                    } label: {
                        Text(working ? "Saving…" : "Continue")
                            .accentButton(color: working ? Theme.current.textTertiary : Theme.current.accent)
                    }
                    .buttonStyle(.plain)
                    .disabled(working)
                    .accessibilityIdentifier("ai-consent-continue")
                    Button("Not now") { dismiss() }
                        .font(.app(.subheadline))
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 8)
            }
        }
        .presentationDetents([.large])
    }

    private func point(_ symbol: String, _ title: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: symbol)
                .font(.app(size: 20))
                .foregroundStyle(Theme.current.accent)
                .frame(width: 28)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.app(.headline))
                Text(text).font(.app(.subheadline)).foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func agree() async {
        working = true
        defer { working = false }
        do {
            try await AIAgents.shared.consent()
            onAgree()
            dismiss()
        } catch {
            failed = true
        }
    }
}

// MARK: - Item: status badge and details

/// A small mark on the row for an item an agent is involved with.
struct AIStatusBadge: View {
    let item: ListItem

    var body: some View {
        let status = item.ai
        let theme = Theme.current
        Group {
            switch status {
            case .idle:
                EmptyView()
            case .working:
                WorkingRobot(size: 15)
            default:
                Image(systemName: status.symbol)
                    .font(.app(size: 14, weight: .semibold))
                    .foregroundStyle(color(status, theme))
            }
        }
        .accessibilityElement()
        .accessibilityLabel(label(status))
        .accessibilityIdentifier("ai-status-\(status.rawValue)")
    }

    private func color(_ status: AIStatus, _ theme: Theme) -> Color {
        switch status {
        case .needsInput: return .orange
        case .failed: return .red
        case .done: return theme.accent
        default: return theme.textTertiary
        }
    }

    private func label(_ status: AIStatus) -> String {
        status == .working ? "\(AIAgents.shared.name(ofClient: item.aiClaimedBy).capitalizedFirst) is working on this" : status.title
    }
}

/// The row's second line when an agent needs attention or is on it.
enum AIRowText {
    static func line(for item: ListItem) -> String? {
        switch item.ai {
        case .needsInput: return "Question: \(item.aiQuestion ?? "tap to answer")"
        case .working: return "\(AIAgents.shared.name(ofClient: item.aiClaimedBy).capitalizedFirst) is working on this"
        case .failed: return aiFirstLine(item.aiResult).map { "Couldn't do it: \($0)" } ?? "Couldn't do it · tap to retry"
        case .done: return item.isChecked ? aiFirstLine(item.aiResult) : nil
        default: return nil
        }
    }
}

/// The item sheet's AI section: answer a question, read the result, retry.
struct AIItemSection: View {
    let item: ListItem
    let isReadOnly: Bool
    @State private var answer = ""
    @State private var feedback = ""
    @State private var redoing = false
    @State private var expanded = false
    @State private var working = false
    @State private var failure: String?

    var body: some View {
        let status = item.ai
        let theme = Theme.current
        VStack(alignment: .leading, spacing: 0) {
            Text("AI agent")
                .font(.app(size: 13, weight: .semibold))
                .textCase(.uppercase)
                .foregroundStyle(.secondary)
                .padding(.bottom, 6)
            VStack(alignment: .leading, spacing: 12) {
                Label {
                    Text(title(status)).font(.app(.subheadline, weight: .semibold))
                } icon: {
                    if status == .working { WorkingRobot(size: 16) } else { Image(systemName: status.symbol) }
                }
                .accessibilityElement(children: .combine)

                switch status {
                case .idle:
                    Text(item.list?.ai.queuesItems == true ? "Not queued. Untick it to queue it again." : "This list is read only for AI.")
                        .font(.app(.footnote)).foregroundStyle(.secondary)
                case .queued:
                    Text("Your AI works through items in list order and will pick this up when it next checks Clearlist.")
                        .font(.app(.footnote)).foregroundStyle(.secondary)
                case .working:
                    EmptyView()
                case .needsInput:
                    if let question = item.aiQuestion {
                        Text("“\(question)”").font(.app(.body))
                    }
                    if !isReadOnly {
                        TextField("Your answer", text: $answer, axis: .vertical)
                            .lineLimit(1...4)
                            .padding(10)
                            .background(theme.surface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                            .accessibilityIdentifier("ai-answer-field")
                        let canSend = !working && !answer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        Button {
                            Task { await requeue(with: answer) }
                        } label: {
                            Text("Send answer").accentButton(color: canSend ? theme.accent : theme.textTertiary)
                        }
                        .buttonStyle(.plain)
                        .disabled(!canSend)
                        .accessibilityIdentifier("ai-send-answer")
                    }
                    Text("The list's queue is paused until you answer.")
                        .font(.app(.footnote)).foregroundStyle(.secondary)
                case .done, .failed:
                    if let result = item.aiResult, !result.isEmpty {
                        Text(Self.markdown(result))
                            .font(.app(.body))
                            .lineLimit(expanded ? nil : 6)
                            .textSelection(.enabled)
                        if result.count > 280 {
                            Button(expanded ? "Show less" : "Show more") { withAnimation { expanded.toggle() } }
                                .font(.app(.footnote, weight: .semibold))
                        }
                    }
                    if status == .done, !isReadOnly { redoControls(theme) }
                    if status == .failed, !isReadOnly {
                        Button {
                            Task { await requeue(with: nil) }
                        } label: {
                            Label("Retry", systemImage: "arrow.clockwise").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                        .disabled(working)
                        .accessibilityIdentifier("ai-retry")
                    }
                }
                if let given = item.aiAnswer, status != .needsInput {
                    Text("You said: \(given)").font(.app(.footnote)).foregroundStyle(.secondary)
                }
                if let failure {
                    Text(failure).font(.app(.footnote)).foregroundStyle(.red)
                }
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(theme.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    /// "Redo": send a finished item back with what to do differently.
    @ViewBuilder private func redoControls(_ theme: Theme) -> some View {
        if redoing {
            TextField("What should it do differently?", text: $feedback, axis: .vertical)
                .lineLimit(1...4)
                .padding(10)
                .background(theme.surface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .accessibilityIdentifier("ai-redo-field")
            HStack {
                Button("Cancel") { redoing = false; feedback = "" }
                    .buttonStyle(.bordered)
                let canSend = !working && !feedback.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                Button {
                    Task { await sendBack() }
                } label: {
                    Text("Send back").accentButton(color: canSend ? theme.accent : theme.textTertiary)
                }
                .buttonStyle(.plain)
                .disabled(!canSend)
                .accessibilityIdentifier("ai-redo-send")
            }
            Text("It comes off Done by AI and goes back to your AI with your note.")
                .font(.app(.footnote)).foregroundStyle(.secondary)
        } else {
            Button {
                withAnimation { redoing = true }
            } label: {
                Label("Not right? Redo it", systemImage: "arrow.uturn.backward").frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            .accessibilityIdentifier("ai-redo")
        }
    }

    private func sendBack() async {
        working = true
        defer { working = false }
        do {
            let note = feedback.trimmingCharacters(in: .whitespacesAndNewlines)
            try await AIAgents.shared.redo(item, feedback: note.isEmpty ? nil : note)
            feedback = ""
            redoing = false
            failure = nil
        } catch {
            failure = AIErrors.message(error)
        }
    }

    private func title(_ status: AIStatus) -> String {
        let name = AIAgents.shared.name(ofClient: item.aiClaimedBy).capitalizedFirst
        switch status {
        case .working: return "\(name) is working on this"
        case .done: return item.aiClaimedBy == nil ? status.title : "Done by \(name)"
        case .needsInput: return item.aiClaimedBy == nil ? status.title : "\(name) has a question"
        case .failed: return item.aiClaimedBy == nil ? status.title : "\(name) couldn't do this"
        default: return status.title
        }
    }

    /// An agent's result is markdown (links, bullets); plain text if it isn't valid.
    static func markdown(_ text: String) -> AttributedString {
        (try? AttributedString(markdown: text, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)))
            ?? AttributedString(text)
    }

    private func requeue(with text: String?) async {
        working = true
        defer { working = false }
        do {
            let trimmed = text?.trimmingCharacters(in: .whitespacesAndNewlines)
            try await AIAgents.shared.answer(item, with: trimmed?.isEmpty == true ? nil : trimmed)
            answer = ""
            failure = nil
        } catch {
            failure = AIErrors.message(error)
        }
    }
}

private extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}

private extension View {
    /// A Form section's title, small and quiet as iOS shows them (the app's
    /// root style would otherwise make it body text).
    func aiHeader() -> some View {
        font(.app(.footnote, weight: .semibold)).foregroundStyle(Theme.current.textSecondary)
    }

    /// A Form section's explanation underneath.
    func aiNote() -> some View {
        font(.app(.footnote)).foregroundStyle(Theme.current.textSecondary)
    }
}

// MARK: - Settings

struct AIAgentsSettingsSection: View {
    var body: some View {
        if AIAgents.shared.isAvailable {
            Section {
                NavigationLink {
                    ConnectYourAIView()
                } label: {
                    Label("Connect your AI", systemImage: "link.badge.plus")
                }
                NavigationLink {
                    ConnectedAIAppsView()
                } label: {
                    Label("Connected AI apps", systemImage: "app.connected.to.app.below.fill")
                }
                NavigationLink {
                    AIActivityView()
                } label: {
                    Label("AI activity", systemImage: "list.bullet.rectangle")
                }
            } header: {
                Label("AI agents", systemImage: "sparkles").aiHeader()
            } footer: {
                Text("Let your own AI agent work through lists you choose. Turn it on for a list from the list's ⋯ menu.")
                    .aiNote()
            }
        }
    }
}

struct ConnectYourAIView: View {
    @State private var copied: String?

    var body: some View {
        Form {
            Group {
                Section {
                    Text(AIConnect.serverURL)
                        .font(.appNumber(size: 13))
                        .textSelection(.enabled)
                        .accessibilityIdentifier("ai-connect-url")
                    copyButton("Copy server URL", AIConnect.serverURL, id: "url")
                } header: {
                    Text("Server URL").aiHeader()
                } footer: {
                    Text("Paste this into your AI app as a custom connector. You'll sign in with Apple and choose what it may do.")
                        .aiNote()
                }

                Section {
                    Text("Open a list, tap ⋯ → AI Agent Access, and turn it on. Your AI sees only those lists.")
                } header: {
                    Text("1. Choose lists").aiHeader()
                }

                Section {
                    step("Claude", "Settings → Connectors → Add custom connector. Name it Clearlist, paste the URL, then Connect.")
                    step("ChatGPT / Dots", "Plugins → Add → Create MCP App. Paste the URL, choose OAuth, then Connect.")
                } header: {
                    Text("2. Add Clearlist to your AI app").aiHeader()
                }

                Section {
                    prompt("For Claude (a scheduled task)", AIConnect.claudePrompt, id: "claude")
                    prompt("For Dots (an ongoing goal)", AIConnect.dotsPrompt, id: "dots")
                } header: {
                    Text("3. Tell it when to check").aiHeader()
                } footer: {
                    Text("Your agent decides when to look at your lists. Clearlist never runs AI itself, so your own AI subscription covers the work.")
                        .aiNote()
                }
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle("Connect your AI")
    }

    private func step(_ title: String, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title).font(.app(.subheadline, weight: .semibold))
            Text(text).font(.app(.subheadline)).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }

    private func prompt(_ title: String, _ text: String, id: String) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.app(.subheadline, weight: .semibold))
            Text(text).font(.app(.subheadline)).foregroundStyle(.secondary).textSelection(.enabled)
            copyButton("Copy instructions", text, id: id)
        }
    }

    private func copyButton(_ title: String, _ text: String, id: String) -> some View {
        Button {
            OutgoingShare.copy(text)
            copied = id
        } label: {
            Label(copied == id ? "Copied" : title, systemImage: copied == id ? "checkmark" : "doc.on.doc")
        }
        .accessibilityIdentifier("ai-copy-\(id)")
    }
}

struct ConnectedAIAppsView: View {
    @State private var apps: [ConnectedAIApp] = []
    @State private var loaded = false
    @State private var failed = false
    @State private var revoking: ConnectedAIApp?

    var body: some View {
        List {
            Group {
                if loaded && apps.isEmpty && !failed {
                    Section {
                        Text("No AI apps are connected.").foregroundStyle(.secondary)
                        NavigationLink("Connect your AI") { ConnectYourAIView() }
                    }
                }
                if failed {
                    Section { Text("Couldn't load your connected apps. Pull to try again.").foregroundStyle(.secondary) }
                }
                ForEach(apps) { app in
                    Section {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(app.name).font(.app(.headline))
                            AIAppTrustMark(app: app)
                            Text(app.permissionSummary).font(.app(.subheadline)).foregroundStyle(.secondary)
                            Text(dates(app)).font(.app(.footnote)).foregroundStyle(.tertiary)
                        }
                        .accessibilityElement(children: .combine)
                        Button("Revoke", role: .destructive) { revoking = app }
                            .foregroundStyle(.red)
                            .accessibilityIdentifier("ai-revoke-\(app.name)")
                    }
                }
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle("Connected AI apps")
        .overlay { if !loaded { ProgressView() } }
        .task { await load() }
        .refreshable { await load() }
        .confirmationDialog("Revoke \(revoking?.name ?? "this app")?", isPresented: Binding(
            get: { revoking != nil }, set: { if !$0 { revoking = nil } }), titleVisibility: .visible) {
            Button("Revoke", role: .destructive) {
                if let app = revoking { Task { await revoke(app) } }
            }
        } message: {
            Text(revokeMessage)
        }
    }

    private var revokeMessage: String {
        let trust = revoking.map { "\($0.trustLabel). " } ?? ""
        return trust + "It stops working straight away. You can connect it again later."
    }

    private func dates(_ app: ConnectedAIApp) -> String {
        var parts: [String] = []
        if let connected = app.connectedAt { parts.append("Connected \(connected.formatted(date: .abbreviated, time: .omitted))") }
        parts.append(app.lastUsedAt.map { "Last used \($0.formatted(.relative(presentation: .named)))" } ?? "Not used yet")
        return parts.joined(separator: " · ")
    }

    private func load() async {
        do {
            apps = try await AIAgents.shared.connectedApps()
            failed = false
        } catch {
            failed = true
        }
        loaded = true
    }

    private func revoke(_ app: ConnectedAIApp) async {
        do {
            try await AIAgents.shared.revoke(app)
            apps.removeAll { $0.id == app.id }
        } catch {
            failed = true
        }
    }
}

/// "Verified" (green) when ClearList checked who the app is; otherwise
/// "Unverified · host" (orange): its name is only what it calls itself.
struct AIAppTrustMark: View {
    let app: ConnectedAIApp

    var body: some View {
        Label(app.trustLabel, systemImage: app.verified ? "checkmark.seal.fill" : "exclamationmark.triangle.fill")
            .font(.app(.footnote, weight: .semibold))
            .foregroundStyle(app.verified ? Theme.current.accent : Color.orange)
            .accessibilityIdentifier("ai-trust-\(app.clientID)")
    }
}

struct AIActivityView: View {
    @State private var rows: [AIActivityRow] = []
    @State private var loaded = false
    @State private var failed = false

    private var days: [(String, [AIActivityRow])] {
        let calendar = Calendar.current
        let grouped = Dictionary(grouping: rows) { row in
            calendar.startOfDay(for: SupabaseTimestamp.parse(row.createdAt) ?? .distantPast)
        }
        return grouped.keys.sorted(by: >).map { day in
            let title = calendar.isDateInToday(day) ? "Today"
                : calendar.isDateInYesterday(day) ? "Yesterday"
                : day.formatted(date: .complete, time: .omitted)
            return (title, grouped[day] ?? [])
        }
    }

    var body: some View {
        List {
            Group {
                if loaded && rows.isEmpty && !failed {
                    Text("Nothing yet. Everything your AI does on your lists shows up here.")
                        .foregroundStyle(.secondary)
                }
                if failed {
                    Text("Couldn't load activity. Pull to try again.").foregroundStyle(.secondary)
                }
                ForEach(days, id: \.0) { day, entries in
                    Section {
                        ForEach(entries) { row in
                            HStack(alignment: .top, spacing: 12) {
                                Image(systemName: AIActivityText.symbol(row.action))
                                    .foregroundStyle(Theme.current.accent)
                                    .frame(width: 22)
                                    .accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(AIActivityText.sentence(row, names: AIAgents.shared.clientNames))
                                        .font(.app(.subheadline))
                                    if let time = SupabaseTimestamp.parse(row.createdAt) {
                                        Text(time.formatted(date: .omitted, time: .shortened))
                                            .font(.app(.footnote))
                                            .foregroundStyle(.secondary)
                                    }
                                }
                            }
                            .accessibilityElement(children: .combine)
                        }
                    } header: {
                        Text(day).aiHeader()
                    }
                }
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle("AI activity")
        .overlay { if !loaded { ProgressView() } }
        .task { await load() }
        .refreshable { await load() }
    }

    private func load() async {
        do {
            rows = try await AIAgents.shared.activity()
            failed = false
        } catch {
            failed = true
        }
        loaded = true
    }
}

// MARK: - Robot icon

/// A small robot, drawn in the weight of the system's line icons (there's no
/// SF Symbol for one): marks lists the person's AI can see, as person.2 marks
/// lists shared with people. Takes the foreground style.
struct RobotIcon: View {
    var size: CGFloat = 16

    /// The robot as a template image, tinted like a symbol, for a toolbar
    /// item: a bar standing down the side (iPhone Duo) shows an item only by
    /// its image, never a drawn view.
    @MainActor static let barImage: Image = {
        let renderer = ImageRenderer(content: RobotIcon(size: 21).foregroundStyle(.black))
        renderer.scale = 3
        guard let cgImage = renderer.cgImage else { return Image(systemName: "sparkles") }
        return Image(decorative: cgImage, scale: 3).renderingMode(.template)
    }()

    var body: some View {
        let line = max(1, size * 0.085)
        ZStack {
            RobotOutline().stroke(style: StrokeStyle(lineWidth: line, lineCap: .round, lineJoin: .round))
            RobotFeatures().fill()
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }

    private struct RobotOutline: Shape {
        func path(in r: CGRect) -> Path {
            let w = r.width, h = r.height
            func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: r.minX + x * w, y: r.minY + y * h) }
            var path = Path()
            path.addRoundedRect(in: CGRect(origin: p(0.17, 0.27), size: CGSize(width: 0.66 * w, height: 0.58 * h)),
                                cornerSize: CGSize(width: 0.17 * w, height: 0.17 * h), style: .continuous)
            path.move(to: p(0.5, 0.27)); path.addLine(to: p(0.5, 0.13))          // antenna
            path.move(to: p(0.17, 0.5)); path.addLine(to: p(0.06, 0.5))          // ears
            path.addLine(to: p(0.06, 0.64))
            path.move(to: p(0.83, 0.5)); path.addLine(to: p(0.94, 0.5))
            path.addLine(to: p(0.94, 0.64))
            path.move(to: p(0.39, 0.7)); path.addLine(to: p(0.61, 0.7))          // mouth
            return path
        }
    }

    private struct RobotFeatures: Shape {
        func path(in r: CGRect) -> Path {
            let w = r.width, h = r.height
            func dot(_ x: CGFloat, _ y: CGFloat, _ radius: CGFloat) -> CGRect {
                CGRect(x: r.minX + (x - radius) * w, y: r.minY + (y - radius) * h, width: 2 * radius * w, height: 2 * radius * h)
            }
            var path = Path()
            path.addEllipse(in: dot(0.5, 0.09, 0.065))   // antenna tip
            path.addEllipse(in: dot(0.38, 0.5, 0.07))    // eyes
            path.addEllipse(in: dot(0.62, 0.5, 0.07))
            return path
        }
    }
}

/// The robot at work: bobs gently (still for Reduce Motion).
struct WorkingRobot: View {
    var size: CGFloat = 15
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var up = false

    var body: some View {
        RobotIcon(size: size)
            .foregroundStyle(Theme.current.accent)
            .offset(y: up ? -1.5 : 1.5)
            .rotationEffect(.degrees(up ? -6 : 6))
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.55).repeatForever(autoreverses: true), value: up)
            .onAppear { if !reduceMotion { up = true } }
    }
}

/// Who can see a list, at the end of its row on Lists: people (person.2),
/// the person's AI (the robot), and an orange dot while the AI waits for an answer.
struct ListAccessMarks: View {
    let list: ClearList
    var size: CGFloat = 14

    var body: some View {
        let shared = list.isSharedWithPeople || list.cloudShareRecordName != nil
        let question = list.aiHasQuestion
        HStack(spacing: 5) {
            if shared {
                Image(systemName: "person.2").font(.app(size: size))
            }
            if list.aiEnabled {
                RobotIcon(size: size + 2)
                    .overlay(alignment: .topTrailing) {
                        if question {
                            Circle().fill(Color.orange)
                                .frame(width: size * 0.5, height: size * 0.5)
                                .overlay(Circle().stroke(Theme.current.canvas, lineWidth: 1.5))
                                .offset(x: size * 0.22, y: -size * 0.18)
                        }
                    }
                    .opacity(list.aiPaused ? 0.45 : 1)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label(shared: shared, question: question))
        .accessibilityIdentifier("list-access-\(list.name)")
    }

    private func label(shared: Bool, question: Bool) -> String {
        var parts: [String] = []
        if shared { parts.append("Shared") }
        if list.aiEnabled { parts.append(list.aiPaused ? "Your AI can see it, paused" : "Your AI can see it") }
        if list.aiEnabled, let check = AIAgents.shared.lastCheck(for: list) {
            parts.append("\(check.agent) checked \(AIStripState.ago(check.checkedAt, now: Date()))")
        }
        if question { parts.append("your AI has a question") }
        return parts.joined(separator: ", ")
    }
}

/// At the top of an AI list: when the person's AI last looked ("Claude
/// checked 12 min ago · 3 waiting"), a nudge if it has gone quiet with work
/// waiting or never looked, and Resume while paused.
struct AIStatusStrip: View {
    let list: ClearList
    @State private var working = false
    @State private var showConnect = false

    var body: some View {
        let theme = Theme.current
        TimelineView(.periodic(from: .now, by: 30)) { context in
            let state = AIStripState(list: list, check: AIAgents.shared.lastCheck(for: list), now: context.date)
            HStack(spacing: 10) {
                RobotIcon(size: 18)
                    .foregroundStyle(state.isQuiet ? Color.orange : list.aiPaused ? theme.textTertiary : theme.accent)
                Text(state.text)
                    .font(.app(.subheadline))
                    .foregroundStyle(state.isQuiet ? Color.orange : theme.textSecondary)
                    .lineLimit(2)
                    .accessibilityIdentifier("ai-strip")
                Spacer(minLength: 8)
                if list.aiPaused, list.ownsAISettings {
                    Button("Resume") {
                        working = true
                        Task { try? await AIAgents.shared.setPaused(false, for: list); working = false }
                    }
                    .font(.app(.subheadline, weight: .semibold))
                    .disabled(working)
                    .accessibilityIdentifier("ai-resume")
                } else if state.needsHelp {
                    Button(state.check == nil ? "Set up" : "Help") { showConnect = true }
                        .font(.app(.subheadline, weight: .semibold))
                        .accessibilityIdentifier("ai-strip-help")
                }
            }
            .padding(12)
            .background(theme.field, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .sheet(isPresented: $showConnect) {
            NavigationStack {
                ConnectYourAIView()
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            BarButton("Done", systemImage: "checkmark") { showConnect = false }
                        }
                    }
            }
        }
    }
}

/// What the AI strip says. Separate from the view so it can be tested.
struct AIStripState {
    let list: ClearList
    let check: AIListCheck?
    let now: Date

    var queued: Int { list.items.filter { $0.ai == .queued && !$0.isChecked }.count }

    /// Work is waiting and the agent hasn't looked for a while: its schedule may have stopped.
    var isQuiet: Bool {
        guard !list.aiPaused, list.ai.queuesItems, queued > 0, let check else { return false }
        return now.timeIntervalSince(check.checkedAt) > AIListCheck.quietAfter
    }

    var needsHelp: Bool { !list.aiPaused && (check == nil || isQuiet) }

    var text: String {
        if list.aiPaused { return "Your AI is paused on this list." }
        guard let check else { return "Your AI hasn't checked this list yet." }
        let ago = Self.ago(check.checkedAt, now: now)
        if isQuiet { return "\(check.agent) last checked \(ago), with \(queued) waiting." }
        let tail = !list.ai.queuesItems ? "" : queued == 0 ? " · all caught up" : " · \(queued) waiting"
        return "\(check.agent) checked \(ago)\(tail)"
    }

    /// "just now", "12 min ago", "3 hr ago", "2 days ago".
    static func ago(_ date: Date, now: Date, locale: Locale = .current) -> String {
        guard now.timeIntervalSince(date) >= 60 else { return "just now" }
        let formatter = RelativeDateTimeFormatter()
        formatter.unitsStyle = .short
        formatter.locale = locale
        return formatter.localizedString(for: date, relativeTo: now)
    }
}
