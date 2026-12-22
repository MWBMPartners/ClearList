//
//  CancelByButtonTests.swift
//  ClearlistTests
//
//  The cancel-by row offers no Add or Change on a view-only shared trip (V2 G1).
//

import Testing
@testable import Clearlist

@MainActor
struct CancelByButtonTests {
    @Test(arguments: [false, true]) func onlySomeoneWhoMayChangeTheTripIsOfferedTheButton(hasDate: Bool) {
        for role in ["viewer", "revoked", "something new", nil] {
            #expect(CancelByRow.button(hasDate: hasDate, canEdit: TripAccess(isShared: true, role: role).canEdit) == nil)
        }
        let offered = hasDate ? "Change Cancel-by Date" : "Add Cancel-by Date"
        let may = [TripAccess(isShared: false, role: nil)] + ["owner", "editor", "member"].map { TripAccess(isShared: true, role: $0) }
        for access in may {
            #expect(CancelByRow.button(hasDate: hasDate, canEdit: access.canEdit) == offered)
        }
    }
}
