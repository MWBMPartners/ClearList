//
//  UtilitiesTypingDraft.swift
//  Clearlist
//
//  What is being typed into a field whose text is stored on an item. The field shows the draft, and the item is changed
//  when the typing pauses or the field or its page is left. Stored on every key, each letter drew the page, the list and
//  the Lists screen behind it again, and a letter typed while the phone was busy with that could be lost.
//
//  A field keeps one in `@State`, shows `text ?? stored`, passes each change to `type`, and calls `finish` when it loses
//  focus and when it disappears. The item can be deleted before a save arrives: `save` checks that it is still there.
//

import Foundation
import Observation

@Observable
final class TypingDraft {
    /// What the field holds from its first change until it is left; nil then, and the stored text shows.
    private(set) var text: String?

    /// Stores `text`; set while it isn't stored.
    @ObservationIgnored private var unsaved: ((String) -> Void)?
    @ObservationIgnored private var pause: Task<Void, Never>?

    func type(_ value: String, save: @escaping (String) -> Void) {
        text = value
        unsaved = save
        pause?.cancel()
        pause = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(300))
            if !Task.isCancelled { self?.store() }
        }
    }

    /// Stores what isn't stored yet and lets the stored text show again.
    func finish() {
        store()
        text = nil
    }

    private func store() {
        pause?.cancel()
        guard let unsaved, let text else { return }
        self.unsaved = nil
        unsaved(text)
    }
}
