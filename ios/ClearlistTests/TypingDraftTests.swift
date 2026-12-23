//
//  TypingDraftTests.swift
//  ClearlistTests
//
//  Text being typed is stored once, when the typing pauses or the field is left, and never after that.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
struct TypingDraftTests {
    @Test func typingIsStoredOnceWhenItPauses() async throws {
        let draft = TypingDraft()
        var stored: [String] = []
        for text in ["K", "Ke", "Ket", "Kett", "Kettle"] { draft.type(text) { stored.append($0) } }
        #expect(draft.text == "Kettle", "the field shows every letter at once")
        #expect(stored.isEmpty, "nothing is stored while the typing goes on")
        for _ in 0..<100 where stored.isEmpty { try await Task.sleep(for: .milliseconds(50)) }
        #expect(stored == ["Kettle"])
        #expect(draft.text == "Kettle", "the field keeps its text until it is left")
        draft.finish()
        #expect(stored == ["Kettle"], "leaving stores nothing twice")
        #expect(draft.text == nil)
    }

    @Test func leavingTheFieldStoresAtOnce() async throws {
        let draft = TypingDraft()
        var stored: [String] = []
        draft.type("Milk") { stored.append($0) }
        draft.finish()
        #expect(stored == ["Milk"])
        #expect(draft.text == nil, "the stored text shows again")
        try await Task.sleep(for: .milliseconds(400))
        #expect(stored == ["Milk"], "the pause that was waiting does nothing")
    }

    @Test func leavingAnUntouchedFieldStoresNothing() {
        let draft = TypingDraft()
        draft.finish()
        #expect(draft.text == nil)
    }

    @Test func emptiedTextIsStoredAsEmpty() {
        let draft = TypingDraft()
        var stored: [String] = []
        draft.type("") { stored.append($0) }
        #expect(draft.text == "", "an emptied field doesn't show the stored text")
        draft.finish()
        #expect(stored == [""])
    }
}
