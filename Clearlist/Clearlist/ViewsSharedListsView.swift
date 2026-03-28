//
//  ViewsSharedListsView.swift
//  Clearlist
//
//  Manages Supabase-native list sharing — invite collaborators by email,
//  view pending invitations, browse shared lists.
//

import SwiftUI
import SwiftData

// MARK: - Shared Lists View

struct SharedListsView: View {

    @Environment(\.modelContext) private var modelContext
    @StateObject private var shareService = SupabaseShareService.shared
    @EnvironmentObject private var supabase: SupabaseManager

    @State private var showShareSheet = false
    @State private var selectedListId: String?
    @State private var errorMessage: String?
    @State private var showError = false

    @Query(filter: #Predicate<ClearList> { $0.isArchived == false },
           sort: \ClearList.updatedAt, order: .reverse)
    private var myLists: [ClearList]

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 16) {
                if !supabase.isAuthenticated {
                    signInPrompt
                } else {
                    // Pending invitations
                    if !shareService.pendingInvitations.isEmpty {
                        pendingSection
                    }

                    // Active shared lists
                    if !shareService.activeShares.isEmpty {
                        activeSharesSection
                    }

                    // My lists I can share
                    myListsSection
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
        }
        .background(Color.systemGroupedBackground)
        .navigationTitle("Shared Lists")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .task {
            guard supabase.isAuthenticated else { return }
            await shareService.fetchPendingInvitations()
            await shareService.fetchActiveShares()
        }
        .refreshable {
            await shareService.fetchPendingInvitations()
            await shareService.fetchActiveShares()
        }
        .sheet(isPresented: $showShareSheet) {
            if let listId = selectedListId {
                ShareListSheet(listId: listId)
            }
        }
        .alert("Error", isPresented: $showError) {
            Button("OK") {}
        } message: {
            Text(errorMessage ?? "Something went wrong.")
        }
    }

    // MARK: Sign In Prompt

    private var signInPrompt: some View {
        VStack(spacing: 12) {
            Image(systemName: "person.2.circle")
                .font(.system(size: 48))
                .foregroundStyle(.secondary)
            Text("Sign In to Share")
                .font(.headline)
            Text("Sign in with your account to share lists with others across any platform.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(40)
    }

    // MARK: Pending Invitations

    private var pendingSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("Pending Invitations", systemImage: "envelope.badge")
                .font(.headline)
                .padding(.bottom, 4)

            ForEach(shareService.pendingInvitations) { invitation in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(invitation.listName ?? "Shared List")
                            .font(.system(size: 15, weight: .medium))
                        Text("From \(invitation.ownerName ?? "someone")")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Text(invitation.role.capitalized)
                            .font(.system(size: 11))
                            .foregroundStyle(accentColor)
                    }

                    Spacer()

                    Button("Accept") {
                        Task {
                            do {
                                try await shareService.acceptInvitation(id: invitation.id)
                            } catch {
                                errorMessage = error.localizedDescription
                                showError = true
                            }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(accentColor)
                    .controlSize(.small)

                    Button("Decline") {
                        Task {
                            try? await shareService.removeShare(id: invitation.id)
                        }
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
                .padding(12)
                .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))
            }
        }
    }

    // MARK: Active Shares

    private var activeSharesSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("Shared With You", systemImage: "person.2.fill")
                .font(.headline)
                .padding(.bottom, 4)

            ForEach(shareService.activeShares.filter { $0.collaboratorId == supabase.currentUserId }) { share in
                NavigationLink {
                    SharedListDetailView(share: share)
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(share.listName ?? "Shared List")
                                .font(.system(size: 15, weight: .medium))
                            Text(share.role.capitalized + " access")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Image(systemName: "chevron.right")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .padding(12)
                    .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.plain)
            }
        }
    }

    // MARK: My Lists

    private var myListsSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("Share Your Lists", systemImage: "square.and.arrow.up")
                .font(.headline)
                .padding(.bottom, 4)

            ForEach(myLists) { list in
                HStack {
                    Text(list.emoji)
                        .font(.title2)
                    VStack(alignment: .leading) {
                        Text(list.name)
                            .font(.system(size: 15, weight: .medium))
                        Text("\(list.items.count) items")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button {
                        selectedListId = list.id.uuidString
                        showShareSheet = true
                    } label: {
                        Image(systemName: "person.badge.plus")
                            .foregroundStyle(accentColor)
                    }
                }
                .padding(12)
                .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))
            }
        }
    }
}

