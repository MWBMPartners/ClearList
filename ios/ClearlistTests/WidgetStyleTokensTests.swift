import Testing
import Foundation
import SwiftUI
@testable import Clearlist

/// docs/widgets/DESIGN.md §3.5: the two widget list colours, pinned for the ten presets, plus the style mirror (W2).
@Suite struct WidgetStyleTokensTests {
    private let presets: [(name: String, hex: String, fill: (String, String), pastel: (String, String))] = [
        ("Teal", "#2DD4BF", ("#176E63", "#16524C"), ("#81E5D9", "#6CE1D2")),
        ("Coral", "#FF6B6B", ("#A24444", "#773536"), ("#FFA6A6", "#FF9797")),
        ("Emerald", "#34C759", ("#1D7032", "#1A542A"), ("#85DD9B", "#71D88B")),
        ("Blue", "#007AFF", ("#0058B8", "#054387"), ("#66AFFF", "#4DA2FF")),
        ("Indigo", "#5856D6", ("#3F3E9A", "#323172"), ("#9B9AE6", "#8A89E2")),
        ("Amber", "#FFCC00", ("#765E00", "#584707"), ("#FFE066", "#FFDB4D")),
        ("Rose", "#FF2D55", ("#B8203D", "#861C31"), ("#FF8199", "#FF6C88")),
        ("Violet", "#AF52DE", ("#7E3BA0", "#5E2F77"), ("#CF97EB", "#C786E8")),
        ("Orange", "#FF9500", ("#905300", "#6A4007"), ("#FFBF66", "#FFB54D")),
        ("Slate", "#636366", ("#474749", "#37373A"), ("#A1A1A3", "#929294")),
    ]

    @Test func widgetFillMatchesThePinnedTable() {
        for preset in presets {
            let fill = WidgetColorMaths.widgetFill(hex: preset.hex)
            #expect(fill.light == preset.fill.0, "\(preset.name) light")
            #expect(fill.dark == preset.fill.1, "\(preset.name) dark")
        }
    }

    @Test func pastelMatchesThePinnedTable() {
        for preset in presets {
            let pastel = WidgetColorMaths.pastel(hex: preset.hex)
            #expect(pastel.light == preset.pastel.0, "\(preset.name) light")
            #expect(pastel.dark == preset.pastel.1, "\(preset.name) dark")
        }
    }

    @Test func whiteReadsOnWidgetFillAtSixToOne() {
        for preset in presets {
            let light = WidgetColorMaths.widgetFill(hex: preset.hex).light
            #expect(AccentContrast.ratio(light, "#FFFFFF") >= 6.0, "\(preset.name)")
        }
    }

    @Test func pastelIsLightenedDarkEqualsSoftsDarkBase() {
        // §W6: the dark pastel is Soft's dark base (30% toward white).
        for preset in presets {
            let soft = ListColors.baseShades(RGB(hex: preset.hex), style: .soft)
            #expect(WidgetColorMaths.pastel(hex: preset.hex).dark == soft?.dark.hex, "\(preset.name)")
        }
    }

    @Test func listColorsExposeBothTokens() {
        for style in AppStyle.allCases {
            let colors = ListColors(hex: "#2DD4BF", style: style)
            _ = (colors.widgetFill, colors.pastel)
        }
    }

    @Test func styleMirrorRoundTripsAndIsUnscoped() {
        let original = AppGroupService.readWidgetStyleRaw()
        defer { if let original { AppGroupService.writeWidgetStyle(original) } }
        AppGroupService.writeWidgetStyle("ledger")
        #expect(AppGroupService.readWidgetStyleRaw() == "ledger")
        #expect(AppGroupService.writeWidgetStyle("ledger") == false, "an unchanged value is not rewritten")
        #expect(AppGroupService.writeWidgetStyle("soft") == true)
        #expect(AppGroupService.readWidgetStyleRaw() == "soft")
    }
}
