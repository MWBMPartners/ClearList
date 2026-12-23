//
//  UtilitiesAmountSigns.swift
//  Clearlist
//
//  The sign in front of an amount, where the phone's text reader may have taken it for something else (V2). A reader that doesn't
//  know a sign writes what looks nearest: a digit, which makes the amount ten times what it is, or the sign of another
//  currency. Readers of other scripts guess otherwise, and they read real digits the same. So the lines with amounts are read
//  again by two of them, and only what they bear out stays: a "digit" neither of them sees is taken off, a currency neither
//  sees is no longer claimed. Nothing is guessed: an amount left without a sign is one with no currency, for the person to check.
//  Pure. The cases are ClearlistTests/AmountSignVectors.json. Android's reader has one script only, so it has no second opinion.
//

import Foundation

nonisolated enum AmountSigns {
    /// The languages read again in: scripts far from Latin, so their guesses at an unknown sign differ from the first reader's.
    static let languages = ["ja-JP", "zh-Hans"]

    /// Whether anything here is worth a second look: a number with a comma, a point or a sign, or long enough to hide one.
    static func isNeeded(_ pieces: [TextPiece]) -> Bool {
        pieces.contains { piece in amounts(in: Array(piece.text)).contains { $0.isGrouped || $0.digits.count >= 3 || isSign($0.front) } }
    }

    /// `pieces` with the signs the other readers bear out. `others`: what each of them read on the same picture.
    static func settled(_ pieces: [TextPiece], by others: [[TextPiece]]) -> [TextPiece] {
        pieces.map { piece in
            var piece = piece
            piece.text = settled(piece.text, by: others.map { $0.filter { isSamePlace($0, piece) }.map(\.text) })
            return piece
        }
    }

    /// One line's text; `others`: each reader's lines at that place.
    static func settled(_ text: String, by others: [[String]]) -> String {
        guard others.count >= 2 else { return text }
        let all = Array(text), others = others.map { $0.map { amounts(in: Array($0)) } }
        var out = "", from = 0
        for amount in amounts(in: all) {
            /// What each reader has in front of these digits, nil where one of them has no such amount.
            func fronts(_ digits: String) -> [Front]? {
                let found = others.compactMap { front(of: digits, in: $0) }
                return found.count == others.count ? found : nil
            }
            var start = amount.start, sign = amount.sign, isDigit = false
            var seen = fronts(amount.digits)
            let rest = String(amount.digits.dropFirst())
            if amount.front == nil, rest.count >= 2, rest.first?.isNumber == true,
               !others.contains(where: { $0.contains { $0.contains { $0.digits == amount.digits } } }), let fronts = fronts(rest),
               amount.isGrouped || fronts.contains(where: \.isMark) {
                (isDigit, seen) = (true, fronts)
                start += 1
            }
            guard let seen, amount.isGrouped || isDigit || isSign(sign) else { continue }
            let agreed = [Character("£"), "€"].first { sign in seen.allSatisfy { $0 == .mark(sign) } }
            let keeps: Bool
            switch sign {
            case nil: keeps = !isDigit
            // What an unknown sign is most often taken for: somebody else has to see it too.
            case "$": keeps = seen.contains(.mark("$"))
            // The other readers know these two, and their own yen best of all.
            case "€": keeps = seen.contains(.mark("€")) || !seen.contains(.mark("£"))
            case "¥": keeps = seen.allSatisfy { $0 == .mark("¥") }
            // A sign they don't know is no less there for that.
            case let sign? where isSign(sign): keeps = true
            // A lone letter.
            case let letter?: keeps = seen.contains { if case .mark(let other) = $0 { other.lowercased() == letter.lowercased() } else { false } }
            }
            // An agreed sign takes the place of what isn't known to be one.
            let isOpen = sign.map { !isSign($0) || "$€¥".contains($0) } ?? true
            let now = isOpen ? agreed ?? (keeps ? sign : nil) : sign
            guard isDigit || now != sign else { continue }
            out += String(all[from..<(sign == nil ? amount.start : amount.signAt)]) + (now.map(String.init) ?? "")
            from = start
        }
        return out + String(all[from...])
    }

    // MARK: Amounts in a line

    private struct Amount {
        var digits: String
        var start: Int
        /// The character straight before it, or a currency sign one space off; nil for nothing.
        var front: Character?
        /// `front` where it is a currency sign, or a letter by itself: what may be a sign misread.
        var sign: Character?
        var signAt: Int
        var isGrouped: Bool
    }

    private enum Front: Equatable {
        case nothing, digit, mark(Character)
        var isMark: Bool { if case .mark = self { true } else { false } }
    }

    private static func isASCIIDigit(_ c: Character) -> Bool { c >= "0" && c <= "9" }

    static func isSign(_ c: Character?) -> Bool {
        c?.unicodeScalars.first.map { $0.properties.generalCategory == .currencySymbol } ?? false
    }

    private static func amounts(in text: [Character]) -> [Amount] {
        var out: [Amount] = [], i = 0
        while i < text.count {
            guard isASCIIDigit(text[i]) else { i += 1; continue }
            let start = i
            while i < text.count, isASCIIDigit(text[i]) || text[i] == "," || text[i] == "." { i += 1 }
            var end = i
            while !isASCIIDigit(text[end - 1]) { end -= 1 }
            var at = start - 1
            while at >= 0, text[at].isWhitespace { at -= 1 }
            var front = at >= 0 && (at == start - 1 || isSign(text[at])) ? text[at] : nil
            if front == "＄" { front = "$" }
            let isAlone = at <= 0 || text[at - 1].isWhitespace
            let sign = front.flatMap { isSign($0) || $0.isLetter && isAlone ? $0 : nil }
            out.append(Amount(digits: String(text[start..<end]), start: start, front: front, sign: sign, signAt: max(at, 0),
                              isGrouped: text[start..<end].contains { !isASCIIDigit($0) }))
        }
        return out
    }

    /// What a reader has in front of `digits`; a digit of its own there counts as one.
    private static func front(of digits: String, in lines: [[Amount]]) -> Front? {
        let all = lines.flatMap { $0 }
        if let same = all.first(where: { $0.digits == digits }) { return same.front.map { .mark($0) } ?? .nothing }
        return all.contains { $0.digits.dropFirst() == digits } ? .digit : nil
    }

    // MARK: Places

    private static func isSamePlace(_ a: TextPiece, _ b: TextPiece) -> Bool {
        func box(_ piece: TextPiece) -> (left: Double, top: Double, right: Double, bottom: Double) {
            let x = stride(from: 0, to: piece.corners.count - 1, by: 2).map { piece.corners[$0] }, y = stride(from: 1, to: piece.corners.count, by: 2).map { piece.corners[$0] }
            return (x.min() ?? 0, y.min() ?? 0, x.max() ?? 0, y.max() ?? 0)
        }
        let (a, b) = (box(a), box(b))
        let shared = max(0, min(a.right, b.right) - max(a.left, b.left)) * max(0, min(a.bottom, b.bottom) - max(a.top, b.top))
        return shared * 2 > min((a.right - a.left) * (a.bottom - a.top), (b.right - b.left) * (b.bottom - b.top))
    }
}
