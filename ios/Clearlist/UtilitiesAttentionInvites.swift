//
//  UtilitiesAttentionInvites.swift
//  Clearlist
//
//  Which invitations the Groups tab says need attention (ClearList V2, BRIEF §2.4). Invitations are links with no named
//  recipient, so nobody is shown "invited": there is only a link this phone opened and hasn't joined, and, for an owner,
//  a link nobody has used that is about to run out or has. Pure: Android's `AttentionInvites`, cases in
//  ClearlistTests/AttentionInviteVectors.json.
//

import Foundation
import Observation

nonisolated enum AttentionInvites {
    /// A link runs out "soon" within this.
    static let soon = 48 * 60 * 60
    /// A link that ran out is mentioned for this long, then left alone: old rows are never deleted.
    static let remembered = 7 * 24 * 60 * 60

    /// A `share_invites` row, times in epoch seconds.
    struct Link: Equatable, Sendable {
        var id: String
        var listID: String
        var created: Int
        var expires: Int
        var used: Bool
        var revoked: Bool
    }

    enum Kind: String, Sendable { case opened, expiring, expired }

    struct Row: Equatable, Sendable, Identifiable {
        var kind: Kind
        var inviteID: String?
        var listID: String?
        var id: String { inviteID ?? kind.rawValue }
    }

    /// The opened invitation first, then links running out (soonest first), then run out (latest first). Only a list's
    /// newest link counts: an older one has been replaced.
    static func rows(opened: Bool, links: [Link], dismissed: Set<String>, now: Int) -> [Row] {
        let newest = Dictionary(grouping: links, by: \.listID).values.compactMap { links in
            links.max { ($0.created, $0.id) < ($1.created, $1.id) }
        }
        let open = newest.filter { !$0.used && !$0.revoked && !dismissed.contains($0.id) }
        let expiring = open.filter { $0.expires > now && $0.expires - now <= soon }
            .sorted { ($0.expires, $0.listID) < ($1.expires, $1.listID) }
        let expired = open.filter { $0.expires <= now && now - $0.expires < remembered }
            .sorted { ($1.expires, $0.listID) < ($0.expires, $1.listID) }
        return (opened ? [Row(kind: .opened)] : [])
            + expiring.map { Row(kind: .expiring, inviteID: $0.id, listID: $0.listID) }
            + expired.map { Row(kind: .expired, inviteID: $0.id, listID: $0.listID) }
    }
}

/// The links the person dismissed from that section: on this phone, forgotten with the account.
nonisolated enum DismissedInvites {
    static let key = "clearlist.v2.dismissedInvites"

    static func all(in defaults: UserDefaults = .standard) -> Set<String> {
        Set(defaults.stringArray(forKey: key) ?? [])
    }

    static func add(_ id: String, in defaults: UserDefaults = .standard) {
        defaults.set(all(in: defaults).union([id]).sorted(), forKey: key)
    }
}

/// What the Groups tab's Invitations holds: the links last read, and those dismissed. Android: `InvitationsViewModel`.
@MainActor @Observable
final class AttentionInvitesModel {
    private(set) var links: [AttentionInvites.Link] = []
    private(set) var dismissed: Set<String>
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        dismissed = DismissedInvites.all(in: defaults)
    }

    /// Asks for the links again. Offline, signed out or refused, nothing is said about links.
    func refresh(_ read: () async throws -> [AttentionInvites.Link]) async {
        links = (try? await read()) ?? []
    }

    func rows(opened: Bool, now: Int) -> [AttentionInvites.Row] {
        AttentionInvites.rows(opened: opened, links: links, dismissed: dismissed, now: now)
    }

    func dismiss(_ id: String) {
        DismissedInvites.add(id, in: defaults)
        dismissed = DismissedInvites.all(in: defaults)
    }
}
