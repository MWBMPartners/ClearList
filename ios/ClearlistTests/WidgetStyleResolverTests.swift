import Testing
import Foundation
@testable import Clearlist

/// docs/widgets/DESIGN.md W3, W4: the one rule that decides how a widget draws in each rendering context.
@Suite struct WidgetStyleResolverTests {
    private let home = WidgetStyleResolver.Context()
    private let tinted = WidgetStyleResolver.Context(isFullColor: false)
    private let standByNoBackground = WidgetStyleResolver.Context(showsContainerBackground: false)
    private let accessory = WidgetStyleResolver.Context(isFullColor: false, isAccessory: true)

    @Test func matchAppFollowsTheMirroredStyle() {
        for style in AppStyle.allCases {
            let look = WidgetStyleResolver.look(option: .matchApp, appStyleRaw: style.rawValue, context: home)
            #expect(look.style == style)
        }
    }

    @Test func anUnknownOrMissingMirrorIsNative() {
        #expect(WidgetStyleResolver.look(option: .matchApp, appStyleRaw: nil, context: home).style == .native)
        #expect(WidgetStyleResolver.look(option: .matchApp, appStyleRaw: "neon", context: home).style == .native)
        #expect(WidgetStyleResolver.appStyle(raw: "") == .native)
    }

    @Test func aFixedStyleIgnoresTheApp() {
        let cases: [(WidgetStyleChoice, AppStyle)] = [(.native, .native), (.ledger, .ledger), (.tint, .tint),
                                                       (.soft, .soft), (.compact, .compact)]
        for (option, expected) in cases {
            #expect(WidgetStyleResolver.look(option: option, appStyleRaw: "soft", context: home).style == expected)
        }
    }

    @Test func fillsOnlyInFullColourWithTheBackground() {
        #expect(WidgetStyleResolver.look(option: .tint, appStyleRaw: nil, context: home).fills)
        #expect(!WidgetStyleResolver.look(option: .tint, appStyleRaw: nil, context: tinted).fills)
        #expect(!WidgetStyleResolver.look(option: .tint, appStyleRaw: nil, context: standByNoBackground).fills)
        #expect(!WidgetStyleResolver.look(option: .tint, appStyleRaw: nil, context: accessory).fills)
        // Accessory families never fill, even if the rendering mode were full colour.
        let odd = WidgetStyleResolver.Context(isFullColor: true, showsContainerBackground: true, isAccessory: true)
        #expect(!WidgetStyleResolver.look(option: .soft, appStyleRaw: nil, context: odd).fills)
    }

    @Test func accessoryFamiliesUseTheSystemFont() {
        #expect(WidgetStyleResolver.look(option: .ledger, appStyleRaw: nil, context: accessory).typeface == .system)
        #expect(WidgetStyleResolver.look(option: .ledger, appStyleRaw: nil, context: home).typeface == .bundled)
        #expect(WidgetStyleResolver.look(option: .ledger, appStyleRaw: nil, context: tinted).typeface == .bundled)
    }

    @Test func styleChoicesMatchTheAppEnumsRawValues() {
        #expect(WidgetStyleChoice.allCases.map(\.rawValue) == ["matchApp", "native", "ledger", "tint", "soft", "compact"])
    }
}
