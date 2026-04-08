//
//  ViewsSharedListDetailView.swift
//  Clearlist
//
//  Enhanced shared list detail view with real-time sync, presence indicators,
//  per-item comments, collaborative budget, activity feed, and conflict resolution.
//

import SwiftUI
import Combine

// MARK: - Shared List Detail View

struct SharedListDetailView: View {
    let share: SharedListInvitation

    @State private var items: [SharedListItem] = []
    @State private var isLoading = true

    // Presence
    @StateObject private var presence = PresenceService.shared
    @ObservedObject private var realtimeSync = RealtimeSyncService.shared

    // Comments
    @State private var allComments: [String: [ItemComment]] = [:]
    @State private var commentingItemId: String?
    @State private var commentText = ""

    // Activity
    @State private var showActivityFeed = false
    @State private var activities: [PersistedActivity] = []

    // Budget
    @State private var memberSpending: [MemberSpending] = []
    @State private var showBudgetSheet = false
    @State private var mySpendingInput = ""

    // Split shopping
    @State private var showSplitShopping = false
    @State private var collaborators: [CollaboratorProfile] = []

    // Add item
    @State private var showAddItem = false
    @State private var newItemName = ""
    @State private var newItemEmoji = "📦"

    // Conflict
    @State private var conflictToast: String?

