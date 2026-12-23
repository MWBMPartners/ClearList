//
//  StyleTests.swift
//  ClearlistTests
//
//  The five app styles: colour mixing, list colours, type, the bundled faces,
//  and the saved choice.
//

import Foundation
import SwiftUI
import SwiftData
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

    /// Text on a filled list colour (`ListColors.onBase`): white where it reads, else black, so every preset reaches
    /// WCAG AA's 4.5:1 in every style and mode. White alone was 2.4–4.4:1 on light colours.
    @Test func textOnAListColourReads() throws {
        for preset in AppTheme.presetColors {
            for style in AppStyle.allCases where style != .ledger {
                let shades = try #require(ListColors.baseShades(RGB(hex: preset.hex), style: style))
                for shade in [shades.light, shades.dark] {
                    #expect(shade.textOnFill.contrast(with: shade) >= 4.5, "\(preset.label) \(style) \(shade.hex)")
                }
            }
        }
        #expect(ListColors.baseShades(RGB(hex: "#2DD4BF"), style: .ledger) == nil)
        #expect(RGB(hex: "#2DD4BF").textOnFill == .black)
        #expect(RGB(hex: "#0F766E").textOnFill == .white)
        #expect(abs(RGB.black.contrast(with: .white) - 21) < 0.01)
    }

    /// The main button's label reads on its fill in every style, light and dark.
    @Test func theMainButtonsLabelReads() {
        for theme in [Theme.native, .ledger, .tint, .soft, .compact] {
            for scheme in [ColorScheme.light, .dark] {
                var environment = EnvironmentValues()
                environment.colorScheme = scheme
                func luminance(_ color: Color) -> Double {
                    let c = color.resolve(in: environment)
                    return 0.2126 * Double(c.linearRed) + 0.7152 * Double(c.linearGreen) + 0.0722 * Double(c.linearBlue)
                }
                let fill = luminance(theme.accentFill), ink = luminance(theme.onAccentFill)
                let contrast = (max(fill, ink) + 0.05) / (min(fill, ink) + 0.05)
                #expect(contrast >= 4.5, "\(theme.style) \(scheme): \(contrast)")
            }
        }
    }

    /// A switch that is on shows its knob, which Apple paints white, and shows against the card it is on: in every style, and in every list colour
    /// an item's page gives its switches.
    @Test func aSwitchThatIsOnShowsItsKnob() {
        for theme in [Theme.native, .ledger, .tint, .soft, .compact] {
            for scheme in [ColorScheme.light, .dark] {
                var environment = EnvironmentValues()
                environment.colorScheme = scheme
                func luminance(_ color: Color) -> Double {
                    let c = color.resolve(in: environment)
                    return 0.2126 * Double(c.linearRed) + 0.7152 * Double(c.linearGreen) + 0.0722 * Double(c.linearBlue)
                }
                let card = luminance(theme.surface)
                let lists = AppTheme.presetColors.map { ($0.label, ListColors(hex: $0.hex, style: theme.style).base) }
                for (name, color) in [("accent", theme.accent)] + lists {
                    let track = luminance(color.underWhiteKnob)
                    #expect(1.05 / (track + 0.05) >= 3, "\(theme.style) \(scheme) \(name): the knob, \(1.05 / (track + 0.05))")
                    guard name == "accent" else { continue }
                    let onCard = (max(track, card) + 0.05) / (min(track, card) + 0.05)
                    #expect(onCard >= 3, "\(theme.style) \(scheme): the card, \(onCard)")
                }
            }
        }
        // One that shows it already is left alone.
        let black = Color.black.underWhiteKnob.resolve(in: EnvironmentValues())
        #expect([black.red, black.green, black.blue, black.opacity] == [0, 0, 0, 1])
    }

    /// Each page with a switch sets the switches' look itself: a sheet doesn't always take it from the page that opened it.
    @Test func everyPageWithASwitchSetsItsLook() throws {
        // Shown inside another file's page, or in a menu, where a toggle is a ticked item.
        let parts: Set = ["ViewsComponentsListAlertsSection.swift", "ViewsInboxItemReview.swift", "ViewsInboxLearned.swift",
                          "ViewsInboxSettingsSection.swift", "ViewsPlanDetailsSection.swift", "ViewsListDetailsMenu.swift",
                          "ViewsTripRootView.swift"]
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "Clearlist")
        var pages = 0
        for file in try FileManager.default.contentsOfDirectory(at: app, includingPropertiesForKeys: nil)
        where file.lastPathComponent.hasPrefix("Views") && !parts.contains(file.lastPathComponent) {
            let source = try String(contentsOf: file, encoding: .utf8)
            guard source.contains(/\bToggle[({]/) else { continue }
            pages += 1
            #expect(source.contains(/\.(styledList|styledCanvas|appStyled|styledSwitches)\(/), "\(file.lastPathComponent)")
        }
        #expect(pages > 20, "The pages were read")
    }

    /// Every stepper takes one text level (`styledStepper`), or its stopped − vanishes into the track.
    @Test func everyStepperTakesTheStylesLook() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "Clearlist")
        var steppers = 0
        for file in try FileManager.default.contentsOfDirectory(at: app, includingPropertiesForKeys: nil)
        where file.lastPathComponent.hasPrefix("Views") && file.pathExtension == "swift" {
            let source = try String(contentsOf: file, encoding: .utf8)
            let found = source.matches(of: /\bStepper\(/).count
            steppers += found
            #expect(source.matches(of: /\.styledStepper\(\)/).count == found, "\(file.lastPathComponent)")
        }
        #expect(steppers > 10, "The pages were read")
    }

    /// Every form sits on the style's canvas, and no page uses the app's own purple in place of the style's accent.
    @Test func everyFormIsOnTheStyle() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "Clearlist")
        var forms = 0
        for file in try FileManager.default.contentsOfDirectory(at: app, includingPropertiesForKeys: nil)
        where file.lastPathComponent.hasPrefix("Views") && file.pathExtension == "swift" {
            let source = try String(contentsOf: file, encoding: .utf8)
            let found = source.matches(of: /\bForm \{\n/).count
            forms += found
            #expect(source.matches(of: /\.styledList\(\)/).count >= found, "\(file.lastPathComponent)")
            #expect(!source.contains("Color.accentColor"), "\(file.lastPathComponent)")
        }
        #expect(forms > 20, "The pages were read")
    }

    /// Apple's prominent button writes white on any fill, so on a near-white dark accent it was a blank pill: every one is a
    /// `prominentButton()`, or sets the ink for its own colour in the same run of modifiers.
    @Test func noMainButtonLeavesItsInkToApple() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "Clearlist")
        let files = try FileManager.default.contentsOfDirectory(at: app, includingPropertiesForKeys: nil).filter { $0.pathExtension == "swift" }
        #expect(files.count > 100)
        for file in files where file.lastPathComponent != "UtilitiesStyle.swift" {
            let lines = try String(contentsOf: file, encoding: .utf8).components(separatedBy: "\n").map { $0.trimmingCharacters(in: .whitespaces) }
            for (index, line) in lines.enumerated() where line.contains(".borderedProminent") && !line.hasPrefix("//") {
                let run = [line] + lines[(index + 1)...].prefix { $0.hasPrefix(".") }
                #expect(run.contains { $0.contains(".foregroundStyle(") }, "\(file.lastPathComponent):\(index + 1): use prominentButton()")
            }
        }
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
        #expect(ListIcon.symbol(for: "🦄", type: .general) == "list.bullet.clipboard")
    }

    #if canImport(UIKit)
    @Test func everyIconExists() {
        let names = Set(ListIcon.byEmoji.values).union(ListType.allCases.map(ListIcon.fallback))
            .union(ListKind.all.map(\.symbol))
        for name in names {
            #expect(UIImage(systemName: name) != nil, "No SF Symbol named \(name)")
        }
    }
    #endif
}

