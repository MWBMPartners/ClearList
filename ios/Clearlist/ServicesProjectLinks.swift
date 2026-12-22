//
//  ServicesProjectLinks.swift
//  Clearlist
//
//  A project's links to lists, trips and recipes (android/docs/API_CONTRACT.md §14.2-§14.6). A shared project's are the
//  server's, read and written through three RPCs: online only, never queued, and kept in memory only, so no name of
//  someone else's target is stored. A personal project's stay on the device (`ClearList.localProjectLinks`) until it is
//  shared; then the targets are uploaded and the links added. A server without the migration (404 PGRST202) hides them.
//
//  Refusal words are OWNER REVIEW.
//

import Foundation
import Observation
import SwiftData

nonisolated enum ProjectWire {
    static let linksPath = "/rest/v1/rpc/clearlist_project_links"
    static let addPath = "/rest/v1/rpc/clearlist_project_add_link"
    static let removePath = "/rest/v1/rpc/clearlist_project_remove_link"

    private static func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

    static func linksBody(project: UUID) -> [String: Any] { ["p_project": lower(project)] }

    static func addBody(project: UUID, role: ProjectRole, list: UUID?, recipe: UUID?) -> [String: Any] {
        var body: [String: Any] = ["p_project": lower(project), "p_role": role.rawValue]
        if let list { body["p_list"] = lower(list) }
        if let recipe { body["p_recipe"] = lower(recipe) }
        return body
    }

    static func removeBody(project: UUID, link: UUID) -> [String: Any] { ["p_project": lower(project), "p_link": lower(link)] }

    nonisolated struct Link: Equatable, Sendable, Identifiable {
        enum State: String, Sendable { case open, gone, `private` }
        var id: UUID
        var role: ProjectRole
        var state: State
        /// "list", "trip" or "recipe"; nil when private.
        var kind: String? = nil
        var targetID: UUID? = nil
        var name: String? = nil
        var emoji: String? = nil
    }

    nonisolated struct Links: Equatable, Sendable {
        var canEdit: Bool
        var links: [Link]
    }

    static func links(_ data: Data) -> Links? {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let rows = object["links"] as? [[String: Any]] else { return nil }
        let links: [Link] = rows.compactMap { row in
            guard let id = (row["id"] as? String).flatMap(UUID.init(uuidString:)) else { return nil }
            // An unknown state reads as private, and a private link carries nothing but its id and role.
            let state = (row["state"] as? String).flatMap(Link.State.init(rawValue:)) ?? .private
            var link = Link(id: id, role: ProjectRole(wire: row["role"] as? String), state: state)
            if state != .private {
                link.kind = row["kind"] as? String
                link.targetID = (row["targetId"] as? String).flatMap(UUID.init(uuidString:))
                link.name = row["name"] as? String
                link.emoji = row["emoji"] as? String
            }
            return link
        }
        return Links(canEdit: (object["canEdit"] as? Bool) ?? false, links: links)
    }

    enum Refusal: Equatable, Sendable {
        /// 404 PGRST202: the migration isn't live.
        case unavailable
        case accountUnavailable, forbidden, readOnly, targetUnavailable, invalidRequest, notAProject, notLinkable, tooMany
        case other(Int)
    }

    static func refusal(status: Int, data: Data) -> Refusal {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        let code = object?["code"] as? String, hint = object?["hint"] as? String
        if status == 404 && code == "PGRST202" { return .unavailable }
        switch (code, hint) {
        case ("42501", "account_unavailable"): return .accountUnavailable
        case ("42501", "read_only"): return .readOnly
        case ("42501", "target_unavailable"): return .targetUnavailable
        case ("42501", _): return .forbidden
        case ("22023", _): return .invalidRequest
        case ("23514", "not_a_project"): return .notAProject
        case ("23514", "not_linkable"): return .notLinkable
        case ("23514", "too_many"): return .tooMany
        default: return .other(status)
        }
    }

    // OWNER REVIEW: every refusal text. No promises.
    static func message(for refusal: Refusal) -> String {
        switch refusal {
        case .unavailable: return "Links aren't available yet. Update ClearList and try again later."
        case .readOnly: return "You can only view this project."
        case .targetUnavailable: return "That can't be linked. You may no longer have it."
        case .notLinkable: return "A group or a project can't be linked."
        case .tooMany: return "A project holds up to \(ProjectLayout.maxLinks) links."
        case .forbidden: return "You can't do this on this project."
        case .accountUnavailable, .invalidRequest, .notAProject, .other: return "That didn't go through. Try again."
        }
    }
}

