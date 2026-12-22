//
//  ViewsInvitationsSection.swift
//  Clearlist
//
//  The Groups tab's "Invitations" (ClearList V2, BRIEF §2.4): an invite link this phone opened and hasn't joined, and the
//  owner's unused links that are running out or have. What is listed is `AttentionInvites`'; joining and sharing are the
//  screens that already do them. With nothing to say it isn't there. Words are OWNER REVIEW.
//
//  Identifiers: `groups-invitations`, `groups-invitation-<opened or name>`, `groups-invitation-dismiss-<opened or name>`.
//

import SwiftData
import SwiftUI

struct InvitationsSection: View {
    /// The lists the tab shows or holds: their links are the ones asked for.
    let lists: [ClearList]
    let opened: Bool
    let onOpenInvitation: () -> Void
    let onForgetInvitation: () -> Void
    /// The spacing of the stack it is in, taken back while it has nothing to show.
    var gap: CGFloat = 12

    @Environment(\.modelContext) private var modelContext
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @ObservedObject private var supabase = SupabaseManager.shared
    @State private var links: [AttentionInvites.Link] = []
    @State private var dismissed = DismissedInvites.all()
    @State private var sharing: ClearList?
    /// Raised when the share sheet closes: a new link may have replaced an old one.
    @State private var asked = 0

    private var rows: [AttentionInvites.Row] {
        AttentionInvites.rows(opened: opened, links: links, dismissed: dismissed,
                              now: Int(Date().timeIntervalSince1970))
    }

    private func list(_ row: AttentionInvites.Row) -> ClearList? {
        lists.map { engine.channelRoot(of: $0) }.first { $0.id.uuidString.lowercased() == row.listID }
    }

    var body: some View {
        let rows = rows.filter { $0.kind == .opened || list($0) != nil }
        // Always there, so the links are asked for while it shows nothing.
        VStack(alignment: .leading, spacing: 4) {
            if !rows.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    StyleSectionTitle(title: "Invitations")
                    ForEach(rows) { row($0) }
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .styledCard()
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("groups-invitations")
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.bottom, rows.isEmpty ? -gap : 0)
        .task(id: [lists.map(\.id.uuidString).sorted().joined(), "\(asked)", "\(supabase.isAuthenticated)"]) {
            // Offline or signed out: nothing is said about links.
            links = (try? await engine.inviteLinks(for: lists)) ?? []
        }
        .sheet(item: $sharing, onDismiss: { asked += 1 }) { ShareListSheet(list: $0) }
    }

    private func row(_ row: AttentionInvites.Row) -> some View {
        let theme = Theme.current
        let list = list(row)
        let name = list?.name ?? "Invitation waiting"
        let detail = switch row.kind {
        case .opened:
            supabase.isAuthenticated ? "You opened an invite link and haven't joined yet." : "You opened an invite link. Sign in to join."
        case .expiring: "Nobody has used the invite link yet. It runs out within 2 days."
        case .expired: "The invite link ran out before anyone used it."
        }
        let key = row.kind == .opened ? "opened" : name
        return HStack(spacing: 4) {
            Button {
                if row.kind == .opened { onOpenInvitation() } else { sharing = list }
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(list.map { "\($0.emoji) \($0.name)" } ?? name)
                        .appFont(size: 16, weight: .semibold).foregroundStyle(theme.text)
                    Text(detail).appFont(size: 13).foregroundStyle(theme.textSecondary)
                }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("groups-invitation-\(key)")
            Button {
                if let id = row.inviteID {
                    DismissedInvites.add(id)
                    dismissed = DismissedInvites.all()
                } else {
                    onForgetInvitation()
                }
            } label: {
                Image(systemName: "xmark")
                    .appFont(size: 13, weight: .semibold)
                    .foregroundStyle(theme.textTertiary)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(row.kind == .opened ? "Dismiss invitation" : "Dismiss invitation for \(name)")
            .accessibilityIdentifier("groups-invitation-dismiss-\(key)")
        }
    }
}