    // Manage collaborators
    @State private var showManageSheet = false

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        Group {
            if isLoading {
                ProgressView("Loading...")
            } else {
                mainContent
            }
        }
        .navigationTitle(share.listName ?? "Shared List")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar { toolbarContent }
        .task {
            await loadAll()
            await presence.joinList(share.listId, displayName: nil)
            await connectRealtime()
        }
        .onDisappear {
            Task { await presence.leaveList(share.listId) }
        }
        .refreshable { await loadAll() }
        .onChange(of: realtimeSync.lastItemChange?.id) { _, _ in
            guard let change = realtimeSync.lastItemChange, change.listId == share.listId else { return }
            Task { await loadItems() }
        }
        .sheet(isPresented: $showActivityFeed) {
            SharedActivityFeedView(activities: activities, listId: share.listId)
        }
        .sheet(isPresented: $showSplitShopping) {
            SharedSplitShoppingSheet(
                items: items,
                collaborators: collaborators,
                currentUserName: "You"
            )
        }
        .sheet(isPresented: $showManageSheet) {
            ManageCollaboratorsSheet(share: share, collaborators: collaborators)
        }
        .overlay(alignment: .bottom) {
            if let toast = conflictToast {
                conflictToastView(toast)
            }
        }
    }

    // MARK: - Main Content

    private var mainContent: some View {
        VStack(spacing: 0) {
            // Presence bar
            if let users = presence.activeUsers[share.listId], !users.isEmpty {
                presenceBar(users)
            }

            // Budget bar (if any spending tracked)
            if !memberSpending.isEmpty {
                budgetBar
            }

            // Items list
            List {
                // Unchecked items
                let unchecked = items.filter { !$0.isChecked }
                if !unchecked.isEmpty {
                    Section("To Buy (\(unchecked.count))") {
                        ForEach(unchecked) { item in
                            sharedItemRow(item)
                        }
                    }
                }

                // Checked items
                let checked = items.filter { $0.isChecked }
                if !checked.isEmpty {
                    Section("Done (\(checked.count))") {
                        ForEach(checked) { item in
                            sharedItemRow(item)
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)

            // Add item bar (editors only)
            if share.isEditor {
                addItemBar
            }
        }
    }

    // MARK: - Presence Bar

    private func presenceBar(_ users: [ListPresence]) -> some View {
        HStack(spacing: 8) {
            ForEach(users) { user in
                HStack(spacing: 4) {
                    Circle()
                        .fill(user.isShopping ? Color.green : accentColor)
                        .frame(width: 8, height: 8)
                    Text(user.displayName ?? "User")
                        .font(.system(size: 12, weight: .medium))
                }
            }
            Spacer()
            Text(users.contains(where: \.isShopping) ? "Shopping now" : "Viewing")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(accentColor.opacity(0.07))
    }

    // MARK: - Budget Bar

    private var budgetBar: some View {
        Button {
            showBudgetSheet = true
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "sterlingsign.circle.fill")
                    .foregroundStyle(accentColor)

                let total = memberSpending.reduce(0) { $0 + $1.amount }
                VStack(alignment: .leading, spacing: 1) {
                    Text("Team Spending: \(formatCurrency(total))")
                        .font(.system(size: 13, weight: .medium))
                    HStack(spacing: 8) {
                        ForEach(memberSpending) { s in
                            Text("\(s.displayName ?? "?"): \(formatCurrency(s.amount))")
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                        }
                    }
                }

                Spacer()
                Image(systemName: "chevron.right")
                    .font(.system(size: 11))
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Color.secondarySystemBackground)
        }
        .buttonStyle(.plain)
        .alert("Update Your Spending", isPresented: $showBudgetSheet) {
            TextField("Amount", text: $mySpendingInput)
            Button("Save") {
                if let amount = Double(mySpendingInput) {
                    Task {
                        await CollaborativeBudgetService.shared.updateSpending(
                            listId: share.listId, amount: amount, displayName: nil
                        )
                        memberSpending = await CollaborativeBudgetService.shared.fetchSpending(for: share.listId)
                    }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Enter your total spending for this list.")
        }
    }

    // MARK: - Item Row

    private func sharedItemRow(_ item: SharedListItem) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(item.emoji)
                    .font(.title3)
                VStack(alignment: .leading, spacing: 1) {
                    Text(item.name)
                        .font(.system(size: 15))
                        .strikethrough(item.isChecked)
                        .foregroundStyle(item.isChecked ? .secondary : .primary)
                    if item.quantity > 1 {
                        Text("x\(Int(item.quantity))")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer()

                // Comment indicator
                if let comments = allComments[item.id], !comments.isEmpty {
                    Button {
                        commentingItemId = item.id
                    } label: {
                        HStack(spacing: 2) {
                            Image(systemName: "bubble.left.fill")
                                .font(.system(size: 11))
                            Text("\(comments.count)")
                                .font(.system(size: 11))
                        }
                        .foregroundStyle(accentColor)
                    }
                    .buttonStyle(.plain)
                }

                // Check/uncheck (editors)
                if share.isEditor {
                    Button {
                        toggleItem(item)
                    } label: {
                        Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                            .font(.title3)
                            .foregroundStyle(item.isChecked ? accentColor : .secondary)
                    }
                    .buttonStyle(.plain)
                } else {
                    Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                        .font(.title3)
                        .foregroundStyle(item.isChecked ? accentColor : .secondary)
                }
            }

            // Expanded comment section
            if commentingItemId == item.id {
                commentSection(for: item)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            withAnimation(.easeInOut(duration: 0.2)) {
                commentingItemId = commentingItemId == item.id ? nil : item.id
            }
        }
    }

    // MARK: - Comment Section

    private func commentSection(for item: SharedListItem) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            // Existing comments
            if let comments = allComments[item.id] {
                ForEach(comments) { comment in
                    HStack(alignment: .top, spacing: 6) {
                        Text(comment.displayName?.prefix(1).uppercased() ?? "?")
                            .font(.system(size: 10, weight: .bold))
                            .foregroundStyle(.white)
                            .frame(width: 18, height: 18)
                            .background(accentColor, in: Circle())
                        VStack(alignment: .leading, spacing: 1) {
                            Text(comment.displayName ?? "User")
                                .font(.system(size: 11, weight: .semibold))
                            Text(comment.comment)
                                .font(.system(size: 13))
                        }
                        Spacer()
                        Text(comment.createdAt.relativeFormatted)
                            .font(.system(size: 10))
                            .foregroundStyle(.tertiary)
                    }
                }
            }

            // Add comment (editors)
            if share.isEditor {
                HStack(spacing: 6) {
                    TextField("Add a note...", text: $commentText)
                        .font(.system(size: 13))
                        .padding(8)
                        .background(Color.systemFill, in: RoundedRectangle(cornerRadius: 8))
                    Button {
                        addComment(to: item)
                    } label: {
                        Image(systemName: "arrow.up.circle.fill")
                            .font(.title3)
                            .foregroundStyle(commentText.isEmpty ? .secondary : accentColor)
                    }
                    .buttonStyle(.plain)
                    .disabled(commentText.isEmpty)
                }
            }
        }
        .padding(.leading, 36)
        .padding(.top, 4)
    }

    // MARK: - Add Item Bar

    private var addItemBar: some View {
        HStack(spacing: 10) {
            TextField("Add item...", text: $newItemName)
                .font(.system(size: 15))
                .padding(10)
                .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))
                .onSubmit { addItem() }

            Button {
                addItem()
            } label: {
                Image(systemName: "plus.circle.fill")
                    .font(.title2)
                    .foregroundStyle(newItemName.isEmpty ? .secondary : accentColor)
            }
            .buttonStyle(.plain)
            .disabled(newItemName.isEmpty)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(Color.systemBackground)
    }

    // MARK: - Toolbar

    @ToolbarContentBuilder
    private var toolbarContent: some ToolbarContent {
        ToolbarItem(placement: .confirmationAction) {
            Menu {
                Button {
                    showActivityFeed = true
                } label: {
                    Label("Activity", systemImage: "clock.arrow.circlepath")
                }

                if share.isEditor {
                    Button {
                        showSplitShopping = true
                    } label: {
                        Label("Split Shopping", systemImage: "person.2.fill")
                    }
                }

                Button {
                    showManageSheet = true
                } label: {
                    Label("Collaborators", systemImage: "person.badge.plus")
                }

                Button {
                    Task {
                        await presence.startShopping(listId: share.listId)
                    }
                } label: {
                    Label("Start Shopping", systemImage: "cart.fill")
                }
            } label: {
                Image(systemName: "ellipsis.circle")
            }
        }
    }

    // MARK: - Conflict Toast

    private func conflictToastView(_ message: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(.orange)
            Text(message)
                .font(.system(size: 13))
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.ultraThinMaterial, in: Capsule())
        .shadow(color: .black.opacity(0.1), radius: 8, y: 4)
        .padding(.bottom, 16)
        .transition(.move(edge: .bottom).combined(with: .opacity))
        .onAppear {
            DispatchQueue.main.asyncAfter(deadline: .now() + 3) {
                withAnimation { conflictToast = nil }
            }
        }
    }

    // MARK: - Actions

    private func toggleItem(_ item: SharedListItem) {
        let version = item.version ?? 1
        Task {
            let success = try? await SupabaseShareService.shared.toggleSharedItemWithVersion(
                itemId: item.id,
                isChecked: !item.isChecked,
                currentVersion: version,
                listId: share.listId,
                itemName: item.name
            )

            if success == false {
                // Conflict detected — refresh and show toast
                withAnimation { conflictToast = "Someone else just edited \(item.name)" }
                await loadItems()
            } else {
                // Optimistic update
                if let idx = items.firstIndex(where: { $0.id == item.id }) {
                    await loadItems()
                    _ = idx  // suppress unused warning
                }

                // Notify collaborators
                let collabIds = collaborators.map(\.id)
                await CollabNotificationService.shared.notifyItemChecked(
                    collaboratorIds: collabIds,
                    listId: share.listId,
                    listName: share.listName ?? "Shared List",
                    itemName: "\(item.emoji) \(item.name)",
                    senderName: "You"
                )
            }
        }
    }

    private func addItem() {
        let name = newItemName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return }
        newItemName = ""

        Task {
            try? await SupabaseShareService.shared.addItemToSharedList(
                listId: share.listId,
                name: name,
                emoji: EmojiMatchingService.bestEmoji(for: name),
                category: EmojiMatchingService.bestCategory(for: name).rawValue
            )
            await loadItems()

            let collabIds = collaborators.map(\.id)
            await CollabNotificationService.shared.notifyItemAdded(
                collaboratorIds: collabIds,
                listId: share.listId,
                listName: share.listName ?? "Shared List",
                itemName: name,
                senderName: "You"
            )
        }
    }

    private func addComment(to item: SharedListItem) {
        let text = commentText.trimmingCharacters(in: .whitespaces)
        guard !text.isEmpty else { return }
        commentText = ""

        Task {
            try? await ItemCommentService.shared.addComment(
                listId: share.listId,
                itemId: item.id,
                comment: text,
                displayName: nil
            )
            await ActivityPersistenceService.shared.recordComment(
                listId: share.listId,
                itemName: item.name,
                comment: text
            )
            allComments = await ItemCommentService.shared.fetchAllComments(for: share.listId)
        }
    }

    // MARK: - Loading

    private func loadAll() async {
        async let itemsResult: () = loadItems()
        async let commentsResult: () = loadComments()
        async let activityResult: () = loadActivity()
        async let spendingResult: () = loadSpending()
        async let collabResult: () = loadCollaborators()
        _ = await (itemsResult, commentsResult, activityResult, spendingResult, collabResult)
    }

    private func loadItems() async {
        items = (try? await SupabaseShareService.shared.fetchSharedListItems(listId: share.listId)) ?? []
        isLoading = false
    }

    private func loadComments() async {
        allComments = await ItemCommentService.shared.fetchAllComments(for: share.listId)
    }

    private func loadActivity() async {
        activities = await ActivityPersistenceService.shared.fetchActivity(for: share.listId)
    }

    private func loadSpending() async {
        memberSpending = await CollaborativeBudgetService.shared.fetchSpending(for: share.listId)
    }

    private func loadCollaborators() async {
        collaborators = await SupabaseShareService.shared.fetchCollaborators(for: share.listId)
    }

    private func connectRealtime() async {
        await RealtimeSyncService.shared.connect()
        RealtimeSyncService.shared.subscribeToList(share.listId)
    }

    private func formatCurrency(_ amount: Double) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = "GBP"
        return formatter.string(from: NSNumber(value: amount)) ?? "£\(String(format: "%.2f", amount))"
    }
}

