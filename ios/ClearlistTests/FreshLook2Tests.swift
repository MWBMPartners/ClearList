//
//  FreshLook2Tests.swift
//  ClearlistTests
//
//  Fresh look, pass 2 (lists, shopping, receipts, analytics): the words and the contrast the fixes
//  settled on. Android: FreshLook2Test.kt.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct FreshLook2Tests {
    /// FL2-S11: the Nutri-Score bar in words, every share, A to E.
    @Test func theNutriScoreBarIsSpokenWithEveryShare() {
        let spoken = AnalyticsView.nutriScoreSpoken([.a: 4, .b: 3, .c: 2, .e: 1])
        #expect(spoken == "A 40%, B 30%, C 20%, E 10%")
        #expect(AnalyticsView.nutriScoreSpoken([.d: 1]) == "D 100%")
        #expect(AnalyticsView.nutriScoreSpoken([:]) == "")
        // As the bar does: a score it doesn't draw still counts in the whole.
        #expect(AnalyticsView.nutriScoreSpoken([.a: 1, .unknown: 1]) == "A 50%")
    }

    /// FL2-S5: the barcode error points at what the person can do.
    @Test func aMissingProductSaysToAddItByName() {
        #expect(BarcodeScanError.productNotFound.errorDescription == "Product not found. Try adding it by name instead.")
    }
}
