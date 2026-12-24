//
//  ViewsShareListSheet.swift
//  Clearlist
//
//  Share & manage a cooperative (Supabase-backed) list.
//
//  STATES
//  ──────
//  1. Not signed in   → explainer + Sign in with Apple (AuthView in a sheet)
//  2. Not shared yet  → role picker + "Share This List" (pushes list + items,
//                       mints the first invite link)
//  3. Shared          → invite links (share/copy/revoke), members (role
//                       management, remove), live presence dots, recent
//                       activity, and Stop Sharing / Leave List.
//
//  A trip's root opens the same sheet, which then says "Trip" and counts its
//  plans in every stop.
//
//  Invite links are https://clearl1st.mwbm.io/join?token=… The share button
//  sends that text through the system share sheet. Tokens are single-use,
//  expire after 7 days, and stop working when revoked.
//

import SwiftUI
import SwiftData
import Combine

struct ShareListSheet: View {
    let list: ClearList
    /// A trip's plans in all its stops, which its first share uploads (the trip's screen counts them).
    var planCount = 0
    var onLeave: () -> Void = {}

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext
    @ObservedObject private var supabase = SupabaseManager.shared
    @ObservedObject private var engine   = SharedListSyncEngine.shared

    // ── State ──────────────────────────────────────────────────────────────
    @State private var invites: [ShareInvite] = []
    @State private var newInviteRole = "editor"
    @State private var isWorking = false
    @State private var errorMessage: String?
    /// The failure alert's title: what didn't happen ("Couldn't <Verb> <Thing>").
    @State private var errorTitle: LocalizedStringKey = "Couldn't Share List"
    /// Members / invite links couldn't be fetched; offer a retry instead of a spinner.
    @State private var loadFailed = false
    /// Balances this sheet's own `subscribe` when it goes away.
    @State private var subscribedListID: UUID?
    @State private var showAuthSheet = false
    @State private var showStopSharingConfirm = false
    @State private var showLeaveConfirm = false
    /// The last person leaving deletes the list or trip.
    @State private var showDeleteConfirm = false
    /// The member the owner is about to hand the list to (Transfer Ownership…).
    @State private var transferTarget: ListShareMember?
    @State private var memberPendingRemoval: ListShareMember?
    @State private var shareAfterNamePrompt: NameGatedAction?
    /// A trip admin change waiting for its confirmation (AI trips I3).
    @State private var adminChange: AdminChange?
    @State private var showRevokeConfirm = false
    /// A leave or hand-over the server sent to the group (`in_group`): its words, and the group's own sheet to open.
    @State private var inGroupMessage: String?
    @State private var groupSheet: ClearList?
    /// "Code for a Watch": the code on show (held in memory only), the invite being asked about, and whether the
    /// server said its join codes are off (the button then goes, with no message).
    @State private var watchCode: JoinCode?
    @State private var watchCodeInvite: String?
    @State private var joinCodesOff = false

    private struct AdminChange: Identifiable {
        let member: ListShareMember
        let action: TripAIAdminRules.Action
        var id: String { member.userId + "\(action)" }
    }

    private var accentColor: Color { Theme.current.listBaseColor(list.accentColorHex) }
    private var isOwner: Bool { list.shareRole == "owner" || !list.isSharedRemotely }
    /// A trip shares as a whole: the sheet calls it a trip and counts its plans.
    private var isTrip: Bool { list.isItinerary }
    private var sheetTitle: LocalizedStringKey {
        if isTrip { return list.isSharedRemotely ? "Shared Trip" : "Share Trip" }
        return list.isSharedRemotely ? "Shared List" : "Share List"
    }
    /// Signed in, or (UI tests) a seeded sheet's stand-in account is (`SharedListSyncEngine.seedInvitesForUITests`).
    private var isSignedIn: Bool { supabase.isAuthenticated || seededAccount != nil }
    private var myUserID: String? { seededAccount ?? supabase.currentUserId }
    private var seededAccount: String? {
        #if DEBUG
        engine.uiTestAccount(of: list.id)
        #else
        nil
        #endif
    }
    private var members: [ListShareMember] { engine.membersByList[list.id] ?? [] }
    private var onlineIDs: Set<String> { engine.onlineUserIDs[list.id] ?? [] }
    private var recentActivity: [ActivityEntry] { Array((engine.activityByList[list.id] ?? []).prefix(3)) }
    // Trip admins (AI trips I3): only a shared trip's sheet, and only while the server has the feature (or an admin exists).
    private var ai: TripAIStore { .shared }
    private var aiState: TripAIState? { isTrip && list.isSharedRemotely ? ai.state(for: list.id) : nil }
    private var showsAdmins: Bool { TripAIAdminRules.shows(isAvailable: ai.isAvailable, state: aiState) }
    // Membership authority (leaving, transfer, delegated admins' member controls): only once the server has it.
    private var membershipPresent: Bool { engine.membershipAvailable == true }
    private var membersState: MembersState? { membershipPresent ? engine.membersStateByList[list.id] : nil }
    /// The owner's Leave: shown only with the feature; disabled while nobody else could take over.
    private var leaveMode: MembershipRules.Leave {
        MembershipRules.leave(state: membersState, available: membershipPresent, isOwner: isOwner)
    }

