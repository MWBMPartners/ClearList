//
//  SyncMergeAndMoneyTests.swift
//  ClearlistTests
//
//  Shared-item three-way merge, PATCH bodies, penny-exact totals, and the
//  pending swipe-delete record.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

@MainActor
@Suite struct SyncedItemFieldsTests {
    private func fields(_ configure: (ListItem) -> Void = { _ in }) -> SyncedItemFields {
        let item = ListItem(name: "Milk", quantity: 1, category: .dairy, sortOrder: 0)
        configure(item)
        return SyncedItemFields(item)
    }

    @Test func withoutABaseTheRemoteVersionWins() {
        let remote = fields { $0.name = "Oat Milk" }
        let local = fields { $0.quantity = 3 }
        #expect(remote.merging(localEdits: local, since: nil) == remote)
    }

    @Test func localEditsSurviveAnUnrelatedRemoteChange() {
        let base = fields()
        let remote = fields { $0.name = "Oat Milk" }
        let local = fields { $0.quantity = 3 }

        let merged = remote.merging(localEdits: local, since: base)
        #expect(merged.name == "Oat Milk")
        #expect(merged.quantity == 3)
    }

    @Test func checkedStateTravelsWithWhoAndWhen() {
        let base = fields()
        let checkedAt = Date(timeIntervalSince1970: 1_700_000_000)
        let local = fields {
            $0.isChecked = true
            $0.checkedBy = "Xav"
            $0.checkedAt = checkedAt
        }
        let remote = fields { $0.notes = "semi-skimmed" }

        let merged = remote.merging(localEdits: local, since: base)
        #expect(merged.isChecked)
        #expect(merged.checkedBy == "Xav")
        #expect(merged.checkedAt == 1_700_000_000)
        #expect(merged.notes == "semi-skimmed")
    }

    @Test func patchContainsOnlyChangedColumns() {
        let base = fields()
        let edited = fields { $0.quantity = 2; $0.notes = nil; $0.estimatedPrice = 1.25 }

        let patch = edited.changes(since: base)
        #expect(Set(patch.keys) == ["quantity", "price"])
        #expect(patch["quantity"] as? Double == 2)
        #expect(patch["price"] as? Double == 1.25)
    }

    @Test func clearingAFieldSendsNull() {
        let base = fields { $0.notes = "2 pints" }
        let edited = fields { $0.notes = nil }
        #expect(edited.changes(since: base)["notes"] is NSNull)
    }

    @Test func checkingSendsAllThreeCheckColumns() {
        let base = fields()
        let edited = fields { $0.isChecked = true; $0.checkedBy = "Sam"; $0.checkedAt = Date() }
        let patch = edited.changes(since: base)
        #expect(patch["is_checked"] as? Bool == true)
        #expect(patch["checked_by"] as? String == "Sam")
        #expect(patch["checked_at"] is String)
    }

    @Test func subSecondTimestampDifferencesAreNotEdits() {
        let whole = Date(timeIntervalSince1970: 1_700_000_000)
        let a = fields { $0.isChecked = true; $0.checkedAt = whole }
        let b = fields { $0.isChecked = true; $0.checkedAt = whole.addingTimeInterval(0.4) }
        #expect(a == b)
        #expect(b.changes(since: a).isEmpty)
    }

    @Test func applyWritesMergedValuesToTheItem() {
        let item = ListItem(name: "Milk", category: .dairy)
        let target = fields { $0.name = "Butter"; $0.quantity = 2; $0.isChecked = true }
        target.apply(to: item)
        #expect(item.name == "Butter")
        #expect(item.quantity == 2)
        #expect(item.isChecked)
        #expect(SyncedItemFields(item) == target)
    }
}

@Suite struct MoneyTests {
    @Test func sumsArePennyExact() {
        #expect([0.1, 0.2].moneySum == 0.3)
        #expect(Array(repeating: 0.1, count: 10).moneySum == 1.0)
        #expect([19.99, 5.01, 0.35].moneySum == 25.35)
    }

    @Test func emptySumIsZero() {
        #expect([Double]().moneySum == 0)
    }

    @Test func roundsToCents() {
        #expect(2.499.roundedToCents == 2.5)
        #expect(3.14159.roundedToCents == 3.14)
    }
}

@Suite(.serialized) struct PendingItemDeleteTests {
    @Test func recordAndClear() {
        let id = UUID()
        PendingItemDelete.record(id)
        #expect(PendingItemDelete.recordedID == id)
        PendingItemDelete.clear()
        #expect(PendingItemDelete.recordedID == nil)
    }
}
