//
//  ViewsProjectLinkSheet.swift
//  Clearlist
//
//  Add a link to a project: a role, then a list, a trip or one of the person's recipes. On a shared project the recipe
//  goes to the server first and stays private until its author says otherwise. Words are OWNER REVIEW.
//
//  Identifiers: `project-link-role`, `project-link-list-<name>`, `project-link-recipe-<name>`, `project-link-cancel`.
//

import SwiftData
import SwiftUI

struct ProjectLinkSheet: View {
    let project: ClearList

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Query private var lists: [ClearList]
    @Query(sort: \Recipe.name) private var stored: [Recipe]
    private var recipes: [Recipe] { stored.filter(\.isVisibleToCurrentAccount) }

    @State private var role = ProjectRole.shopping
    @State private var errorText: String?
    @State private var isAdding = false
    /// A recipe just linked on a shared project, waiting for its author to say what members may read.
    @State private var asking: (recipe: Recipe, link: UUID)?

    private var store: ProjectLinkStore { SharedListSyncEngine.shared.projectLinks }

    private var candidates: [ClearList] {
        ClearList.inHomeOrder(lists.filter {
            $0.id != project.id && $0.canBeProjectTarget && $0.isVisibleToCurrentAccount && $0.shareRole != "revoked"
                && ListViewSafety.isAvailable($0, in: modelContext)
        })
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            List {
                if let errorText {
                    Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
                }
                Section {
                    Picker("As", selection: $role) {
                        ForEach(ProjectRole.allCases) { Text($0.title).tag($0) }
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("project-link-role")
                } footer: {
                    Text("A link doesn't give anyone access. People who can't open it see only that a private item is linked.").sectionNote()
                }
                .styledRow()
                Section {
                    if candidates.isEmpty {
                        Text("No lists or trips to link.").foregroundStyle(theme.textSecondary).frame(minHeight: 44)
                    }
                    ForEach(candidates, id: \.persistentModelID) { list in
                        row(list.emoji, list.name, list.isItinerary ? "Trip" : "List") {
                            try await store.add(list: list, role: role, to: project)
                        }
                        .accessibilityIdentifier("project-link-list-\(list.name)")
                    }
                } header: {
                    StyleSectionTitle(title: "Lists and trips")
                }
                .styledRow()
                if !recipes.isEmpty {
                    Section {
                        if store.isShared(project) && (store.isUnavailable || store.recipes.isUnavailable) {
                            Text(RecipeWire.message(for: .unavailable)).appFont(size: 13).foregroundStyle(theme.textSecondary)
                        } else {
                            ForEach(recipes, id: \.persistentModelID) { recipe in
                                row("📖", recipe.name, "Recipe") {
                                    if store.isShared(project) {
                                        let link = try await store.link(recipe: recipe, to: project, role: role, serverOnly: true)
                                        asking = (recipe, link)
                                    } else {
                                        try store.add(recipe: recipe.id, role: role, to: project)
                                    }
                                }
                                .accessibilityIdentifier("project-link-recipe-\(recipe.name)")
                            }
                        }
                    } header: {
                        StyleSectionTitle(title: "Recipes")
                    }
                    .styledRow()
                }
            }
            .styledList()
            .modifier(ShareRecipeQuestion(isOn: Binding(get: { asking != nil }, set: { if !$0 { asking = nil; dismiss() } })) { share in
                guard let asking else { return }
                Task {
                    // A failure leaves it private, which the meal or the project can change later.
                    if share != .none { try? await store.recipes.share(share, project: project.id, link: asking.link) }
                    self.asking = nil
                    dismiss()
                }
            })
            .navigationTitle("Add Link")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("project-link-cancel")
                }
            }
        }
        .tint(theme.accent)
        .appStyled()
    }

    private func row(_ emoji: String, _ name: String, _ kind: String, add: @escaping () async throws -> Void) -> some View {
        let theme = Theme.current
        return Button {
            guard !isAdding else { return }
            isAdding = true
            errorText = nil
            Task {
                defer { isAdding = false }
                do {
                    try await add()
                    try? modelContext.save()
                    // The question, when there is one, closes the sheet.
                    if asking == nil { dismiss() }
                } catch { errorText = error.localizedDescription }
            }
        } label: {
            HStack(spacing: 12) {
                Text(emoji).appFont(size: 20).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).appFont(size: 16).foregroundStyle(theme.text).lineLimit(2)
                    Text(kind).appFont(size: 12).foregroundStyle(theme.textSecondary)
                }
                Spacer(minLength: 6)
                Image(systemName: "link.badge.plus").foregroundStyle(theme.accent).accessibilityHidden(true)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(isAdding)
        .accessibilityElement(children: .combine)
    }
}
