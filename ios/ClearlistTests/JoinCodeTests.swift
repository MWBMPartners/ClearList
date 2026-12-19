//
//  JoinCodeTests.swift
//  ClearlistTests
//
//  "Code for a Watch" (docs/widgets/DESIGN.md §8.6; API_CONTRACT §3.43): how the share sheet reads the answer of
//  `clearlist_create_join_code`, and that the server's switch being off is handled quietly.
//

import Foundation
import Testing
@testable import Clearlist

@Suite struct JoinCodeTests {
    private func parse(_ status: Int, _ json: String) -> JoinCodeReply {
        JoinCodeReply.parse(status: status, data: Data(json.utf8))
    }

    @Test func aCodeComesWithItsExpiry() {
        let reply = parse(200, #"{"code":"ABCDE-FGHJK","expiresAt":"2026-12-20T10:15:00Z"}"#)
        guard case .code(let code) = reply else { Issue.record("expected a code, got \(reply)"); return }
        #expect(code.code == "ABCDE-FGHJK")
        #expect(code.expiresAt == Date(timeIntervalSince1970: 1_766_225_700))
    }

    @Test func malformedCodesAreFailures() {
        for code in ["ABCDEFGHJK", "ABCDE-FGHJ", "ABCDE-FGHJL", "abcde-fghjk", "ABCDE-FGHJKM", "ABCDE-FGHIK"] {
            #expect(parse(200, #"{"code":"\#(code)","expiresAt":"2026-12-20T10:15:00Z"}"#) == .failed, "\(code)")
        }
        #expect(parse(200, #"{"code":"ABCDE-FGHJK"}"#) == .failed)
        #expect(parse(200, "not json") == .failed)
    }

    @Test func theSwitchBeingOffIsMatchedOnTheErrorCodeNotTheStatus() {
        for status in [400, 403, 404, 500] {
            #expect(parse(status, #"{"code":"0A000","details":null,"hint":"join_codes_off","message":"join_codes_off"}"#) == .off, "\(status)")
        }
        #expect(parse(400, #"{"hint":"join_codes_off"}"#) == .off)
    }

    @Test func aServerWithoutTheMigrationReadsAsOff() {
        #expect(parse(404, #"{"code":"PGRST202","message":"Could not find the function"}"#) == .off)
        // A different 404 is not "off".
        #expect(parse(404, #"{"code":"PGRST999"}"#) == .failed)
    }

    @Test func theOtherRefusalsAreTold() {
        #expect(parse(403, #"{"code":"42501","message":"forbidden"}"#) == .forbidden)
        #expect(parse(403, #"{"code":"42501","message":"NOT_AUTHENTICATED"}"#) == .signedOut)
        #expect(parse(401, "{}") == .signedOut)
        #expect(parse(400, #"{"code":"23514","message":"invite_unusable"}"#) == .inviteUnusable)
        #expect(parse(500, "{}") == .failed)
    }

    @Test func theButtonIsHiddenWhileTheAppSwitchIsOff() {
        // `CLEARLIST_WATCH_STANDALONE` is not an active compilation condition: the owner has not answered §13.
        #if CLEARLIST_WATCH_STANDALONE
        #expect(WatchStandalone.isEnabled)
        #else
        #expect(!WatchStandalone.isEnabled)
        #endif
    }
}