// MARK: - Share List Sheet

struct ShareListSheet: View {
    let listId: String

    @Environment(\.dismiss) private var dismiss
    @State private var email = ""
    @State private var role = "editor"
    @State private var isLoading = false
    @State private var errorMessage: String?
    @State private var success = false

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        NavigationStack {
            Form {
                Section("Collaborator") {
                    TextField("Email address", text: $email)
                        #if canImport(UIKit)
                        .keyboardType(.emailAddress)
                        #endif
                        .textContentType(.emailAddress)
                        .autocorrectionDisabled()
                }

                Section("Permission") {
                    Picker("Role", selection: $role) {
                        Text("Can Edit").tag("editor")
                        Text("View Only").tag("viewer")
                    }
                    #if canImport(UIKit)
                    .pickerStyle(.navigationLink)
                    #else
                    .pickerStyle(.menu)
                    #endif
                }

                if let error = errorMessage {
                    Section {
                        Text(error)
                            .foregroundStyle(.red)
                            .font(.caption)
                    }
                }

                if success {
                    Section {
                        Label("Invitation sent!", systemImage: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                    }
                }
            }
            .navigationTitle("Share List")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                #if canImport(UIKit)
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Send") { shareList() }
                        .disabled(email.isEmpty || isLoading)
                        .fontWeight(.semibold)
                }
                #else
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Send") { shareList() }
                        .disabled(email.isEmpty || isLoading)
                }
                #endif
            }
        }
    }

    private func shareList() {
        isLoading = true
        errorMessage = nil
        Task {
            do {
                try await SupabaseShareService.shared.shareList(
                    listId: listId,
                    collaboratorEmail: email.trimmingCharacters(in: .whitespaces).lowercased(),
                    role: role
                )
                success = true
                DispatchQueue.main.asyncAfter(deadline: .now() + 1) { dismiss() }
            } catch {
                errorMessage = error.localizedDescription
            }
            isLoading = false
        }
    }
}

// MARK: - Shared List Detail View

struct SharedListDetailView: View {
    let share: SharedListInvitation

    @State private var items: [SharedListItem] = []
    @State private var isLoading = true

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        Group {
            if isLoading {
                ProgressView("Loading...")
            } else if items.isEmpty {
                VStack(spacing: 12) {
                    Image(systemName: "tray")
                        .font(.system(size: 40))
                        .foregroundStyle(.secondary)
                    Text("No items yet")
                        .font(.headline)
                }
            } else {
                List {
                    ForEach(items) { item in
                        HStack {
                            Text(item.emoji)
                            Text(item.name)
                                .strikethrough(item.isChecked)
                                .foregroundStyle(item.isChecked ? .secondary : .primary)
                            if item.quantity > 1 {
                                Text("x\(Int(item.quantity))")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            if share.isEditor {
                                Button {
                                    toggleItem(item)
                                } label: {
                                    Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(item.isChecked ? accentColor : .secondary)
                                }
                                .buttonStyle(.plain)
                            } else {
                                Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(item.isChecked ? accentColor : .secondary)
                            }
                        }
                    }
                }
            }
        }
        .navigationTitle(share.listName ?? "Shared List")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .task { await loadItems() }
        .refreshable { await loadItems() }
    }

    private func loadItems() async {
        isLoading = true
        items = (try? await SupabaseShareService.shared.fetchSharedListItems(listId: share.listId)) ?? []
        isLoading = false
    }

    private func toggleItem(_ item: SharedListItem) {
        Task {
            try? await SupabaseShareService.shared.toggleSharedItem(
                itemId: item.id,
                isChecked: !item.isChecked
            )
            await loadItems()
        }
    }
}
