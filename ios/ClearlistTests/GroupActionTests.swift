//
//  GroupActionTests.swift
//  ClearlistTests
//
//  ClearList V2 G7: what the Groups tab offers for a group and says before archiving or leaving it, finding Insights by
//  search, and what dictation puts in quick add.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@Suite struct GroupActionRulesTests {
    private func actions(shared: Bool, role: String?, admin: Bool = false, available: Bool? = true) -> [GroupActionRules.Action] {
        GroupActionRules.actions(isShared: shared, role: role, isAdmin: admin, membershipAvailable: available)
    }

    @Test func permissionsAreV1s() {
        #expect(actions(shared: false, role: nil, admin: true) == [.colour, .rename, .people, .archive, .delete])
        #expect(actions(shared: true, role: "owner", admin: true) == [.colour, .rename, .people, .archive, .leave, .delete])
        #expect(actions(shared: true, role: "owner", admin: true, available: false) == [.colour, .rename, .people, .archive, .delete],
                "an owner can't leave a server without ownership hand-over")
        #expect(actions(shared: true, role: "editor", admin: true) == [.colour, .rename, .people, .archive, .leave])
        #expect(actions(shared: true, role: "editor") == [.colour, .rename, .archive, .leave])
        #expect(actions(shared: true, role: "viewer") == [.leave])
        #expect(actions(shared: true, role: "revoked") == [.archive])
    }

    @Test func archivingSaysWhoItIsFor() {
        #expect(GroupActionRules.archiveMessage(isShared: false).contains("come back"))
        #expect(GroupActionRules.archiveMessage(isShared: true).contains("only for you"))
    }
}

@Suite struct InsightsSearchTests {
    @Test func theWordsThatFindInsights() {
        for query in ["ins", "Insights", " analytics ", "spend", "budget", "receipts", "price"] { #expect(InsightsSearch.matches(query)) }
        for query in ["", "in", "milk", "insightful", "my budget"] { #expect(!InsightsSearch.matches(query)) }
    }
}

@Suite struct DictationTextTests {
    @Test func whatIsHeardFollowsWhatWasThere() {
        #expect(DictationText.join("", " milk and eggs ") == "milk and eggs")
        #expect(DictationText.join("bread", "milk") == "bread, milk")
        #expect(DictationText.join("bread ", "") == "bread")
    }
}

@MainActor
@Suite struct SpokenQuickAddTests {
    /// Dictated words that are no command are each an item on confirm; typed words stay one item.
    @Test func spokenWordsAreSplitTypedWordsAreNot() throws {
        let container = try ModelContainer(for: ClearList.self, ListItem.self, PurchaseHistory.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let list = ClearList(name: "Groceries")
        list.backupAccountScope = "unassigned"
        context.insert(list)
        try context.save()
        let actions = AskActions(context: context, smartSuggestions: false)
        let home = AskHome()

        #expect(home.submit("milk, eggs and bread", to: list, spoken: true, actions: actions))
        #expect(Set(list.items.map(\.name)) == ["milk", "eggs", "bread"])
        home.undo()
        #expect(list.items.isEmpty, "one Undo takes them all")

        #expect(home.submit("salt and pepper", to: list, actions: actions))
        #expect(list.items.count == 1)
    }
}