// MARK: - Activity Feed View

struct SharedActivityFeedView: View {
    let activities: [PersistedActivity]
    let listId: String

    @Environment(\.dismiss) private var dismiss
    @State private var liveActivities: [PersistedActivity] = []

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        NavigationStack {
            Group {
                if liveActivities.isEmpty {
                    VStack(spacing: 12) {
                        Image(systemName: "clock.arrow.circlepath")
                            .font(.system(size: 44))
                            .foregroundStyle(.tertiary)
                        Text("No activity yet")
                            .font(.headline)
                        Text("Activity from collaborators will appear here")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    List(liveActivities) { activity in
                        HStack(alignment: .top, spacing: 10) {
                            // Avatar
                            Circle()
                                .fill(accentColor.opacity(0.6))
                                .frame(width: 28, height: 28)
                                .overlay(
                                    Text(activity.userId.prefix(1).uppercased())
                                        .font(.system(size: 11, weight: .bold))
                                        .foregroundStyle(.white)
                                )

                            VStack(alignment: .leading, spacing: 2) {
                                Text(activity.actionDescription)
                                    .font(.system(size: 14))
                                Text(activity.createdAt.relativeFormatted)
                                    .font(.system(size: 12))
                                    .foregroundStyle(.tertiary)
                            }
                        }
                        .listRowBackground(Color.clear)
                    }
                    .listStyle(.plain)
                }
            }
            .navigationTitle("Activity")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .task {
            liveActivities = activities.isEmpty
                ? await ActivityPersistenceService.shared.fetchActivity(for: listId)
                : activities
        }
    }
}

// MARK: - Manage Collaborators Sheet

struct ManageCollaboratorsSheet: View {
    let share: SharedListInvitation
    let collaborators: [CollaboratorProfile]

