//
//  ViewsInboxRulesView.swift
//  Clearlist
//
//  Settings ▸ Smart Inbox ▸ Learned Rules (S2-02): what ClearList has learned from your choices, what you told it to
//  always do, and each rule's state (suggested, active, paused or expired) with the server's own explanation. A rule
//  can be used, edited, paused, resumed or reset, and every rule can be forgotten at once after a confirmation.
//  Nothing is filed by a rule unless automatic filing is on (Settings ▸ Smart Inbox).
//
//  Identifiers: `inbox-rules-link` (the Settings row), `inbox-rules-list`, `inbox-rules-empty`, `inbox-rules-note`,
//  `inbox-rules-row-<id>`, `inbox-rules-state-<id>`, `inbox-rules-explanation-<id>`, `inbox-rules-use-<id>`,
//  `inbox-rules-edit-<id>`, `inbox-rules-pause-<id>`, `inbox-rules-resume-<id>`, `inbox-rules-reset-<id>`,
//  `inbox-rules-reset-all`, `inbox-rules-edit-outcome`, `inbox-rules-edit-list`, `inbox-rules-edit-save`,
//  `inbox-rules-edit-cancel`. `<id>` is the lower-case rule id.
//

import SwiftUI

/// The row in Settings that opens the screen.
struct InboxRulesLink: View {
    var body: some View {
        NavigationLink {
            Pushed { InboxRulesView() }
        } label: {
            Label("Learned Rules", systemImage: "wand.and.stars")
        }
        .accessibilityIdentifier("inbox-rules-link")
    }
}

struct InboxRulesView: View {
    @State private var model = InboxRulesModel()
    @State private var editing: InboxRule?
    @State private var resetting: InboxRule?
    @State private var confirmResetAll = false

    var body: some View {
        List {
            if V2Flags.shell() {
                InboxLearnedSections(changed: { Task { await model.load() } })
                FilingRuleSections()
            }
            // V2 says what it learned above, so these are only shown once there are some.
            if !V2Flags.shell() || !model.rules.isEmpty || model.message != nil {
                Section {
                    if let message = model.message {
                        Text(message)
                            .appFont(size: 13)
                            .foregroundStyle(Color.warningText)
                            .accessibilityIdentifier("inbox-rules-note")
                    }
                    if model.isLoaded && model.rules.isEmpty {
                        ContentUnavailableView("No Rules Yet", systemImage: "wand.and.stars",
                                               description: Text("When you file the same kind of item the same way a few times, ClearList suggests a rule here."))
                            .accessibilityIdentifier("inbox-rules-empty")
                    }
                    ForEach(model.rules) { rule in
                        ruleRow(rule)
                    }
                } footer: {
                    Text(model.automation
                         ? "Rules only file things by themselves while automatic filing is on. Sensitive items, payments, shared lists and anything unclear always wait for you."
                         : "These rules only suggest while automatic filing is off.")
                        .sectionNote()
                }
                .styledRow()
            }
            if !model.rules.isEmpty {
                Section {
                    Button("Reset All Rules", role: .destructive) { confirmResetAll = true }
                        .frame(minHeight: 44)
                        .disabled(model.isWorking)
                        .accessibilityIdentifier("inbox-rules-reset-all")
                }
                .styledRow()
            }
        }
        .styledList()
        .accessibilityIdentifier("inbox-rules-list")
        .navigationTitle("Learned Rules")
        .navigationBarTitleDisplayMode(.inline)
        .task { await model.load() }
        .refreshable { await model.load() }
        .sheet(item: $editing) { rule in
            InboxRuleEditSheet(rule: rule) { outcome, hint in
                Task { await model.edit(rule, outcome: outcome, listHint: hint) }
            }
        }
        .confirmationDialog("Reset “\(resetting?.label ?? "")”?", isPresented: $resetting.isPresent(),
                            titleVisibility: .visible) {
            Button("Reset Rule", role: .destructive) {
                if let rule = resetting { Task { await model.reset(rule) } }
                resetting = nil
            }
            Button("Cancel", role: .cancel) { resetting = nil }
        } message: {
            Text("ClearList forgets this rule and the choices it learned from. What's already filed stays.")
        }
        .confirmationDialog("Reset All Rules?", isPresented: $confirmResetAll, titleVisibility: .visible) {
            Button("Reset All Rules", role: .destructive) { Task { await model.resetAll() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("ClearList forgets every rule and the choices it learned from. What's already filed stays.")
        }
    }

    @ViewBuilder
    private func ruleRow(_ rule: InboxRule) -> some View {
        let id = rule.id.uuidString.lowercased()
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                Text(InboxRulesText.scope(rule))
                    .appFont(size: 17, weight: .semibold)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 8)
                Text(InboxRulesText.stateLabel(rule.state))
                    .appFont(size: 13, weight: .medium)
                    .foregroundStyle(rule.state == "active" ? Color.secondary : Color.warningText)
                    .accessibilityIdentifier("inbox-rules-state-\(id)")
            }
            Text(InboxRulesText.target(rule))
                .appFont(size: 15)
            Text(rule.explanation)
                .appFont(size: 13)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("inbox-rules-explanation-\(id)")
            HStack {
                ForEach(InboxRulesText.actions(for: rule.state), id: \.self) { action in
                    Button(InboxRulesText.title(action), role: action == .reset ? .destructive : nil) { perform(action, rule) }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("inbox-rules-\(action.rawValue)-\(id)")
                }
            }
            .frame(minHeight: 44)
            .disabled(model.isWorking)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("inbox-rules-row-\(id)")
    }

    private func perform(_ action: InboxRulesText.Action, _ rule: InboxRule) {
        switch action {
        case .use: Task { await model.use(rule) }
        case .edit: editing = rule
        case .pause: Task { await model.pause(rule) }
        case .resume: Task { await model.resume(rule) }
        case .reset: resetting = rule
        }
    }
}

/// Changes what a rule does: file, or only suggest dismissing, and for a link which list it files into.
private struct InboxRuleEditSheet: View {
    let rule: InboxRule
    let save: (_ outcome: String, _ listHint: String?) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var outcome: String
    @State private var listHint: String

    init(rule: InboxRule, save: @escaping (_ outcome: String, _ listHint: String?) -> Void) {
        self.rule = rule
        self.save = save
        _outcome = State(initialValue: rule.outcome)
        _listHint = State(initialValue: rule.listHint ?? "")
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("What to Do", selection: $outcome) {
                        Text("File It").tag("file")
                        Text("Suggest Dismissing").tag("dismiss")
                    }
                    .accessibilityIdentifier("inbox-rules-edit-outcome")
                    if rule.domain == "link" && outcome == "file" {
                        TextField("List Name (Optional)", text: $listHint)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("inbox-rules-edit-list")
                    }
                } header: {
                    StyleSectionTitle(title: InboxRulesText.scope(rule))
                } footer: {
                    Text("A rule you edit becomes your own. It counts from today.").sectionNote()
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Edit Rule")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.accessibilityIdentifier("inbox-rules-edit-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        save(outcome, outcome == "file" ? listHint : nil)
                        dismiss()
                    }
                    .accessibilityIdentifier("inbox-rules-edit-save")
                }
            }
        }
        .presentationDetents([.medium])
    }
}
