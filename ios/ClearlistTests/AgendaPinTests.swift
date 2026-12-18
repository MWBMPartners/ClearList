//
//  AgendaPinTests.swift
//  ClearlistTests
//
//  The stop agenda's sticky headers (docs/IOS_RECOMMENDED_CHANGES.md 1.47): the agenda is a plain stack, and a
//  section's header is moved where it's drawn (`AgendaSection`) by `AgendaPin.offset`. Rectangles are in the header's
//  own coordinates (its top at 0), as the geometry proxy gives them.
//

import CoreGraphics
import Testing
@testable import Clearlist

/// The visible area `scrolled` points below the header's place (negative: the header is that far down the screen).
private func visible(_ scrolled: CGFloat) -> CGRect { CGRect(x: 0, y: scrolled, width: 400, height: 600) }

/// A section `height` tall that starts with the header.
private func section(_ height: CGFloat) -> CGRect { CGRect(x: 0, y: 0, width: 400, height: height) }

struct AgendaPinTests {
    @Test func aHeaderBelowTheTopStaysInItsPlace() {
        #expect(AgendaPin.offset(header: 44, visible: visible(-120), section: section(500)) == 0)
        #expect(AgendaPin.offset(header: 44, visible: visible(0), section: section(500)) == 0)
    }

    @Test func aHeaderScrolledPastTheTopStaysAtTheTop() {
        #expect(AgendaPin.offset(header: 44, visible: visible(180), section: section(500)) == 180)
    }

    @Test func theNextSectionPushesTheHeaderOff() {
        // 470 points scrolled: only 30 of the section are left, so the header ends with it.
        #expect(AgendaPin.offset(header: 44, visible: visible(470), section: section(500)) == 456)
        #expect(AgendaPin.offset(header: 44, visible: visible(900), section: section(500)) == 456)
    }

    @Test func withoutAScrollViewOrSectionNothingMoves() {
        #expect(AgendaPin.offset(header: 44, visible: nil, section: section(500)) == 0)
        #expect(AgendaPin.offset(header: 44, visible: visible(180), section: nil) == 0)
    }
}
