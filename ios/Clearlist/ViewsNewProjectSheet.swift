//
//  ViewsNewProjectSheet.swift
//  Clearlist
//
//  New project and Edit project (ClearList V2 A5, BRIEF §2.4): name, type, date and budget. A project made inside a group
//  moves into it as any list does. Words are OWNER REVIEW.
//
//  Identifiers: `project-name`, `project-type`, `project-has-date`, `project-date`, `project-budget`, `project-currency`,
//  `project-save`, `project-cancel`.
//

import SwiftData
import SwiftUI

struct ProjectSheet: View {
    /// The project being edited; nil makes one.
    var project: ClearList? = nil
    /// The group a new project goes into.
    var group: ClearList? = nil
    /// The new project, and why it couldn't go into the group, if it couldn't.
    var onCreate: (ClearList, String?) -> Void = { _, _ in }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss

    @State private var name = ""
    @State private var type = ProjectType.general
    @State private var hasDate = false
    @State private var date = Date()
    @State private var budgetText = ""
    @State private var currency = CurrencyFormat.currencyCode
    @State private var isSaving = false
    @State private var hasLoaded = false

    private var trimmedName: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var typedBudget: String { budgetText.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var budgetMinor: Int64? { ProjectEdits.budgetMinor(typedBudget, currency: currency) }
    private var budgetIsValid: Bool { typedBudget.isEmpty || budgetMinor != nil }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            List {
                Section {
                    TextField("Project name", text: $name)
                        .appFont(size: 17)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("project-name")
                    Picker("Type", selection: $type) {
                        ForEach(ProjectType.allCases) { Text($0.title).tag($0) }
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("project-type")
                } footer: {
                    Group {
                        if let notice { Text(notice) }
                    }
                    .sectionNote()
                }
                .styledRow()
                Section {
                    Toggle("Set a date", isOn: $hasDate)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("project-has-date")
                    if hasDate {
                        DatePicker("Date", selection: $date)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("project-date")
                    }
                }
                .styledRow()
                Section {
                    TextField("Budget (optional)", text: $budgetText)
                        #if canImport(UIKit)
                        .keyboardType(.decimalPad)
                        #endif
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("project-budget")
                    NavigationLink {
                        Pushed { CurrencyPickerView(selection: $currency) }
                    } label: {
                        LabeledContent("Currency", value: currency)
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("project-currency")
                } footer: {
                    Group {
                        if !budgetIsValid { Text("Enter an amount above zero.").foregroundStyle(Color.warningText) }
                    }
                    .sectionNote()
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle(project == nil ? "New Project" : "Edit Project")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("project-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton(project == nil ? "Create" : "Save", systemImage: "checkmark") { save() }
                        .disabled(trimmedName.isEmpty || !budgetIsValid || isSaving)
                        .accessibilityIdentifier("project-save")
                }
            }
        }
        .tint(theme.accent)
        .appStyled()
        .onAppear(perform: load)
    }

    private var notice: String? {
        guard project == nil, let group else { return nil }
        return GroupTree.moveInNotice(groupName: group.name, isShared: group.isSharedRemotely, ownerName: nil, mineToGive: false)
    }

    private func load() {
        guard !hasLoaded else { return }
        hasLoaded = true
        guard let project else { return }
        name = project.name
        type = project.projectKind
        hasDate = project.eventDate != nil
        date = project.eventDate ?? Date()
        if let budget = project.projectBudget {
            currency = budget.currency
            budgetText = ProjectEdits.budgetText(budget)
        }
    }

    private func save() {
        let budget = budgetMinor.map { ProjectBudget(minor: $0, currency: currency) }
        if let project {
            let old = project.name
            project.name = trimmedName
            ListAboutReader.shared.renamed(project, from: old)
            // A type this build doesn't know reads as General: it is kept unless another is picked.
            if project.projectKind != type { project.projectType = type.rawValue }
            let newDate = hasDate ? date : nil
            if project.eventDate != newDate { project.eventDate = newDate }
            project.projectBudget = budget
            project.markAsUpdated()
            try? modelContext.save()
            dismiss()
            return
        }
        isSaving = true
        let made = ProjectEdits.create(name: trimmedName, type: type, date: hasDate ? date : nil, budget: budget, in: modelContext)
        try? modelContext.save()
        Task {
            var problem: String?
            if let group {
                do { try await SharedListSyncEngine.shared.moveList(made, into: group) } catch {
                    problem = "\(made.name) is saved outside the folder. \(error.localizedDescription)"
                }
                try? modelContext.save()
            }
            onCreate(made, problem)
            dismiss()
        }
    }
}
