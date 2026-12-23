//
//  ServicesModelUndo.swift
//  Clearlist
//

import Foundation
import SwiftData

extension ModelContext {
    /// `rollback()` for a save that failed, and the objects on screen go back too. On iOS 26 `rollback()` alone leaves an
    /// edited object showing what was never saved until it is next read from the store (iOS 27 puts it back itself).
    ///
    /// **Read a list's items before changing its own fields** in anything this may take back (`nextSortOrder` does). On iOS 27.2
    /// `rollback()` stops the app when a field of the list changed while its items were unread since the last save, and items were
    /// then added and deleted. Nothing done afterwards prevents it.
    func undoUnsaved() {
        let edited = changedModelsArray
        rollback()
        for model in edited { reread(model) }
    }

    private func reread<Model: PersistentModel>(_ model: Model) {
        let id = model.persistentModelID
        _ = try? fetch(FetchDescriptor<Model>(predicate: #Predicate { $0.persistentModelID == id }))
    }
}
