//
//  PlanTextParserTests.swift
//  ClearlistTests
//
//  The trip add bar's parser (holiday plan M5, docs/plans/designs/M5-trips.md §6.6): the table in TripVectors.json,
//  which Android's PlanTextParserTest reads too, pinned for en_GB and en_US.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct PlanTextParserTests {
    private let locales = ["en_GB", "en_US"].map { Locale(identifier: $0) }

    @Test func theAddBarTableParsesTheSameInEnglishLocales() {
        let rows = TripVectors.rows("parser")
        #expect(rows.count >= 37)
        for locale in locales {
            for row in rows {
                let input = row["input"] as! String
                let expected = (row["draft"] as? [String: Any]).map {
                    PlanDraft(name: $0["name"] as! String, startMinute: $0["start"] as? Int, durationMinutes: $0["duration"] as? Int,
                              placeQuery: $0["place"] as? String)
                }
                #expect(PlanTextParser.parse(input, locale: locale) == expected, "\(locale.identifier): \(input)")
            }
        }
    }

    @Test func digitsOfAnyScriptAreReadAsDigits() {
        #expect(PlanTextParser.parse("١٠:٣٠ المتحف", locale: Locale(identifier: "ar"))?.startMinute == 630)
        #expect(PlanTextParser.parse("１０：３０ x", locale: Locale(identifier: "en_GB"))?.startMinute == nil)
        #expect(PlanTextParser.parse("１０.３０ Tokyo", locale: Locale(identifier: "ja_JP"))?.startMinute == 630)
    }

    @Test func caseDoesNotMatter() {
        #expect(PlanTextParser.parse("7PM Dinner", locale: Locale(identifier: "en_US"))?.startMinute == 1140)
        #expect(PlanTextParser.parse("10 UHR Frühstück", locale: Locale(identifier: "de_DE"))?.startMinute == 600)
        #expect(PlanTextParser.parse("10H30 Orsay", locale: Locale(identifier: "fr_FR"))?.startMinute == 630)
    }

    @Test func aiInterpretationIsOff() async {
        #expect(PlanParsing.aiEnabled == false)
        let interpreter = OnDevicePlanInterpreter(locale: Locale(identifier: "en_GB"))
        let context = PlanContext(day: "2026-06-02", timeZoneID: "Europe/London", nearPlaceName: nil)
        let draft = await interpreter.interpret("10:30 British Museum @ Great Russell St", context: context)
        #expect(draft == PlanDraft(name: "British Museum", startMinute: 630, durationMinutes: nil, placeQuery: "Great Russell St"))
    }
}
