import Foundation
import SwiftData
@testable import Clearlist

/// A store that lives in memory and never syncs, for `types`.
func inMemory(_ types: any PersistentModel.Type...) throws -> ModelContainer {
    try ModelContainer(for: Schema(types),
                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
}

private final class VectorBundleToken {}

/// A vector file: a folder-synced test file, so it's in the test bundle; else read it beside this source.
func vectorURL(_ file: String) -> URL {
    Bundle(for: VectorBundleToken.self).url(forResource: file, withExtension: nil)
        ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent(file)
}

func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

/// A server's JSON reply, for the stand-ins.
func jsonReply(_ status: Int, _ json: Any) -> (Data, URLResponse) {
    ((try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8),
     HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

/// The Keychain item a refresh or a sign-out writes (`supabaseSession`), put back as it was after the test.
@MainActor func keepingTheStoredSession(_ body: @MainActor () async throws -> Void) async rethrows {
    let account = "supabaseSession"
    let stored = KeychainService.get(account: account)
    defer { KeychainService.set(stored, forAccount: account) }
    try await body()
}

/// What the two trip tree sync suites build their trips from. A protocol, so these names stay theirs: other files have
/// their own `trip`, `stop` and `makeContext`.
protocol TripTreeFixtures {}

extension TripTreeFixtures {
    var owner: String { "11111111-1111-1111-1111-111111111111" }

    func makeContext() throws -> (ModelContainer, ModelContext) {
        let container = try inMemory(ClearList.self, ListItem.self)
        return (container, ModelContext(container))
    }

    /// A `grocery_lists` row of a tree as PostgREST sends it.
    func row(_ id: UUID, parent: UUID?, root: UUID?, deleted: Bool = false, name: String = "Stop",
             extra: [String: Any] = [:]) throws -> RemoteList {
        var json: [String: Any] = ["id": lower(id), "user_id": owner, "name": name, "emoji": "🧭", "list_type": "general",
                                   "accent_color_hex": "#2DD4BF", "updated_at": "2026-11-12T10:00:00.123456+00:00",
                                   "layout": "itinerary"]
        if let parent { json["parent_list_id"] = lower(parent) }
        if let root { json["root_list_id"] = lower(root) }
        if deleted { json["deleted_at"] = "2026-11-12T09:00:00+00:00" }
        json.merge(extra) { _, new in new }
        return try JSONDecoder().decode(RemoteList.self, from: JSONSerialization.data(withJSONObject: json))
    }

    @MainActor func trip(_ name: String = "Italy", shared: Bool = false, role: String = "owner") -> ClearList {
        let list = ClearList(name: name, emoji: "🧭", accentColorHex: "#2DD4BF")
        list.layout = TripLayout.itinerary
        list.backupAccountScope = "acct"
        if shared {
            list.isSharedRemotely = true
            list.sharedAccountScope = "acct"
            list.shareRole = role
            list.shareOwnerId = owner
        }
        return list
    }

    @MainActor func stop(_ name: String = "Stop", under parent: ClearList, order: Int? = nil) -> ClearList {
        let list = ClearList(name: name, emoji: "🧭")
        list.layout = TripLayout.itinerary
        list.parentListID = parent.id
        list.rootListID = parent.treeRootID
        list.sortOrderInParent = order
        list.fileUnderTrip()
        TripTreeEdits.inheritSharing(list, from: parent)
        return list
    }
}