struct ProjectError: LocalizedError {
    let refusal: ProjectWire.Refusal
    var errorDescription: String? { ProjectWire.message(for: refusal) }
}

extension SupabaseManager {
    private func projectRPC(_ path: String, _ body: [String: Any]) async throws -> Data {
        let reply = try await billRequest(path: path, method: "POST", body: body)
        guard (200..<300).contains(reply.status) else {
            throw ProjectError(refusal: ProjectWire.refusal(status: reply.status, data: reply.data))
        }
        return reply.data
    }

    func projectLinks(project: UUID) async throws -> ProjectWire.Links {
        let data = try await projectRPC(ProjectWire.linksPath, ProjectWire.linksBody(project: project))
        guard let links = ProjectWire.links(data) else { throw SupabaseError.decodingFailed("clearlist_project_links") }
        return links
    }

    func addProjectLink(project: UUID, role: ProjectRole, list: UUID? = nil, recipe: UUID? = nil) async throws {
        _ = try await projectRPC(ProjectWire.addPath, ProjectWire.addBody(project: project, role: role, list: list, recipe: recipe))
    }

    func removeProjectLink(project: UUID, link: UUID) async throws {
        _ = try await projectRPC(ProjectWire.removePath, ProjectWire.removeBody(project: project, link: link))
    }
}

/// The links of the shared projects on screen or seen this run, and the writes of every project's.
@MainActor
@Observable
final class ProjectLinkStore {
    private(set) var links: [UUID: ProjectWire.Links] = [:]
    /// The server has no link functions: controls for them stay hidden.
    private(set) var isUnavailable = false
    @ObservationIgnored private let supabase: SupabaseManager
    @ObservationIgnored private var uploading: Set<UUID> = []

    init(supabase: SupabaseManager) { self.supabase = supabase }

    /// Whether the project's links are the server's.
    func isShared(_ project: ClearList) -> Bool {
        project.isSharedRemotely && project.isVisible(in: supabase.accountScope) && project.shareRole != "revoked"
    }

    func refresh(_ projectID: UUID) async {
        guard supabase.isAuthenticated else { return }
        let scope = supabase.accountScope
        do {
            let fetched = try await supabase.projectLinks(project: projectID)
            guard scope == supabase.accountScope else { return }
            links[projectID] = fetched
            isUnavailable = false
        } catch let error as ProjectError where error.refusal == .unavailable {
            isUnavailable = true
            links[projectID] = nil
        } catch let error as ProjectError where error.refusal == .forbidden {
            links[projectID] = nil
        } catch {}   // Offline: what was read this run stays.
    }

    /// Foreground: a target renamed, unshared or deleted doesn't touch the project.
    func refreshAll() async {
        for id in Array(links.keys) { await refresh(id) }
    }

    func forget(_ projectID: UUID) { links[projectID] = nil }

    func reset() {
        links = [:]
        isUnavailable = false
    }

    /// A shared project: added on the server now, or not at all. A personal one: kept on the device.
    func add(list target: ClearList, role: ProjectRole, to project: ClearList) async throws {
        guard isShared(project) else {
            try keep(.list, target.id, role: role, on: project)
            return
        }
        try await upload(target)
        try await supabase.addProjectLink(project: project.id, role: role, list: target.id)
        await refresh(project.id)
    }

