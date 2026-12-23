import Foundation
import SwiftData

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
