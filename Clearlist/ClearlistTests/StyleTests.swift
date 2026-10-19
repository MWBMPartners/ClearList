//
//  StyleTests.swift
//  ClearlistTests
//
//  The five app styles: colour mixing, list colours, type, the bundled faces,
//  and the saved choice.
//

import Foundation
import SwiftUI
import Testing
#if canImport(UIKit)
import UIKit
#endif
@testable import Clearlist

@MainActor
@Suite struct StyleTests {

    @Test func hexColoursParseMixAndPrint() {
        let rose = RGB(hex: "#FF2D55")
        #expect(rose.hex == "#FF2D55")
        #expect(RGB(hex: "FF2D55") == rose)
        #expect(rose.mixed(with: .white, 1).hex == "#FFFFFF")
        #expect(rose.mixed(with: .black, 0).hex == "#FF2D55")
        #expect(RGB(hex: "#000000").mixed(with: .white, 0.5).hex == "#808080")
        // Anything unreadable is mid grey rather than a crash.
        #expect(RGB(hex: "not a colour").hex == "#808080")
        #expect(RGB(hex: "#12345").hex == "#808080")
    }

    @Test func everyStyleHasItsTheme() {
        for style in AppStyle.allCases {
            #expect(Theme.theme(for: style).style == style)
            #expect(!style.displayName.isEmpty && !style.summary.isEmpty)
        }
        #expect(Theme.native.usesSystemTabBar)
        #expect(AppStyle.allCases.filter { Theme.theme(for: $0).usesSystemTabBar } == [.native])
    }

    @Test func ledgerSetsTypeAStepLighter() {
        #expect(Theme.ledger.adjusted(.semibold) == .medium)
        #expect(Theme.ledger.adjusted(.bold) == .semibold)
        #expect(Theme.ledger.adjusted(.regular) == .regular)
        #expect(Theme.soft.adjusted(.bold) == .bold)
        #expect(Theme.compact.size(of: .body) < Theme.native.size(of: .body))
    }

    @Test func facesResolveByWeight() {
        #expect(FontFamily.plexSans.name(for: .light) == "IBMPlexSans-Light")
        #expect(FontFamily.plexSans.name(for: .bold) == "IBMPlexSans-SemiBold")
        #expect(FontFamily.manrope.name(for: .black) == "Manrope-Bold")
        #expect(FontFamily.jetBrainsMono.name(for: .semibold) == "JetBrainsMono-Medium")
        #expect(FontFamily.dmSans.name(for: .regular) == "DMSans-Regular")
    }

    #if canImport(UIKit)
    @Test func everyBundledFaceLoads() {
        AppFonts.register()
        let families: [FontFamily] = [.plexSans, .plexMono, .figtree, .dmSans, .manrope, .jetBrainsMono]
        let weights: [Font.Weight] = [.light, .regular, .medium, .semibold, .bold]
        for family in families {
            for weight in weights {
                let name = family.name(for: weight)
                #expect(UIFont(name: name, size: 12) != nil, "\(name) isn't in the app bundle")
            }
        }
    }
    #endif

    @Test func ledgerListColourIsItsButtonColour() {
        // A list-coloured button in Ledger takes the black/white button colours.
        #expect(ListColors(hex: "#FF2D55", style: .ledger).base == Theme.ledger.accent)
        #expect(ListColors(hex: "#FF2D55", style: .tint).base != Theme.tint.accent)
    }

    @Test func rowsInAGroupKnowTheirPlace() {
        #expect(RowPosition(index: 0, count: 1) == .only)
        #expect(RowPosition(index: 0, count: 3) == .first)
        #expect(RowPosition(index: 1, count: 3) == .middle)
        #expect(RowPosition(index: 2, count: 3) == .last)
    }

    @Test func compactAgesReadShort() {
        let now = Date(timeIntervalSince1970: 2_000_000_000)
        #expect(ItemRow<EmptyView>.shortAge(now.addingTimeInterval(-20), now: now) == "1m")
        #expect(ItemRow<EmptyView>.shortAge(now.addingTimeInterval(-51 * 60), now: now) == "51m")
        #expect(ItemRow<EmptyView>.shortAge(now.addingTimeInterval(-3 * 3600), now: now) == "3h")
        #expect(ItemRow<EmptyView>.shortAge(now.addingTimeInterval(-2 * 86_400), now: now) == "2d")
        #expect(ItemRow<EmptyView>.shortAge(now.addingTimeInterval(-15 * 86_400), now: now) == "2w")
        #expect(ItemRow<EmptyView>.shortAge(now.addingTimeInterval(60), now: now) == "1m")
    }

    @Test func theChosenStyleIsSaved() {
        let store = StyleStore.shared
        let original = store.style
        defer { store.style = original }
        store.style = .compact
        #expect(UserDefaults.standard.string(forKey: StyleStore.defaultsKey) == "compact")
        #expect(Theme.current.style == .compact)
        store.style = .ledger
        #expect(UserDefaults.standard.string(forKey: StyleStore.defaultsKey) == "ledger")
    }
}

@MainActor
@Suite struct ListIconTests {
    @Test func emojiMapToTheirIconsElseTheListsType() {
        #expect(ListIcon.symbol(for: "🛒", type: .general) == "cart")
        #expect(ListIcon.symbol(for: "❤️", type: .todo) == "heart")   // with the variation selector
        #expect(ListIcon.symbol(for: "❤", type: .todo) == "heart")
        #expect(ListIcon.symbol(for: "🧳", type: .general) == "suitcase")
        #expect(ListIcon.symbol(for: "🦄", type: .packing) == "suitcase")
        #expect(ListIcon.symbol(for: "", type: .gift) == "gift")
        #expect(ListIcon.symbol(for: "🦄", type: .general) == "list.bullet")
    }

    #if canImport(UIKit)
    @Test func everyIconExists() {
        let names = Set(ListIcon.byEmoji.values).union(ListType.allCases.map(ListIcon.fallback))
        for name in names {
            #expect(UIImage(systemName: name) != nil, "No SF Symbol named \(name)")
        }
    }
    #endif
}