@MainActor
@Suite struct ItemEmojiTests {
    private func context() throws -> (ModelContainer, ModelContext) {
        let container = try ModelContainer(for: ClearList.self, CustomEmojiMapping.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        return (container, container.mainContext)
    }

    @Test func newItemsGetOnlyAnEmojiTheUserChose() throws {
        let (container, context) = try context()
        defer { RememberedEmoji.shared.reload(from: context); _ = container }
        #expect(CustomEmojiService.listItemStyle("Milk", in: context) == ("", .dairy))
        CustomEmojiService.saveMapping(itemName: "Milk", emoji: "🐄", in: context)
        #expect(CustomEmojiService.listItemStyle(" milk ", in: context) == ("🐄", .dairy))
        #expect(CustomEmojiService.listItemStyle("Milk", category: .frozen, in: context) == ("🐄", .frozen))
        CustomEmojiService.removeMapping(itemName: "MILK", in: context)
        #expect(CustomEmojiService.listItemStyle("Milk", in: context).emoji.isEmpty)
        #expect(ListItem(name: "Bread").emoji.isEmpty)
    }

    @Test func emojiTheAppAddedByItselfAreHidden() {
        let none: [String: String] = [:]
        let catalogMilk = EmojiMatchingService.bestMatch(for: "milk")?.emoji ?? ""
        #expect(ItemEmoji.shown("", name: "Milk", remembered: none) == nil)
        #expect(ItemEmoji.shown("📦", name: "Zzqx", remembered: none) == nil)
        #expect(ItemEmoji.shown(catalogMilk, name: "Milk", remembered: none) == nil)
        // Someone's own pick shows, even when it's the catalog's emoji.
        #expect(ItemEmoji.shown("🐄", name: "Milk", remembered: none) == "🐄")
        #expect(ItemEmoji.shown(catalogMilk, name: "Milk", remembered: ["milk": catalogMilk]) == catalogMilk)
    }

    #if canImport(UIKit)
    @Test func theEmojiKeyboardTakesEmojiNotLetters() {
        #expect(Character("😀").isEmoji)
        #expect(Character("❤️").isEmoji)
        #expect(Character("👍🏽").isEmoji)
        #expect(Character("👨‍👩‍👧").isEmoji)
        #expect(!Character("a").isEmoji)
        #expect(!Character("1").isEmoji)
    }
    #endif
}

@MainActor
@Suite struct ListKindTests {
    @Test func everyKindIsDistinct() {
        let kinds = ListKind.all
        #expect(Set(kinds.map(\.id)).count == kinds.count)
        #expect(Set(kinds.map { ListIcon.normalized($0.emoji) }).count == kinds.count)
        #expect(Set(kinds.map(\.symbol)).count == kinds.count)
        for kind in kinds {
            #expect(ListKind.matching(emoji: kind.emoji) == kind, "\(kind.name)")
            #expect(ListIcon.symbol(for: kind.emoji, type: .general) == kind.symbol)
            #expect(AppTheme.presetColors.contains { $0.hex == kind.colorHex }, "\(kind.name)")
        }
        for type in ListType.allCases { #expect(ListKind.standard(for: type).type == type) }
    }

    @Test func aListsNameSuggestsItsKind() {
        #expect(ListKind.suggested(forName: "Sam & Alex's Wedding")?.id == "wedding")
        #expect(ListKind.suggested(forName: "Grandad's funeral")?.id == "funeral")
        #expect(ListKind.suggested(forName: "Things to do with the LOML")?.id == "activities")
        #expect(ListKind.suggested(forName: "Friday dinner party")?.id == "dinner")
        #expect(ListKind.suggested(forName: "Leo's 5th birthday party")?.id == "birthday")
        #expect(ListKind.suggested(forName: "Weekly shop")?.id == "groceries")
        #expect(ListKind.suggested(forName: "Christmas presents")?.id == "christmas")
        #expect(ListKind.suggested(forName: "Errands")?.id == "todo")
        // Whole words only: "cart" isn't "car", "pack" isn't in "backpack".
        #expect(ListKind.suggested(forName: "Scarf") == nil)
        #expect(ListKind.suggested(forName: "Backpacking gear") == nil)
        #expect(ListKind.suggested(forName: "") == nil)
    }
}

@MainActor
@Suite struct QuickAddTests {
    @Test func compactQuickAddAddsLikeTheAddBar() throws {
        let container = try ModelContainer(for: ClearList.self, CustomEmojiMapping.self, PurchaseHistory.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = container.mainContext
        defer { RememberedEmoji.shared.reload(from: context) }
        let list = ClearList(name: "Shop", emoji: "🛒", listType: .grocery, accentColorHex: "#34C759")
        context.insert(list)
        CustomEmojiService.saveMapping(itemName: "Cake", emoji: "🎂", in: context)

        let cake = try #require(ListDetailView.addItem(named: "  Cake ", to: list, smartSuggestions: false, in: context))
        #expect(cake.name == "Cake" && cake.emoji == "🎂" && cake.list === list)
        let milk = try #require(ListDetailView.addItem(named: "Milk", to: list, smartSuggestions: false, in: context))
        #expect(milk.emoji.isEmpty && milk.category == .dairy)
        #expect(milk.sortOrder > cake.sortOrder)
        #expect(ListDetailView.addItem(named: "   ", to: list, smartSuggestions: false, in: context) == nil)

        list.isSharedRemotely = true
        list.shareRole = "viewer"
        #expect(ListDetailView.addItem(named: "Eggs", to: list, smartSuggestions: false, in: context) == nil)
        #expect(list.items.count == 2)
    }

    /// F3 §1: "2 milk" in the quick add is milk, 2 of them; a to-do list keeps the number in the name.
    @Test func compactQuickAddReadsATypedAmount() throws {
        let container = try ModelContainer(for: ClearList.self, CustomEmojiMapping.self, PurchaseHistory.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = container.mainContext
        defer { RememberedEmoji.shared.reload(from: context) }
        let shop = ClearList(name: "Shop", emoji: "🛒", listType: .grocery, accentColorHex: "#34C759")
        let jobs = ClearList(name: "Jobs", emoji: "✅", listType: .todo, accentColorHex: "#007AFF")
        context.insert(shop)
        context.insert(jobs)

        let milk = try #require(ListDetailView.addItem(named: "2 milk", to: shop, smartSuggestions: false, in: context))
        #expect(milk.name == "milk" && milk.quantity == 2 && milk.unit == "each" && milk.category == .dairy)
        let mince = try #require(ListDetailView.addItem(named: "500g mince", to: shop, smartSuggestions: false, in: context))
        #expect(mince.name == "mince" && mince.quantity == 500 && mince.unit == "g")
        let washing = try #require(ListDetailView.addItem(named: "2 loads of washing", to: jobs, smartSuggestions: false,
                                                          in: context))
        #expect(washing.name == "2 loads of washing" && washing.quantity == 1 && washing.unit == "each")
    }
}
