//
//  ServicesModelUndo.swift
//  Clearlist
//

import Foundation
import SwiftData

extension ModelContext {
    /// `rollback()` for a save that failed, and the objects on screen go back too. On iOS 26 `rollback()` alone leaves an
    /// edited object showing what was never saved until it is next read from the store (iOS 27 puts it back itself).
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
