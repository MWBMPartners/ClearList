//
//  UtilitiesIdeaSuggestions.swift
//  Clearlist
//
//  The ideas offered above a day's add bar (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §3): one tap puts an
//  idea on the day being looked at. Pure, so ClearlistTests/IdeaSuggestionsTests.swift and Android's
//  `IdeaSuggestions.kt` pin the same answers.
//

import Foundation

nonisolated enum IdeaSuggestions {
    /// At most this many chips show.
    static let limit = 3

    /// What's typed in the add bar, read for the chips: the text to search for, and the time a picked idea takes.
    struct Typed: Equatable {
        var query: String
        var startMinute: Int?
    }

    /// The add bar's text as `PlanTextParser` reads it: "10:30 colos" searches for "colos" and puts a picked idea at
    /// 10:30. Nothing typed searches for nothing (the first ideas show). A time alone ("10:30", on its way to
    /// "10:30 Colosseum") also searches for nothing and keeps its time: the parser reads a lone time as a name, so it's
    /// read again with a word after it, and is a time when that word is all the name there is.
    static func typed(_ text: String, locale: Locale = .current) -> Typed {
        guard let draft = PlanTextParser.parse(text, locale: locale) else { return Typed(query: "", startMinute: nil) }
        if let minute = draft.startMinute { return Typed(query: draft.name, startMinute: minute) }
        if let probe = PlanTextParser.parse(text + " x", locale: locale), let minute = probe.startMinute, probe.name == "x" {
            return Typed(query: "", startMinute: minute)
        }
        return Typed(query: draft.name, startMinute: nil)
    }

    /// Up to `limit` of `ideas` for `query`, in `ideas`' order within each group. Crossed-out ideas never show. An
    /// empty query takes the first ones. Otherwise names are folded (`fold`): a name with a word that starts with the
    /// query comes first, then a name that merely contains it; others don't show.
    static func pick<T>(query: String, ideas: [T], name: (T) -> String, crossedOut: (T) -> Bool,
                        limit: Int = IdeaSuggestions.limit) -> [T] {
        guard limit > 0 else { return [] }
        let live = ideas.filter { !crossedOut($0) }
        let needle = Array(fold(query.trimmingCharacters(in: .whitespacesAndNewlines)).unicodeScalars)
        guard !needle.isEmpty else { return Array(live.prefix(limit)) }
        var starts: [T] = []
        var contained: [T] = []
        for idea in live {
            let haystack = Array(fold(name(idea)).unicodeScalars)
            switch match(haystack, needle) {
            case .wordStart: starts.append(idea)
            case .inside: contained.append(idea)
            case .none: break
            }
        }
        return Array((starts + contained).prefix(limit))
    }

    /// Canonical decomposition, combining marks (nonspacing, Mn) dropped, then lowercased without a locale's rules:
    /// "Café" and "CAFE" both fold to "cafe".
    static func fold(_ text: String) -> String {
        var kept = String.UnicodeScalarView()
        for scalar in text.decomposedStringWithCanonicalMapping.unicodeScalars where scalar.properties.generalCategory != .nonspacingMark {
            kept.append(scalar)
        }
        return String(kept).lowercased()
    }

    private enum Match { case wordStart, inside, none }

    /// Where `needle` first sits in `haystack`: at the start of a word (not after a letter or a digit) anywhere wins.
    private static func match(_ haystack: [Unicode.Scalar], _ needle: [Unicode.Scalar]) -> Match {
        guard haystack.count >= needle.count else { return .none }
        var found = false
        for at in 0...(haystack.count - needle.count) where haystack[at..<(at + needle.count)].elementsEqual(needle) {
            if at == 0 || !isWordScalar(haystack[at - 1]) { return .wordStart }
            found = true
        }
        return found ? .inside : .none
    }

    /// Letters (any L category) and decimal digits (Nd): the scalars a word is made of. Same set as Android.
    private static func isWordScalar(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .decimalNumber: true
        default: false
        }
    }
}
