//
//  VerticalBarsTests.swift
//  ClearlistTests
//
//  Bars down the side (iPhone Duo): where each style's own tab bar and header
//  buttons go, and where a rail's buttons start beside Apple's strip.
//

import CoreGraphics
import SwiftUI
import Testing
@testable import Clearlist

@MainActor
@Suite struct VerticalBarsTests {

    private static let customStyles: [AppStyle] = [.ledger, .tint, .soft, .compact]

    // MARK: Placement

    @Test func nativeAlwaysUsesTheSystemsBars() {
        for edge in [nil, HorizontalEdge.leading, .trailing] {
            #expect(StyleBarPlacement.resolve(style: .native, verticalEdge: edge) == .system)
        }
    }

    @Test func customStylesKeepTheBottomBarWhileBarsRunAcross() {
        for style in Self.customStyles {
            #expect(StyleBarPlacement.resolve(style: style, verticalEdge: nil) == .bottom)
            #expect(StyleBarPlacement.resolve(style: style, verticalEdge: nil).railEdge == nil)
        }
    }

    @Test func customStylesStandARailOnTheSystemsEdge() {
        for style in Self.customStyles {
            #expect(StyleBarPlacement.resolve(style: style, verticalEdge: .trailing) == .rail(.trailing))
            #expect(StyleBarPlacement.resolve(style: style, verticalEdge: .leading) == .rail(.leading))
            #expect(StyleBarPlacement.resolve(style: style, verticalEdge: .leading).railEdge == .leading)
        }
        #expect(StyleBarPlacement.system.railEdge == nil)
    }

    /// Lists fills a folded Duo (its bars stand down the side), but beside an
    /// open list it is a sidebar, whose bars the system keeps horizontal.
    @Test func listsColumnTakesTheEdgeOnlyWhenItFillsTheScreen() {
        #expect(StyleBarPlacement.listsColumn(style: .soft, sceneEdge: .trailing, sideBySide: false) == .rail(.trailing))
        #expect(StyleBarPlacement.listsColumn(style: .soft, sceneEdge: .trailing, sideBySide: true) == .bottom)
        #expect(StyleBarPlacement.listsColumn(style: .soft, sceneEdge: nil, sideBySide: false) == .bottom)
        #expect(StyleBarPlacement.listsColumn(style: .soft, sceneEdge: nil, sideBySide: true) == .bottom)
        #expect(StyleBarPlacement.listsColumn(style: .native, sceneEdge: .trailing, sideBySide: false) == .system)
    }

    /// The tab switch leaves Lists' column for the open list's rail only beside
    /// a list with the bars down the side; never in Native, whose tab bar the
    /// system moves itself.
    @Test func tabsMoveToTheListsRailOnlyBesideAListWithSideBars() {
        for style in Self.customStyles {
            #expect(StyleBarPlacement.tabsInDetailRail(style: style, sceneEdge: .trailing, sideBySide: true))
            #expect(StyleBarPlacement.tabsInDetailRail(style: style, sceneEdge: .leading, sideBySide: true))
            #expect(!StyleBarPlacement.tabsInDetailRail(style: style, sceneEdge: .trailing, sideBySide: false))
            #expect(!StyleBarPlacement.tabsInDetailRail(style: style, sceneEdge: nil, sideBySide: true))
        }
        #expect(!StyleBarPlacement.tabsInDetailRail(style: .native, sceneEdge: .trailing, sideBySide: true))
    }

    /// Wherever the tab bar leaves Lists' column, a rail somewhere takes it:
    /// Lists' own rail (Lists fills the screen) or the list's (beside it).
    @Test func theTabSwitchIsNeverLost() {
        for style in Self.customStyles {
            for edge in [nil, HorizontalEdge.leading, .trailing] {
                for sideBySide in [false, true] {
                    let lists = StyleBarPlacement.listsColumn(style: style, sceneEdge: edge, sideBySide: sideBySide)
                    let inDetail = StyleBarPlacement.tabsInDetailRail(style: style, sceneEdge: edge, sideBySide: sideBySide)
                    let places = [lists == .bottom && !inDetail, lists.railEdge != nil, inDetail].filter { $0 }
                    #expect(places.count == 1, "\(style) \(String(describing: edge)) side by side: \(sideBySide)")
                }
            }
        }
    }

    // MARK: Rail header

    /// The folded Duo's outer display, as the system reports it to a 60 pt rail
    /// just inside its 84 pt strip: the camera and the status bar reserved at
    /// the top of the strip, 82 pt of navigation bar above the rail.
    @Test func railButtonsStartLevelWithTheStripsFirstItem() {
        let rail = CGSize(width: 60, height: 562)
        let camera = CGRect(x: 77, y: -52, width: 37, height: 37)
        let statusBar = CGRect(x: 60, y: -82, width: 84, height: 174)
        #expect(RailLayout.headerTop(occlusions: [camera, statusBar], railSize: rail, edge: .trailing) == 92)
    }

    @Test func nothingReservedBesideTheRailLeavesItsButtonsAtTheTop() {
        let rail = CGSize(width: 60, height: 562)
        #expect(RailLayout.headerTop(occlusions: [], railSize: rail, edge: .trailing) == 0)
        // Above the rail only (the camera of a display whose bars run across).
        let above = CGRect(x: 70, y: -60, width: 37, height: 37)
        #expect(RailLayout.headerTop(occlusions: [above], railSize: rail, edge: .trailing) == 0)
    }

    @Test func regionsOnTheFarSideOfTheRailDontCount() {
        let rail = CGSize(width: 60, height: 562)
        // The strip is trailing; a camera over the content on the leading side moves nothing.
        let farSide = CGRect(x: -300, y: 0, width: 58, height: 120)
        #expect(RailLayout.headerTop(occlusions: [farSide], railSize: rail, edge: .trailing) == 0)
        // Mirrored: a leading rail reads the strip beyond its leading edge.
        let leadingStrip = CGRect(x: -84, y: -82, width: 84, height: 174)
        #expect(RailLayout.headerTop(occlusions: [leadingStrip], railSize: rail, edge: .leading) == 92)
        #expect(RailLayout.headerTop(occlusions: [leadingStrip], railSize: rail, edge: .trailing) == 0)
    }

    @Test func aTallReservationStopsHalfWayDownTheRail() {
        let rail = CGSize(width: 60, height: 300)
        let tall = CGRect(x: 60, y: 0, width: 84, height: 280)
        #expect(RailLayout.headerTop(occlusions: [tall], railSize: rail, edge: .trailing) == 150)
    }
}
