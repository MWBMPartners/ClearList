//
//  UtilitiesShownFor.swift
//  Clearlist
//

import Foundation

/// What a screen shows that isn't its own and isn't announced to it: who is signed in, and the currency. A screen that is
/// left alone while nothing of its own changes (`.equatable()`) keeps one and compares it, so a change of either draws it again.
nonisolated struct ShownFor: Equatable, Sendable {
    let userID: String?
    let currency: String

    @MainActor static var now: ShownFor {
        ShownFor(userID: SupabaseManager.shared.currentUserId, currency: CurrencyFormat.currencyCode)
    }
}
