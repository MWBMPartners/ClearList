//
//  ItemIconTests.swift
//  ClearlistTests
//
//  The items' pictures: every drawing in item-icons.txt can be read, and a name leads to the picture it should. The names
//  are the cases Android runs too (supabase/tests/item-icon-vectors.json).
//

import Foundation
import SwiftUI
import Testing
@testable import Clearlist

@MainActor
@Suite struct ItemIconTests {
    private static let lines = (Bundle.main.url(forResource: "item-icons", withExtension: "txt")
        .flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "").split(separator: "\n")
        .map { $0.split(separator: "|", maxSplits: 2, omittingEmptySubsequences: false).map(String.init) }

    /// Android has its own copy: a change goes into both.
    @Test func androidHasTheSameFile() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../..")
        let files = ["ios/Clearlist/item-icons.txt", "android/core/designsystem/src/main/assets/item-icons.txt"]
        let copies = try files.map { try Data(contentsOf: root.appendingPathComponent($0).standardizedFileURL) }
        #expect(copies[0] == copies[1])
    }

    @Test func everyDrawingCanBeReadAndStaysOnItsSquare() {
        #expect(Self.lines.count > 3_500)
        for line in Self.lines {
            guard line.count == 3, let paths = Optional(line[2].split(separator: "|", omittingEmptySubsequences: false)), paths.count == 4 else {
                Issue.record("\(line.first ?? "")"); continue
            }
            #expect(ItemIcon(drawing: line[2]) != nil && line[2] != "|||", "\(line[0])")
            for path in paths where !path.isEmpty {
                let bounds = Path(svg: path)?.boundingRect ?? .null
                #expect(CGRect(x: -0.1, y: -0.1, width: 48.2, height: 48.2).contains(bounds), "\(line[0]): \(bounds)")
            }
        }
    }

    /// One phrase leads to one picture, and only the stand-ins have none.
    @Test func everyPhraseIsReadyToLookUpAndUsedOnce() {
        #expect(Set(Self.lines.map { $0[0] }).count == Self.lines.count)
        let phrases = Self.lines.flatMap { $0[1].split(separator: ",") }
        #expect(Set(phrases).count == phrases.count)
        #expect(phrases.allSatisfy { !$0.isEmpty && $0.allSatisfy { $0.isASCII && ($0.isLowercase || $0.isNumber || $0 == " " || $0 == "*" || $0 == "?") } })
        #expect(Self.lines.filter { $0[1].isEmpty }.map { $0[0] }.allSatisfy { $0.hasSuffix(" Aisle") || $0 == "Anything" })
    }

    @Test func aNameLeadsToItsPicture() throws {
        struct File: Decodable { struct Case: Decodable { var name: String, job: Bool, icon: String? }; var cases: [Case] }
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../supabase/tests/item-icon-vectors.json")
        let cases = try JSONDecoder().decode(File.self, from: Data(contentsOf: url.standardizedFileURL)).cases
        #expect(cases.count >= 300)
        for item in cases {
            #expect(ItemIcons.library.match(item.name, job: item.job)?.name == item.icon, "\(item.name)")
        }
    }

    @Test func everyItemHasAPicture() {
        for type in ListType.allCases {
            for aisle in AisleCategory.allCases { #expect(ItemIcons.icon(for: "Zzqx", aisle: aisle, on: type) != nil, "\(type) \(aisle)") }
        }
        #expect(ItemIcons.icon(for: "Buy some milk", aisle: .other, on: .general) == ItemIcons.icon(for: "Milk", aisle: .dairy, on: .grocery))
        #expect(ItemIcons.library.match("Clean the oven", job: true)?.name == "Clean Oven")
        #expect(ItemIcons.library.match("Clean the oven")?.name != "Clean Oven")
    }

    /// The thing says more than booking or ordering it does; those show where it has no picture.
    @Test func aJobShowsItsThingBeforeItsBeginning() {
        let library = ItemIcons.library
        #expect(library.match("Order a cake for Nan", job: true)?.name == library.match("Cake")?.name)
        #expect(library.match("Order the zzqx", job: true)?.name == library.match("Order", job: true)?.name)
        #expect(library.match("Call Sam about the cake", job: true)?.name == "Phone Call")
    }

    /// Settings ▸ Appearance ▸ Pictures Next to Items: off, not even an emoji someone chose.
    @Test func turnedOffNothingHasOne() {
        let setting = ItemPictureSetting.shared, was = setting.isOn
        defer { setting.isOn = was }
        setting.isOn = true
        #expect(ItemPicture.shown("Zzqx", emoji: "🐙")?.emoji == "🐙")
        // With no item behind the name, the emoji the person saved for it.
        RememberedEmoji.shared.set("🐙", for: "zzqx")
        #expect(ItemPicture.shown("Zzqx")?.emoji == "🐙")
        RememberedEmoji.shared.set(nil, for: "zzqx")
        #expect(ItemPicture.shown("Zzqx")?.emoji == nil)
        // Other tests save an emoji for milk.
        RememberedEmoji.shared.set(nil, for: "milk")
        #expect(ItemPicture.shown("Milk")?.icon != nil)
        setting.isOn = false
        #expect(ItemPicture.shown("Zzqx", emoji: "🐙") == nil && ItemPicture.shown("Milk") == nil)
        #expect(UserDefaults.standard.object(forKey: ItemPictureSetting.key) as? Bool == false)
    }

    @Test func pathsAreReadAsSVGWritesThem() throws {
        func box(_ svg: String) -> CGRect? { Path(svg: svg)?.boundingRect.integral }
        #expect(box("M10 10h5v5H10Z") == CGRect(x: 10, y: 10, width: 5, height: 5))
        // Numbers run together, relative lines after m, a move after a close starts from where the shape began.
        #expect(box("m3-2.5.5.5 2 2zm1 1l4 4") == box("M3-2.5 3.5-2 5.5 0ZM4-1.5 8 2.5"))
        // Two half circles, either way round.
        for sweep in [0, 1] {
            let circle = try #require(Path(svg: "M4 24a20 20 0 1 \(sweep) 40 0a20 20 0 1 \(sweep)-40 0Z")?.boundingRect)
            #expect(abs(circle.minY - 4) < 0.1 && abs(circle.maxY - 44) < 0.1 && abs(circle.width - 40) < 0.1)
        }
        // Radii too small for their ends grow to reach them.
        let grown = try #require(Path(svg: "M4 24A1 1 0 0 1 44 24")?.boundingRect)
        #expect(abs(grown.height - 20) < 0.1)
        for broken in ["10 10", "M10", "M1 2 3", "M1 2 X"] { #expect(Path(svg: broken) == nil, "\(broken)") }
        #expect(Path(svg: "")?.isEmpty == true)
    }

    /// The Watch shows names only, and its payload is tight.
    @Test func drawingsGoToWidgetsAndNotToTheWatch() throws {
        var list = WidgetListSnapshot.sampleData
        list.items[0].drawing = "M1 1H2|||"
        let back = try JSONDecoder().decode(WidgetListSnapshot.self, from: JSONEncoder().encode(list))
        #expect(back.items.map(\.drawing) == list.items.map(\.drawing))
        #expect(WatchPayload.candidates([list], groceryListID: list.id).allSatisfy { $0.allSatisfy { $0.items.allSatisfy { $0.drawing == nil } } })
    }

    /// A widget has no item-icons.txt, so its samples carry copies.
    @Test func theWidgetsSamplesShowWhatTheAppWould() {
        let shopping = Set(WidgetListSnapshot.sampleData.items.map(\.name))
        for (name, drawing) in WidgetItemSnapshot.sampleDrawings {
            #expect(ItemIcons.icon(for: name, aisle: .other, on: shopping.contains(name) ? .grocery : .todo)?.drawing == drawing, "\(name)")
        }
        #expect(WidgetListSnapshot.sampleData.items.allSatisfy { $0.drawing != nil })
    }
}