    /// A recipe saved on this device has no row on the server, so its link stays here.
    func add(recipe: UUID, role: ProjectRole, to project: ClearList) throws {
        try keep(.recipe, recipe, role: role, on: project)
    }

    private func keep(_ kind: LocalProjectLink.Kind, _ target: UUID, role: ProjectRole, id: UUID = UUID(), on project: ClearList) throws {
        var local = project.localProjectLinks
        guard !local.contains(where: { $0.target == target && $0.role == role }) else { return }
        guard local.count < ProjectLayout.maxLinks else { throw ProjectError(refusal: .tooMany) }
        local.append(LocalProjectLink(id: id, role: role, kind: kind, target: target))
        project.localProjectLinks = local
        project.markAsUpdated()
    }

    func remove(link: UUID, from project: ClearList) async throws {
        if project.localProjectLinks.contains(where: { $0.id == link }) {
            project.localProjectLinks.removeAll { $0.id == link }
            project.markAsUpdated()
            return
        }
        try await supabase.removeProjectLink(project: project.id, link: link)
        await refresh(project.id)
    }

    /// After a project is shared, and again when it opens: the links kept on the device go up, each once.
    func uploadPending(_ project: ClearList) async {
        guard isShared(project), project.shareRole != "viewer", !isUnavailable, let context = project.modelContext,
              uploading.insert(project.id).inserted else { return }
        defer { uploading.remove(project.id) }
        let pending = project.localProjectLinks.filter { $0.kind == .list }
        guard !pending.isEmpty else { return }
        for link in pending {
            let id = link.target
            let target = try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id })).first
            var done = false   // No target: it may not have come from iCloud yet, so the link waits.
            if let target {
                do {
                    try await upload(target)
                    try await supabase.addProjectLink(project: project.id, role: link.role, list: id)
                    done = true
                } catch let error as ProjectError where error.refusal == .targetUnavailable || error.refusal == .notLinkable {
                    done = true   // It can never go: drop it rather than ask again for good.
                } catch {}
            }
            if done, !project.isDeleted { project.localProjectLinks.removeAll { $0.id == link.id } }
        }
        try? context.save()
        await refresh(project.id)
    }

    /// Before Stop Sharing: the links as the server has them now. False when they can't be read, so nothing is lost.
    func readBeforeUnsharing(_ project: ClearList) async -> Bool {
        forget(project.id)
        await refresh(project.id)
        return links[project.id] != nil || isUnavailable
    }

    /// Stop Sharing: the server forgets the links, so the ones this person can open stay on the device, under their own
    /// ids: a planned meal names its recipe by the link.
    func keepOnDevice(_ project: ClearList) {
        guard let open = links[project.id]?.links else { return }
        for link in open where link.state == .open && link.kind != "recipe" {
            if let target = link.targetID { try? keep(.list, target, role: link.role, id: link.id, on: project) }
        }
    }

    /// A personal target gets a row only its owner can read, as the personal backup sends it, with the lists it sits in.
    private func upload(_ target: ClearList) async throws {
        guard !target.isSharedRemotely, let context = target.modelContext else { return }
        let scope = supabase.accountScope
        guard target.backupAccountScope == AccountDataMigration.unassignedBackup || target.backupAccountScope == scope,
              let userID = supabase.currentUserId else { throw ProjectError(refusal: .targetUnavailable) }
        var chain = [target]
        while let next = chain.last.flatMap({ $0.parentListID ?? $0.groupID }), chain.count < 6,
              let parent = try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == next })).first,
              !parent.isSharedRemotely {
            chain.append(parent)
        }
        for list in chain {
            list.backupAccountScope = scope
            list.fitServerBounds()
        }
        try await supabase.upsertListRows(chain.map { SupabaseRows.list($0, userID: userID, soleWriter: true, backup: true) })
    }
}