    var body: some View {
        Group {
            if ListViewSafety.isAvailable(list, in: modelContext) {
                sharingContent
            } else {
                Color.clear.onAppear { dismiss(); onLeave() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(list, in: modelContext) { dismiss(); onLeave() }
        }
    }

    private var sharingContent: some View {
        NavigationStack {
            Group {
                if !isSignedIn {
                    signInPrompt
                } else if !list.isSharedRemotely {
                    notSharedYet
                } else {
                    sharedManagement
                }
            }
            .navigationTitle(sheetTitle)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }
                }
            }
        }
        .stage { $0
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .sheet(isPresented: $showAuthSheet) {
                AuthView(returnToListID: list.id)
            }
            .displayNamePrompt(before: $shareAfterNamePrompt)
            .alert("Do It on the Folder", isPresented: .init(get: { inGroupMessage != nil }, set: { if !$0 { inGroupMessage = nil } })) {
                if let group = groupOfList { Button("Open \(group.name)") { groupSheet = group } }
                Button("OK", role: .cancel) {}
            } message: {
                Text(inGroupMessage ?? "")
            }
            .sheet(item: $groupSheet) { group in ShareListSheet(list: group, onLeave: { dismiss(); onLeave() }) }
        }
        .stage { $0
            .sheet(item: $watchCode) { code in JoinCodeSheet(code: code) }
            .alert(errorTitle, isPresented: .init(
                get: { errorMessage != nil },
                set: { if !$0 { errorMessage = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(errorMessage ?? "")
            }
            .task {
                guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                guard list.isSharedRemotely, isSignedIn else { return }
                if isTrip { await ai.open(trip: list.id) }
                await engine.probeMembershipIfNeeded()
                if subscribedListID == nil {
                    subscribedListID = list.id
                    engine.subscribe(to: list)
                }
                await loadSharedState()
            }
            .onDisappear {
                if let id = subscribedListID { engine.unsubscribe(from: id) }
                subscribedListID = nil
            }
            .onChange(of: supabase.isAuthenticated) { _, signedIn in
                if signedIn { showAuthSheet = false }
            }
        }
    }

    private func loadSharedState() async {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
        let listID = list.id
        loadFailed = false
        do {
            try await engine.refreshMembers(listID: listID)
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            await engine.refreshActivity(listID: listID)
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            if isOwner {
                let refreshed = try await engine.refreshInvites(for: list)
                guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                invites = ShareInviteList.unique(refreshed)
            }
        } catch {
            loadFailed = true
        }
    }

    // MARK: - 1. Sign-in gate

    private var signInPrompt: some View {
        VStack(spacing: 18) {
            Spacer()
            Image(systemName: "person.2.circle")
                .appFont(size: 56)
                .foregroundStyle(accentColor)
                .accessibilityHidden(true)
            Text("Sign In to Share Lists")
                .appFont(size: 20, weight: .bold, design: .rounded)
            Text("Shared lists sync live between everyone on them — adds, edits, and check-offs appear instantly.")
                .appFont(size: 15)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 32)
            Button {
                showAuthSheet = true
            } label: {
                Text("Sign In")
                    .accentButton(color: AppTheme.brand)
            }
            .buttonStyle(.tactile)
            .padding(.horizontal, 32)
            Spacer()
            Spacer()
        }
    }

    // MARK: - 2. First share

    private var notSharedYet: some View {
        List {
            Group {
                Section {
                    VStack(alignment: .leading, spacing: 12) {
                        Label("Everyone sees changes live", systemImage: "bolt.fill")
                        Label(isTrip ? "See who added each plan" : "See who checked off each item", systemImage: "checkmark.circle")
                        Label("Single-use invite links, 7-day expiry", systemImage: "link")
                    }
                    .appFont(size: 15)
                    .padding(.vertical, 4)
                } header: {
                    Text("How Sharing Works")
                }

                Section {
                    Picker("New members can", selection: $newInviteRole) {
                        Text(isTrip ? "Add & edit plans" : "Add & check items").tag("editor")
                        Text("View only").tag("viewer")
                    }
                    .pickerStyle(.menu)

                    Button {
                        shareAfterNamePrompt = NameGatedAction(run: shareNow)
                    } label: {
                        HStack {
                            Spacer()
                            if isWorking {
                                ProgressView()
                            } else {
                                Label(isTrip ? "Share This Trip" : "Share This List", systemImage: "person.badge.plus")
                                    .appFont(size: 16, weight: .semibold)
                            }
                            Spacer()
                        }
                    }
                    .disabled(isWorking)
                } footer: {
                    if isTrip {
                        Text("\(list.name) and its ^[\(planCount) plan](inflect: true) will be uploaded to your ClearList account so invited members can sync it.")
                    } else {
                        Text("\(list.name) and its ^[\(list.items.count) item](inflect: true) will be uploaded to your ClearList account so invited members can sync it.")
                    }
                }
            }
            .styledRow()
        }
        .styledList()
    }

    /// Shows the failure alert, titled with what didn't happen and worded with why.
    private func fail(_ title: LocalizedStringKey, _ message: String) {
        errorTitle = title
        errorMessage = message
    }

    private func fail(_ title: LocalizedStringKey, _ error: Error) {
        fail(title, ErrorText.message(for: error))
    }

    private func shareNow() {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
        let listID = list.id
        isWorking = true
        Task {
            defer { isWorking = false }
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            do {
                let invite = try await engine.shareList(list, inviteRole: newInviteRole)
                guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                invites = [invite]
                send(invite)
                do { try await engine.refreshMembers(listID: listID) } catch { loadFailed = true }
            } catch {
                fail(isTrip ? "Couldn't Share Trip" : "Couldn't Share List", error)
            }
        }
    }

    // MARK: - 3. Shared management

    private var sharedManagement: some View {
        List {
            Group {
                if loadFailed {
                    loadErrorSection
                }
                if isOwner {
                    inviteSection
                }
                membersSection
                throughGroupSection
                if showsAdmins, TripAIAdminRules.showsPrivacyRow(isAvailable: ai.isAvailable, state: aiState) {
                    privacySection
                }
                if !recentActivity.isEmpty {
                    activitySection
                }
                dangerSection
            }
            .styledRow()
        }
        .styledList()
    }

    private var loadErrorSection: some View {
        Section {
            Label("Couldn't load sharing details. Check your connection.", systemImage: "exclamationmark.triangle")
                .appFont(size: 14)
                .foregroundStyle(.secondary)
            Button("Try Again") {
                Task { await loadSharedState() }
            }
        }
    }

    // ── Invite links ───────────────────────────────────────────────────────

    private var inviteSection: some View {
        Section {
            ForEach(invites) { invite in
                inviteRow(invite)
            }

            Menu {
                Button { createInvite(role: "editor") } label: {
                    Label(isTrip ? "Can add & edit plans" : "Can add & check items", systemImage: "pencil")
                }
                Button { createInvite(role: "viewer") } label: {
                    Label("View only", systemImage: "eye")
                }
            } label: {
                Label("New Invite Link", systemImage: "plus.circle.fill")
                    .appFont(size: 15, weight: .medium)
            }
            .disabled(isWorking)
        } header: {
            Text("Invite Links")
        } footer: {
            if isTrip {
                Text("Each link can be used once, expires after 7 days, and stops working if you revoke it. The other person opens it and joins this trip.")
            } else {
                Text("Each link can be used once, expires after 7 days, and stops working if you revoke it. The other person opens it and joins this list.")
            }
        }
    }

    private func inviteRow(_ invite: ShareInvite) -> some View {
        let kind = invite.role == "viewer" ? "View-only" : "Editor"
        let detail = invite.joinURLString == nil
            ? "Created on another device · revoke and make a new one here"
            : expiryLabel(for: invite)
        return HStack(spacing: 10) {
            Image(systemName: "link")
                .appFont(size: 14, weight: .semibold)
                .foregroundStyle(accentColor)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text("\(kind) link")
                    .appFont(size: 15, weight: .medium)
                Text(detail)
                    .appFont(size: 12)
                    .foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(kind) invite link")
            .accessibilityValue(detail)
            Spacer()
            if showsWatchCode(for: invite) {
                Button {
                    makeWatchCode(for: invite)
                } label: {
                    Image(systemName: "applewatch")
                        .font(.app(size: 15, weight: .semibold))
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(.borderless)
                .disabled(watchCodeInvite != nil)
                // OWNER REVIEW: the name.
                .accessibilityLabel("Code for a Watch")
            }
            if invite.joinURLString != nil {
                Button {
                    send(invite)
                } label: {
                    Image(systemName: "square.and.arrow.up")
                        .font(.app(size: 15, weight: .semibold))
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Send \(kind.lowercased()) invite link")
            }
        }
        .contextMenu {
            if let link = invite.joinURLString(groupLists: groupListCount) {
                Button {
                    OutgoingShare.copy(link)
                } label: {
                    Label("Copy Link", systemImage: "doc.on.doc")
                }
            }
        }
        .swipeActions(edge: .trailing) {
            Button(role: .destructive) {
                Task {
                    guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                    do {
                        try await engine.revokeInvite(invite)
                        invites.removeAll { $0.id == invite.id }
                    } catch {
                        fail("Couldn't Revoke Link", "The link may still work. \(ErrorText.message(for: error))")
                    }
                }
            } label: {
                Label("Revoke", systemImage: "xmark.circle")
            }
        }
    }

    // ── Code for a Watch (§8.6) ────────────────────────────────────────────

    /// Admins see it (the sheet's invite section is the owner's), while the app's switch and the server's are on.
    private func showsWatchCode(for invite: ShareInvite) -> Bool {
        WatchStandalone.isEnabled && !joinCodesOff && isOwner && list.isSharedRemotely
    }

    private func makeWatchCode(for invite: ShareInvite) {
        guard ListViewSafety.isAvailable(list, in: modelContext), watchCodeInvite == nil else { return }
        watchCodeInvite = invite.id
        Task {
            defer { watchCodeInvite = nil }
            let reply: JoinCodeReply
            do {
                let raw = try await supabase.joinCodeRequest(inviteID: invite.id)
                reply = JoinCodeReply.parse(status: raw.status, data: raw.data)
            } catch {
                reply = .failed
            }
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            switch reply {
            case .code(let code): watchCode = code
            case .off: joinCodesOff = true
            case .forbidden: fail("Couldn't Make a Code", "Only the person who made the link, or an admin, can make a code for it.")
            case .inviteUnusable:
                fail("Couldn't Make a Code", "That link no longer works. Make a new invite link and try again.")
            case .signedOut: showAuthSheet = true
            case .failed: fail("Couldn't Make a Code", ErrorText.tryAgain)
            }
        }
    }

    private func expiryLabel(for invite: ShareInvite) -> String {
        guard let date = SupabaseTimestamp.parse(invite.expiresAt) else { return "Single use" }
        return "Single use · expires \(date.formatted(.relative(presentation: .named)))"
    }

    private func createInvite(role: String) {
        guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
        isWorking = true
        Task {
            defer { isWorking = false }
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            do {
                let invite = try await engine.createInvite(for: list, role: role)
                guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                // A load or Try Again running meanwhile may already have fetched it.
                invites = ShareInviteList.inserting(invite, into: invites)
                send(invite)
            } catch {
                fail("Couldn't Create Link", error)
            }
        }
    }

    /// The share sheet with an invite's link, as its row's send button opens it. A new link (Share This List, New
    /// Invite Link) opens it at once (F3 §5); its row stays for sending again.
    private func send(_ invite: ShareInvite) {
        guard let link = invite.joinURLString(groupLists: groupListCount), ListViewSafety.isAvailable(list, in: modelContext) else { return }
        OutgoingShare.present(urlString: link, message: "Tap to join \(list.name) on ClearList:")
    }

    // ── Through the group (a list in a group; docs/groups/DESIGN.md §5.3 6) ──

    /// The group this list is in, when this device has it: only people who can see the group get its name.
    @Query private var everyList: [ClearList]
    private var groupOfList: ClearList? {
        list.groupID.flatMap { id in everyList.first { $0.id == id && $0.isGroup } }
    }

    /// A group's invite link carries its list count for the join page (P5).
    private var groupListCount: Int? { list.isGroup ? GroupTree.lists(in: list.id, from: everyList).count : nil }

    /// The people who reach this list through its group, read-only, after the list's own members.
    @ViewBuilder private var throughGroupSection: some View {
        if let state = membersState, !state.groupMembers.isEmpty {
            Section {
                ForEach(state.groupMembers, id: \.userId) { person in
                    HStack(spacing: 12) {
                        AvatarCircle(name: person.displayName ?? "Member",
                                     colorHex: Collaborator.avatarColorHex(for: person.userId), size: 28)
                        Text(person.displayName ?? "Member").appFont(size: 15)
                        Spacer(minLength: 6)
                        Text(roleLabel(person.role)).appFont(size: 12).foregroundStyle(Theme.current.textSecondary)
                    }
                    .frame(minHeight: 44)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("group-member-\(person.displayName ?? person.userId)")
                }
            } header: {
                // A list-only member sees no heading (the group isn't theirs to read): OWNER REVIEW.
                if let group = groupOfList { Text("Through \(group.name)") }
            }
        }
    }

    // ── Members ────────────────────────────────────────────────────────────

    private var membersSection: some View {
        Section {
            if members.isEmpty && !loadFailed {
                Text("Loading members…")
                    .appFont(size: 14)
                    .foregroundStyle(.secondary)
            }
            ForEach(members) { member in
                memberRow(member)
            }
        } header: {
            Text("Members")
        }
        .confirmationDialog(
            "Remove \(memberPendingRemoval?.displayName ?? "Member")?",
            isPresented: .init(
                get: { memberPendingRemoval != nil },
                set: { if !$0 { memberPendingRemoval = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button(isTrip ? "Remove from Trip" : "Remove from List", role: .destructive) {
                guard let member = memberPendingRemoval else { return }
                Task {
                    guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                    do { try await engine.removeMember(member, from: list) }
                    catch { fail("Couldn't Remove Member", error) }
                }
                memberPendingRemoval = nil
            }
        } message: {
            Text(isTrip ? "They'll lose access immediately. Their copy moves to Archive on their devices as a read-only trip."
                        : "They'll lose access immediately. Their copy moves to Archive on their devices as a read-only list.")
        }
        .confirmationDialog(adminDialog.title, isPresented: adminDialogShown, titleVisibility: .visible) {
            Button(adminDialog.button) { applyAdminChange() }
        } message: {
            Text(adminDialog.message)
        }
        .confirmationDialog(MembershipText.transferTitle(transferTarget?.displayName ?? "Member"),
                            isPresented: .init(get: { transferTarget != nil }, set: { if !$0 { transferTarget = nil } }),
                            titleVisibility: .visible) {
            Button(MembershipText.transferOwnership) { applyTransfer() }
                .accessibilityIdentifier("transfer-ownership-confirm")
        } message: {
            Text(MembershipText.transferMessage(name: transferTarget?.displayName ?? "Member", list: list.name, isTrip: isTrip))
        }
    }

    /// Hands the list over: the server makes this account an editor (a trip's admin), and its links stop working.
    private func applyTransfer() {
        guard let member = transferTarget else { return }
        transferTarget = nil
        Task {
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            do {
                try await engine.transferOwnership(to: member, in: list)
                invites = []
            } catch let error as MembershipError where error.refusal == .inGroup {
                inGroupMessage = error.message
            } catch {
                fail(LocalizedStringKey(MembershipText.couldntTransfer), error)
            }
        }
    }

    /// What the viewer can do to a member's row: the server's members state decides when it has one; without it
    /// only the owner manages members, as before, and the trip admin actions follow the AI state.
    private func actions(for member: ListShareMember) -> [MembershipRules.Action] {
        if let state = membersState, let row = state.member(member.userId) {
            return MembershipRules.actions(member: row, me: myUserID, state: state,
                                           adminSwitchOn: ai.isAvailable == true && aiState?.available == true)
        }
        var actions = MembershipRules.legacyActions(member: member.userId, role: member.role, me: myUserID, iAmOwner: isOwner)
        guard showsAdmins, let state = aiState else { return actions }
        let admin = TripAIAdminRules.actions(member: member.userId, role: member.role, me: myUserID, state: state).map { action -> MembershipRules.Action in
            switch action {
            case .make: return .makeAdmin
            case .remove: return .removeAdmin
            case .stepDown: return .stepDown
            }
        }
        if let remove = actions.firstIndex(of: .remove) { actions.insert(contentsOf: admin, at: remove) } else { actions += admin }
        return actions
    }

    private func badge(for member: ListShareMember) -> String? {
        if let state = membersState, let row = state.member(member.userId) {
            return MembershipRules.badge(for: row, state: state)
        }
        return showsAdmins ? aiState.flatMap { TripAIAdminRules.badge(for: member.userId, state: $0) } : nil
    }

    private func memberRow(_ member: ListShareMember) -> some View {
        let isMe = member.userId.lowercased() == (myUserID ?? "").lowercased()
        let isOnline = onlineIDs.contains(member.userId)
        let name = member.displayName ?? "Member"
        let shownName = isMe ? "\(name) (You)" : name
        // A badge that only repeats the role ("Owner" on a list) is left to the role line.
        let badge = badge(for: member).flatMap { $0 == roleLabel(member.role) ? nil : $0 }
        let actions = actions(for: member)

        return HStack(spacing: 12) {
            ZStack(alignment: .bottomTrailing) {
                AvatarCircle(name: name, colorHex: Collaborator.avatarColorHex(for: member.userId), size: 32)

                if isOnline {
                    Circle()
                        .fill(.green)
                        .frame(width: 10, height: 10)
                        .overlay(Circle().stroke(Theme.current.surface, lineWidth: 1.5))
                }
            }

            VStack(alignment: .leading, spacing: 2) {
                Text(shownName)
                    .appFont(size: 15, weight: .medium)
                if let badge {
                    Text(badge)
                        .appFont(size: 12, weight: .semibold)
                        .foregroundStyle(Theme.current.textSecondary)
                        .accessibilityIdentifier("trip-admin-badge")
                }
                // The green dot on the avatar says online; green words were 2.2:1.
                Text(isOnline ? "Online now" : roleLabel(member.role))
                    .appFont(size: 12)
                    .foregroundStyle(Theme.current.textSecondary)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel([shownName, badge, roleLabel(member.role)].compactMap { $0 }.joined(separator: ", "))
            .accessibilityValue(isOnline ? "Online now" : "")

            Spacer()

            if !actions.isEmpty {
                Menu {
                    ForEach(Array(actions.enumerated()), id: \.offset) { index, action in
                        if action == .remove, index > 0 { Divider() }
                        actionButton(action, member: member)
                    }
                } label: {
                    Text(roleLabel(member.role))
                        .appFont(size: 12, weight: .semibold)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(Color.systemFill, in: Capsule())
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                // A 44 pt tap target that reaches into the row's padding, so the row stays its height.
                .padding(.vertical, -5)
                .accessibilityLabel("Manage \(name)")
                .accessibilityValue(roleLabel(member.role))
            } else {
                Text(roleLabel(member.role))
                    .appFont(size: 12, weight: .semibold)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
        }
    }

    @ViewBuilder
    private func actionButton(_ action: MembershipRules.Action, member: ListShareMember) -> some View {
        let title = MembershipRules.title(action, isTrip: isTrip)
        let id = MembershipRules.identifier(action)
        switch action {
        case .makeEditor:
            Button { setRole(member, to: "editor") } label: {
                Label(title, systemImage: member.role == "editor" ? "checkmark" : "pencil")
            }
            .accessibilityIdentifier(id)
        case .makeViewer:
            Button { setRole(member, to: "viewer") } label: {
                Label(title, systemImage: member.role == "viewer" ? "checkmark" : "eye")
            }
            .accessibilityIdentifier(id)
        case .makeAdmin, .removeAdmin, .stepDown:
            Button { adminChange = AdminChange(member: member, action: Self.adminAction(action)) } label: {
                Label(title, systemImage: action == .makeAdmin ? "person.badge.shield.checkmark" : "person.badge.minus")
            }
            .accessibilityIdentifier(id)
        case .transfer:
            Button { transferTarget = member } label: {
                Label(title, systemImage: "person.crop.circle.badge.checkmark")
            }
            .accessibilityIdentifier(id)
        case .remove:
            Button(role: .destructive) { memberPendingRemoval = member } label: {
                Label(title, systemImage: "person.badge.minus")
            }
            .accessibilityIdentifier(id)
        }
    }

    private static func adminAction(_ action: MembershipRules.Action) -> TripAIAdminRules.Action {
        switch action {
        case .removeAdmin: return .remove
        case .stepDown: return .stepDown
        default: return .make
        }
    }

    // ── Trip admins and AI planning privacy (AI trips I3) ──────────────────

    private var adminDialogShown: Binding<Bool> {
        .init(get: { adminChange != nil }, set: { if !$0 { adminChange = nil } })
    }

    private var adminDialog: (title: String, message: String, button: String) {
        guard let change = adminChange else { return ("", "", "") }
        let name = change.member.displayName ?? "Member"
        let text = isTrip ? TripAIAdminRules.confirmation(change.action, name: name, role: change.member.role)
                          : GroupText.confirmation(change.action, name: name, role: change.member.role)
        return (text.title, text.message, TripAIAdminRules.title(change.action))
    }

    private func applyAdminChange() {
        guard let change = adminChange, let member = UUID(uuidString: change.member.userId) else { return }
        let enabled = change.action == .make
        adminChange = nil
        Task {
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            guard isTrip else {
                // Admins on a plain shared list or a group (docs/groups/DESIGN.md P2): the same RPC, no AI state.
                do { try await SupabaseManager.shared.setListAdmin(listID: list.id, member: member, enabled: enabled) }
                catch { fail(LocalizedStringKey(TripAIText.couldntChangeAdmin), error) }
                try? await engine.refreshMembers(listID: list.id)
                return
            }
            if await ai.perform(.setAdmin(member: member, enabled: enabled), trip: list.id) == nil {
                fail(LocalizedStringKey(TripAIText.couldntChangeAdmin), ai.error(list.id)?.message ?? TripAIText.tryAgain)
            }
            // Promoting a viewer makes them an editor too: read the members again.
            try? await engine.refreshMembers(listID: list.id)
        }
    }

    private var privacySection: some View {
        Section {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(TripAIText.planningPrivacy).appFont(size: 15, weight: .medium)
                    Text(TripAIText.planningPrivacyDetail)
                        .appFont(size: 12)
                        .foregroundStyle(Theme.current.textSecondary)
                }
                Spacer(minLength: 8)
                Button(TripAIText.revoke, role: .destructive) { showRevokeConfirm = true }
                    .buttonStyle(.bordered)
                    .frame(minWidth: 44, minHeight: 44)
                    .accessibilityLabel("\(TripAIText.revoke), \(TripAIText.planningPrivacy)")
                    .accessibilityIdentifier("trip-ai-revoke")
            }
            .accessibilityIdentifier("trip-ai-privacy")
        }
        .confirmationDialog(TripAIText.revokeTitle, isPresented: $showRevokeConfirm, titleVisibility: .visible) {
            Button(TripAIText.revoke, role: .destructive) {
                Task {
                    guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                    if await ai.perform(.revokeConsent, trip: list.id) == nil {
                        fail(LocalizedStringKey(TripAIText.couldntRevoke), ai.error(list.id)?.message ?? TripAIText.tryAgain)
                    }
                }
            }
        } message: {
            Text(TripAIText.revokeNote)
        }
    }

    private func roleLabel(_ role: String) -> String {
        switch role {
        case "owner":  return "Owner"
        case "viewer": return "Viewer"
        default:       return "Editor"
        }
    }

    private func setRole(_ member: ListShareMember, to role: String) {
        Task {
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            do { try await engine.updateRole(of: member, to: role, in: list) }
            catch { fail("Couldn't Change Role", error) }
        }
    }

    // ── Activity ───────────────────────────────────────────────────────────

    private var activitySection: some View {
        Section {
            ForEach(recentActivity) { entry in
                HStack(spacing: 8) {
                    Text(entry.collaboratorName)
                        .appFont(size: 14, weight: .semibold)
                    Text(entry.description)
                        .appFont(size: 14)
                        .lineLimit(2)
                    Spacer()
                    Text(entry.timestamp.relativeFormatted)
                        .appFont(size: 12)
                        .foregroundStyle(Theme.current.textTertiary)
                }
                .accessibilityElement(children: .combine)
            }
        } header: {
            Text("Recent Activity")
        }
    }

    // ── Danger zone ────────────────────────────────────────────────────────

    private var dangerSection: some View {
        Section {
            if isOwner {
                Button(role: .destructive) {
                    showStopSharingConfirm = true
                } label: {
                    Label("Stop Sharing", systemImage: "person.2.slash")
                }
                .accessibilityIdentifier("share-stop-sharing")
                .confirmationDialog(
                    "Stop Sharing “\(list.name)”?",
                    isPresented: $showStopSharingConfirm,
                    titleVisibility: .visible
                ) {
                    Button("Stop Sharing", role: .destructive) {
                        Task {
                            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                            do {
                                try await engine.stopSharing(list)
                                dismiss()
                            } catch {
                                fail("Couldn't Stop Sharing", error)
                            }
                        }
                    }
                } message: {
                    Text(isTrip ? "All members lose access. You keep this trip; members keep a read-only copy in their Archive."
                                : "All members lose access. You keep this list; members keep a read-only copy in their Archive.")
                }
            }
            if leaveMode == .viaGroup {
                // The owner of a list in a group leaves or hands over the group, not the list (OWNER REVIEW).
                VStack(alignment: .leading, spacing: 8) {
                    Text(GroupText.leaveViaGroup).appFont(size: 13).foregroundStyle(Theme.current.textSecondary)
                    if let group = groupOfList {
                        Button { groupSheet = group } label: {
                            Label(GroupText.openGroupPeople(group.name), systemImage: "person.2")
                        }
                        .accessibilityIdentifier("share-open-group")
                    }
                }
            } else if leaveMode != .hidden {
                Button(role: .destructive) {
                    startLeave()
                } label: {
                    Label(MembershipText.leaveButton(isTrip: isTrip), systemImage: "rectangle.portrait.and.arrow.right")
                }
                .accessibilityIdentifier("share-leave")
                .confirmationDialog(
                    MembershipText.leaveTitle(list.name),
                    isPresented: $showLeaveConfirm,
                    titleVisibility: .visible
                ) {
                    Button(MembershipText.leaveButton(isTrip: isTrip), role: .destructive) {
                        Task {
                            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                            do {
                                try await engine.leaveList(list)
                                dismiss()
                                onLeave()
                            } catch let error as MembershipError where error.refusal == .soleMember {
                                // The server's backstop: nobody else is on it, so leaving means deleting.
                                showDeleteConfirm = true
                            } catch let error as MembershipError where error.refusal == .inGroup {
                                inGroupMessage = error.message
                            } catch {
                                fail(LocalizedStringKey(MembershipText.couldntLeave(isTrip: isTrip)), error)
                            }
                        }
                    }
                    .accessibilityIdentifier("share-leave-confirm")
                } message: {
                    Text(leaveMessage)
                }
                .confirmationDialog(
                    MembershipText.deleteTitle(list.name),
                    isPresented: $showDeleteConfirm,
                    titleVisibility: .visible
                ) {
                    Button(MembershipText.deleteButton(isTrip: isTrip), role: .destructive) {
                        Task {
                            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
                            do {
                                try await engine.deleteList(list)
                                dismiss()
                                onLeave()
                            } catch {
                                fail(LocalizedStringKey(MembershipText.couldntDelete(isTrip: isTrip)), error)
                            }
                        }
                    }
                    .accessibilityIdentifier("share-leave-delete-confirm")
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text(MembershipText.deleteMessage(isTrip: isTrip))
                }
            }
        }
    }

    /// The Leave dialog's words: an owner's names who takes over, a member's is unchanged.
    private var leaveMessage: String {
        guard isOwner else { return MembershipText.memberLeaveMessage(isTrip: isTrip) }
        return MembershipText.ownerLeaveMessage(successor: membersState?.successor?.displayName ?? "Someone", isTrip: isTrip)
    }

    /// An owner's leave reads the members first, so the dialog names the person who would take over now (and, if
    /// nobody could, the button turns off instead of asking).
    private func startLeave() {
        guard isOwner else { showLeaveConfirm = true; return }
        Task {
            try? await engine.refreshMembers(listID: list.id)
            switch leaveMode {
            case .available: showLeaveConfirm = true
            case .deletes: showDeleteConfirm = true
            case .hidden, .viaGroup: break
            }
        }
    }
}

/// The sheet's invite rows: unique by id, so `ForEach` never sees one twice.
enum ShareInviteList {
    static func inserting(_ invite: ShareInvite, into invites: [ShareInvite]) -> [ShareInvite] {
        invites.contains { $0.id == invite.id } ? invites : [invite] + invites
    }

    static func unique(_ invites: [ShareInvite]) -> [ShareInvite] {
        var seen = Set<String>()
        return invites.filter { seen.insert($0.id).inserted }
    }
}

#Preview {
    ShareListSheet(list: ClearList(name: "Groceries", emoji: "🛒", listType: .grocery))
        .modelContainer(.preview)
}

// MARK: - Code for a Watch

extension JoinCode: Identifiable {
    var id: String { code }
}

/// The code on show: 34 pt monospaced on the style's card and canvas, with a countdown to when it stops working (at most
/// 15 minutes). It lives only in this view's state: never logged, never saved. OWNER REVIEW: all of the words.
struct JoinCodeSheet: View {
    let code: JoinCode
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                Text("On the Watch, choose Join with a Code and type this.")
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Text(code.code)
                    .font(.system(size: 34, weight: .semibold, design: .monospaced))
                    .textSelection(.disabled)
                    .accessibilityLabel("Code for a Watch, \(code.code.map(String.init).joined(separator: " "))")
                    .accessibilityIdentifier("join-code")
                    .padding(.vertical, 16)
                    .padding(.horizontal, 24)
                    .styledCard()
                Group {
                    if code.expiresAt > .now {
                        Text("Expires in \(Text(timerInterval: Date.now...code.expiresAt, countsDown: true))")
                    } else {
                        Text("This code has expired.")
                    }
                }
                .appFont(size: 14)
                .foregroundStyle(.secondary)
                .monospacedDigit()
                Spacer()
            }
            .padding(24)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .styledCanvas()
            .navigationTitle("Code for a Watch")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
        .presentationDetents([.medium])
    }
}