    @Environment(\.dismiss) private var dismiss
    @State private var sentInvitations: [SharedListInvitation] = []
    @State private var showError = false
    @State private var errorMessage = ""

    private let accentColor = Color(hex: "#2DD4BF")
    private var isOwner: Bool {
        share.ownerId == SupabaseManager.shared.currentUserId
    }

    var body: some View {
        NavigationStack {
            List {
                // Active collaborators
                if !collaborators.isEmpty {
                    Section("Active") {
                        ForEach(collaborators) { collab in
                            HStack {
                                Circle()
                                    .fill(accentColor)
                                    .frame(width: 32, height: 32)
                                    .overlay(
                                        Text(collab.nameOrEmail.prefix(1).uppercased())
                                            .font(.system(size: 13, weight: .bold))
                                            .foregroundStyle(.white)
                                    )
                                VStack(alignment: .leading) {
                                    Text(collab.nameOrEmail)
                                        .font(.system(size: 15, weight: .medium))
                                    if let email = collab.email {
                                        Text(email)
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                }
                                Spacer()
                                if isOwner {
                                    Menu {
                                        Button("Change to Viewer") {
                                            updateRole(collabId: collab.id, to: "viewer")
                                        }
                                        Button("Change to Editor") {
                                            updateRole(collabId: collab.id, to: "editor")
                                        }
                                        Button("Revoke Access", role: .destructive) {
                                            revokeAccess(collabId: collab.id)
                                        }
                                    } label: {
                                        Image(systemName: "ellipsis")
                                            .foregroundStyle(.secondary)
                                    }
                                }
                            }
                        }
                    }
                }

                // Pending invitations (owner only)
                if isOwner && !sentInvitations.isEmpty {
                    Section("Pending") {
                        ForEach(sentInvitations) { invite in
                            HStack {
                                Image(systemName: "envelope")
                                    .foregroundStyle(.secondary)
                                Text(invite.collaboratorId.prefix(8) + "...")
                                    .font(.system(size: 14))
                                Spacer()
                                Button("Resend") {
                                    resend(invite)
                                }
                                .font(.caption)
                                .foregroundStyle(accentColor)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Collaborators")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .task {
                if isOwner {
                    sentInvitations = await SupabaseShareService.shared.fetchSentInvitations()
                }
            }
            .alert("Error", isPresented: $showError) {
                Button("OK") {}
            } message: {
                Text(errorMessage)
            }
        }
        .presentationDetents([.medium])
    }

    private func updateRole(collabId: String, to role: String) {
        // Find the share ID for this collaborator
        Task {
            let shares = SupabaseShareService.shared.activeShares
            guard let shareRecord = shares.first(where: { $0.collaboratorId == collabId && $0.listId == share.listId }) else { return }
            do {
                try await SupabaseShareService.shared.updateRole(id: shareRecord.id, newRole: role)
            } catch {
                errorMessage = error.localizedDescription
                showError = true
            }
        }
    }

    private func revokeAccess(collabId: String) {
        Task {
            let shares = SupabaseShareService.shared.activeShares
            guard let shareRecord = shares.first(where: { $0.collaboratorId == collabId && $0.listId == share.listId }) else { return }
            do {
                try await SupabaseShareService.shared.revokeAccess(id: shareRecord.id)
            } catch {
                errorMessage = error.localizedDescription
                showError = true
            }
        }
    }

    private func resend(_ invite: SharedListInvitation) {
        Task {
            do {
                try await SupabaseShareService.shared.resendInvitation(id: invite.id)
                sentInvitations = await SupabaseShareService.shared.fetchSentInvitations()
            } catch {
                errorMessage = error.localizedDescription
                showError = true
            }
        }
    }
}
