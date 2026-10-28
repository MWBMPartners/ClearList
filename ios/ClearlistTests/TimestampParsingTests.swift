//
//  TimestampParsingTests.swift
//  ClearlistTests
//
//  Unit tests for SupabaseTimestamp — the parser that has to survive every
//  timestamptz shape Postgres/PostgREST emits (microseconds, millis, offsets,
//  Zulu). A silent parse failure here would break shared-list delta sync
//  (updated_at watermarks) and tombstone handling.
//

import Testing
import Foundation
@testable import Clearlist

struct TimestampParsingTests {

    @Test func parsesPostgresMicrosecondOffsetForm() {
        // The most common PostgREST shape.
        let date = SupabaseTimestamp.parse("2026-06-11T10:36:00.123456+00:00")
        #expect(date != nil)
    }

    @Test func parsesSecondsOnlyOffsetForm() {
        #expect(SupabaseTimestamp.parse("2026-06-11T10:36:00+00:00") != nil)
    }

    @Test func parsesZuluForms() {
        #expect(SupabaseTimestamp.parse("2026-06-11T10:36:00Z") != nil)
        #expect(SupabaseTimestamp.parse("2026-06-11T10:36:00.123Z") != nil)
    }

    @Test func parsesNonUTCOffset() {
        let utc    = SupabaseTimestamp.parse("2026-06-11T10:00:00+00:00")
        let plus1  = SupabaseTimestamp.parse("2026-06-11T11:00:00+01:00")
        #expect(utc != nil && plus1 != nil)
        #expect(utc == plus1)   // same instant
    }

    @Test func rejectsGarbageAndNil() {
        #expect(SupabaseTimestamp.parse(nil) == nil)
        #expect(SupabaseTimestamp.parse("") == nil)
        #expect(SupabaseTimestamp.parse("not a date") == nil)
        #expect(SupabaseTimestamp.parse("2026-13-45T99:99:99Z") == nil)
    }

    @Test func emittedStringsAreQuerySafeAndRoundTrip() {
        let now = Date(timeIntervalSince1970: 1_781_174_160)   // fixed instant
        let emitted = SupabaseTimestamp.string(from: now)

        // '+' in a query string decodes to a space and corrupts PostgREST
        // filters (`updated_at=gt.<ts>`); the Z form avoids it by design.
        #expect(!emitted.contains("+"))
        #expect(emitted.hasSuffix("Z"))

        let roundTripped = SupabaseTimestamp.parse(emitted)
        #expect(roundTripped == now)
    }

    @Test func microsecondOrderingIsPreservedAcrossParses() throws {
        let earlier = try #require(SupabaseTimestamp.parse("2026-06-11T10:36:00.100000+00:00"))
        let later   = try #require(SupabaseTimestamp.parse("2026-06-11T10:36:00.900000+00:00"))
        #expect(earlier < later)   // sub-second precision survives (LWW ordering)
    }
}
