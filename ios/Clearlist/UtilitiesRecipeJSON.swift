//
//  UtilitiesRecipeJSON.swift
//  Clearlist
//
//  The JSON under `RecipeDocument` (ClearList V2 Phase 6): a small reader and a writer that give the same bytes on iOS
//  and Android. Keys are written in code point order, numbers as they were read, and only what JSON must escape is
//  escaped. The reader is bounded in size, depth and number of values, so a hostile page can't exhaust the device.
//  Android: `core/features-logic` `RecipeJson`.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated enum RecipeJSON: Hashable, Sendable {
    case null
    case bool(Bool)
    /// The number as written, so one this version doesn't know comes back unchanged.
    case number(String)
    case string(String)
    case array([RecipeJSON])
    /// Keys are told apart by their bytes, not Swift's canonical equivalence.
    case object(Object)

    nonisolated struct Object: Hashable, Sendable {
        private var members: [Data: RecipeJSON] = [:]

        init() {}

        init(_ pairs: [(String, RecipeJSON?)]) {
            for (key, value) in pairs { self[key] = value }
        }

        subscript(key: String) -> RecipeJSON? {
            get { members[Data(key.utf8)] }
            set { members[Data(key.utf8)] = newValue }
        }

        var isEmpty: Bool { members.isEmpty }

        /// In UTF-8 byte order, which is code point order.
        var sorted: [(key: String, value: RecipeJSON)] {
            members.sorted { $0.key.lexicographicallyPrecedes($1.key) }
                .map { (String(decoding: $0.key, as: UTF8.self), $0.value) }
        }
    }

    static let maxDepth = 64
    static let maxValues = 200_000
    static let maxNumberLength = 100

    static func int(_ value: Int) -> RecipeJSON { .number(String(value)) }

    var stringValue: String? { if case .string(let s) = self { s } else { nil } }
    var boolValue: Bool? { if case .bool(let b) = self { b } else { nil } }
    var arrayValue: [RecipeJSON]? { if case .array(let a) = self { a } else { nil } }
    var objectValue: Object? { if case .object(let o) = self { o } else { nil } }
    /// A whole number written without a point or exponent.
    var intValue: Int? { if case .number(let n) = self { Int(n) } else { nil } }

    subscript(key: String) -> RecipeJSON? { objectValue?[key] }

    // MARK: - Writing

    var text: String {
        var out = String.UnicodeScalarView()
        write(to: &out)
        return String(out)
    }

    private func write(to out: inout String.UnicodeScalarView) {
        func put(_ s: String) { out.append(contentsOf: s.unicodeScalars) }
        switch self {
        case .null: put("null")
        case .bool(let b): put(b ? "true" : "false")
        case .number(let n): put(n)
        case .string(let s): Self.write(s, to: &out)
        case .array(let items):
            put("[")
            for (i, item) in items.enumerated() {
                if i > 0 { put(",") }
                item.write(to: &out)
            }
            put("]")
        case .object(let object):
            put("{")
            for (i, member) in object.sorted.enumerated() {
                if i > 0 { put(",") }
                Self.write(member.key, to: &out)
                put(":")
                member.value.write(to: &out)
            }
            put("}")
        }
    }

    private static func write(_ string: String, to out: inout String.UnicodeScalarView) {
        func put(_ s: String) { out.append(contentsOf: s.unicodeScalars) }
        put("\"")
        for c in string.unicodeScalars {
            switch c {
            case "\"": put("\\\"")
            case "\\": put("\\\\")
            case "\n": put("\\n")
            case "\r": put("\\r")
            case "\t": put("\\t")
            case "\u{8}": put("\\b")
            case "\u{C}": put("\\f")
            default:
                if c.value < 0x20 {
                    let hex = String(c.value, radix: 16)
                    put("\\u" + String(repeating: "0", count: 4 - hex.count) + hex)
                } else {
                    out.append(c)
                }
            }
        }
        put("\"")
    }

    // MARK: - Reading

    /// nil for anything that isn't one JSON value, or is too big or deep. A repeated key keeps its last value; raw
    /// control characters inside strings are let through, as broken pages have them.
    static func parse(_ text: String, maxBytes: Int) -> RecipeJSON? {
        guard text.utf8.count <= maxBytes else { return nil }
        var reader = Reader(bytes: Array(text.utf8))
        // A byte order mark.
        if reader.bytes.starts(with: [0xEF, 0xBB, 0xBF]) { reader.i = 3 }
        guard let value = reader.value(depth: 0) else { return nil }
        reader.skipSpace()
        return reader.i == reader.bytes.count ? value : nil
    }

    private struct Reader {
        let bytes: [UInt8]
        var i = 0
        var values = 0

        func at(_ c: Character) -> Bool { i < bytes.count && bytes[i] == c.asciiValue }

        mutating func skip(_ c: Character) -> Bool {
            skipSpace()
            if at(c) { i += 1; return true }
            return false
        }

        mutating func skipSpace() {
            while i < bytes.count, bytes[i] == 0x20 || bytes[i] == 0x09 || bytes[i] == 0x0A || bytes[i] == 0x0D { i += 1 }
        }

        mutating func literal(_ word: String) -> Bool {
            let w = Array(word.utf8)
            guard i + w.count <= bytes.count, Array(bytes[i..<(i + w.count)]) == w else { return false }
            i += w.count
            return true
        }

        mutating func value(depth: Int) -> RecipeJSON? {
            values += 1
            guard depth <= maxDepth, values <= maxValues else { return nil }
            skipSpace()
            if skip("{") {
                var object = Object()
                if skip("}") { return .object(object) }
                repeat {
                    skipSpace()
                    guard let key = string(), skip(":"), let value = value(depth: depth + 1) else { return nil }
                    object[key] = value
                } while skip(",")
                return skip("}") ? .object(object) : nil
            }
            if skip("[") {
                var items: [RecipeJSON] = []
                if skip("]") { return .array(items) }
                repeat {
                    guard let value = value(depth: depth + 1) else { return nil }
                    items.append(value)
                } while skip(",")
                return skip("]") ? .array(items) : nil
            }
            if at("\"") { return string().map { .string($0) } }
            if literal("null") { return .null }
            if literal("true") { return .bool(true) }
            if literal("false") { return .bool(false) }
            return number()
        }

        mutating func digits() -> Int {
            let start = i
            while i < bytes.count, (48...57).contains(bytes[i]) { i += 1 }
            return i - start
        }

        mutating func number() -> RecipeJSON? {
            let start = i
            if at("-") { i += 1 }
            let zero = at("0")
            let whole = digits()
            guard whole > 0, !(zero && whole > 1) else { return nil }
            if at(".") {
                i += 1
                guard digits() > 0 else { return nil }
            }
            if at("e") || at("E") {
                i += 1
                if at("+") || at("-") { i += 1 }
                guard digits() > 0 else { return nil }
            }
            guard i - start <= maxNumberLength else { return nil }
            return .number(String(decoding: bytes[start..<i], as: UTF8.self))
        }

        mutating func hex4() -> UInt32? {
            guard i + 4 <= bytes.count else { return nil }
            var value: UInt32 = 0
            for byte in bytes[i..<(i + 4)] {
                guard let digit = Character(UnicodeScalar(byte)).hexDigitValue else { return nil }
                value = value * 16 + UInt32(digit)
            }
            i += 4
            return value
        }

        /// Half a surrogate pair on its own becomes U+FFFD, which is all either platform can keep alike.
        mutating func string() -> String? {
            guard at("\"") else { return nil }
            i += 1
            var out: [UInt8] = []
            func append(_ code: UInt32) {
                out.append(contentsOf: String(Unicode.Scalar(code) ?? "\u{FFFD}").utf8)
            }
            while i < bytes.count {
                let byte = bytes[i]
                i += 1
                if byte == 0x22 { return String(decoding: out, as: UTF8.self) }
                if byte != 0x5C { out.append(byte); continue }
                guard i < bytes.count else { return nil }
                let escape = bytes[i]
                i += 1
                switch Character(UnicodeScalar(escape)) {
                case "\"", "\\", "/": out.append(escape)
                case "n": out.append(0x0A)
                case "r": out.append(0x0D)
                case "t": out.append(0x09)
                case "b": out.append(0x08)
                case "f": out.append(0x0C)
                case "u":
                    guard let first = hex4() else { return nil }
                    if (0xD800..<0xDC00).contains(first), at("\\"), i + 1 < bytes.count, bytes[i + 1] == 0x75 {
                        let back = i
                        i += 2
                        guard let second = hex4() else { return nil }
                        if (0xDC00..<0xE000).contains(second) {
                            append(0x10000 + ((first - 0xD800) << 10) + (second - 0xDC00))
                        } else {
                            append(first)
                            i = back
                        }
                    } else {
                        append(first)
                    }
                default: return nil
                }
            }
            return nil
        }
    }
}
