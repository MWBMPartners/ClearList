//
//  IncomingLink.swift
//  Clearlist
//
//  One parser for every link that opens the app, and the confirmation that
//  has to happen before a link writes anything. The wording matches Android's
//  LinkConfirmationCopy. DisplayNamePrompt is a different sheet.
//

import Foundation
import SwiftUI

enum LinkConfirmationCopy {
    static let cancel = "Cancel"
    static let signInToJoin = "Sign in to join this shared list. Open Settings → Account to sign in, then tap Join."
    /// An add-items link with more names than this, or any name longer than `maxItemLength`, is rejected.
    /// The same numbers are in LinkIntake.kt. Nothing is truncated: the link is refused.
    static let maxLinkItems = 100
    /// One item name, in graphemes. The same cap as a bill line (`ServerBounds.BILL_LINE_NAME_LENGTH`).
    static let maxItemLength = 200
    /// One item name, in UTF-16 code units. A grapheme can be one character plus a long run of combining marks.
    static let maxItemUtf16 = 1000
    /// Every item name in one link or shortcut, in UTF-16 code units. Over this, the whole link is refused.
    static let maxItemsUtf16 = 8_000
    /// Untrusted text on the sheet is kept to this many characters, then an ellipsis.
    static let quotedLimit = 40

    static func addItems(count: Int, listName: String?, recipe: String?) -> String {
        let list = quote(listName) ?? "this list"
        let noun = count == 1 ? "item" : "items"
        let from = quote(recipe).map { " from \($0)" } ?? ""
        return "Add \(count) \(noun)\(from) to \(list)"
    }

    /// The join sheet. The list name and the sharer are not on it.
    static let join = "Join this shared list"

    /// The host of `code` when `code` is an http(s) URL, parsed locally. Otherwise one sentence.
    static func recipe(code: String) -> String {
        guard let host = quote(httpHost(code)) else { return "Import this shared recipe" }
        return "Import a recipe from \(host)"
    }

    /// `count` when the shortcut names items. The sentence stays the same and the count is added.
    static func shortcut(title: String, count: Int? = nil) -> String {
        let name = quote(title) ?? "shortcut"
        let items: String
        switch count {
        case nil: items = ""
        case 1: items = " with 1 item"
        default: items = " with \(count!) items"
        }
        return "Run the \(name) shortcut\(items)"
    }

    /// False when the names are too many, any name is too long, or together they are too big. Empty is fine.
    static func acceptableItemNames(_ names: [String]) -> Bool {
        guard names.count <= maxLinkItems else { return false }
        var total = 0
        for name in names {
            let units = name.utf16.count
            if name.count > maxItemLength || units > maxItemUtf16 { return false }
            total += units
            if total > maxItemsUtf16 { return false }
        }
        return true
    }

    /// One line, in curly quotes. Walks scalars so an emoji is not split. Control characters, bidi overrides and
    /// isolates, and U+200B, U+200C and U+FEFF are removed. A ZWJ stays only inside an emoji grapheme.
    /// Longer than `quotedLimit` graphemes ends with an ellipsis inside the quotes.
    static func quote(_ raw: String?) -> String? {
        guard let raw else { return nil }
        var kept = ""
        var pendingSpace = false
        var index = raw.unicodeScalars.startIndex
        while index < raw.unicodeScalars.endIndex {
            let scalar = raw.unicodeScalars[index]
            index = raw.unicodeScalars.index(after: index)
            if scalar == "\u{200D}" {
                kept.unicodeScalars.append(scalar)
                pendingSpace = false
                continue
            }
            if dropped(scalar) { continue }
            if CharacterSet.whitespacesAndNewlines.contains(scalar) {
                if !kept.isEmpty { pendingSpace = true }
                continue
            }
            if pendingSpace { kept.append(" ") }
            pendingSpace = false
            kept.unicodeScalars.append(scalar)
        }
        let text = dropZwjOutsideEmoji(kept).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return nil }
        let capped = text.count <= quotedLimit ? text : String(text.prefix(quotedLimit - 1)) + "…"
        return "\u{201C}\(capped)\u{201D}"
    }

    private static func dropped(_ scalar: Unicode.Scalar) -> Bool {
        if scalar == "\u{200B}" || scalar == "\u{200C}" || scalar == "\u{FEFF}" { return true }
        let value = scalar.value
        if (0x202A...0x202E).contains(value) || (0x2066...0x2069).contains(value) { return true }
        if CharacterSet.whitespacesAndNewlines.contains(scalar) { return false }
        switch scalar.properties.generalCategory {
        case .control, .format, .surrogate, .privateUse:
            return true
        default:
            return false
        }
    }

    private static func dropZwjOutsideEmoji(_ text: String) -> String {
        var out = ""
        for grapheme in text {
            let cluster = String(grapheme)
            // By scalar: a joiner after a letter is part of that letter's grapheme, so `contains` never sees it.
            if cluster.unicodeScalars.contains("\u{200D}"), !cluster.unicodeScalars.contains(where: isEmoji) {
                out.unicodeScalars.append(contentsOf: cluster.unicodeScalars.filter { $0 != "\u{200D}" })
            } else {
                out.append(cluster)
            }
        }
        return out
    }

    private static func isEmoji(_ scalar: Unicode.Scalar) -> Bool {
        if scalar == "\u{200D}" || scalar == "\u{FE0F}" { return false }
        return scalar.properties.isEmoji
    }

    private static func httpHost(_ code: String) -> String? {
        let trimmed = code.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "https" || scheme == "http",
              let host = url.host, !host.isEmpty else { return nil }
        return host
    }
}

enum IncomingLink: Equatable {
    case openList(id: String, stop: String?, day: String?)
    case pending(PendingLinkAction)
}

enum PendingLinkAction: Equatable {
    case join(token: String, summary: String)
    case addItems(listID: String, itemsParam: String, items: [String], recipe: String?, summary: String)
    case recipe(code: String, summary: String)

    var summary: String {
        switch self {
        case .join(_, let summary), .addItems(_, _, _, _, let summary), .recipe(_, let summary):
            return summary
        }
    }

    var joinToken: String? {
        if case .join(let token, _) = self { return token }
        return nil
    }

    /// The primary button: the action's verb, not "Confirm".
    var button: String {
        switch self {
        case .join:
            return "Join"
        case .addItems(_, _, let items, _, _):
            return items.count == 1 ? "Add 1 item" : "Add \(items.count) items"
        case .recipe:
            return "Import recipe"
        }
    }
}

/// What a link asks the app to do. A malformed or unknown link is nil. http joins are nil.
/// `clearlist://list?id=` is navigation when the id is a UUID. Either case is accepted (widgets and alerts
/// emit iOS's uppercase form) and the id is then lowercase. The AI setting is not an input.
enum LinkIntake {
    /// A UUID in the 8-4-4-4-12 form, either case, returned lowercase. Short groups such as `1-2-3-4-5` are not one.
    static func canonicalListID(_ value: String) -> String? {
        guard UUID(uuidString: value) != nil else { return nil }
        return value.lowercased()
    }

    static func parse(_ url: URL, listName: (String) -> String? = { _ in nil }) -> IncomingLink? {
        if let token = ClearlistApp.joinToken(from: url) {
            guard !OutgoingShare.isSuppressed(token) else { return nil }
            return .pending(.join(token: token, summary: LinkConfirmationCopy.join))
        }
        guard url.scheme?.lowercased() == "clearlist",
              let comps = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        var params: [String: String] = [:]
        comps.queryItems?.forEach { params[$0.name] = $0.value ?? "" }
        switch url.host?.lowercased() {
        case "additems":
            guard let listID = params["listId"].flatMap({ canonicalListID($0) }),
                  let itemsParam = params["items"], !itemsParam.isEmpty else { return nil }
            let recipe = params["recipe"].flatMap { $0.isEmpty ? nil : $0 }
            let items = itemsParam
                .components(separatedBy: ",")
                .map { $0.trimmingCharacters(in: .whitespaces) }
                .filter { !$0.isEmpty }
            guard !items.isEmpty, LinkConfirmationCopy.acceptableItemNames(items) else { return nil }
            let summary = LinkConfirmationCopy.addItems(count: items.count, listName: listName(listID), recipe: recipe)
            return .pending(.addItems(listID: listID, itemsParam: itemsParam, items: items, recipe: recipe, summary: summary))
        case "list":
            guard let id = params["id"].flatMap({ canonicalListID($0) }) else { return nil }
            return .openList(id: id, stop: params["stop"], day: params["day"])
        case "recipe":
            guard let code = params["code"], !code.isEmpty else { return nil }
            return .pending(.recipe(code: code, summary: LinkConfirmationCopy.recipe(code: code)))
        default:
            return nil
        }
    }
}

/// Holds a write until the button for that exact action is pressed. Receiving a link does not call a writer.
/// Cancel drops the sheet and writes no list data.
struct LinkWriteGate {
    private(set) var pending: PendingLinkAction?

    /// A new link drops whatever was waiting, including when the new link is only navigation or is rejected.
    mutating func receive(_ url: URL, listName: (String) -> String? = { _ in nil }) -> IncomingLink? {
        pending = nil
        guard let parsed = LinkIntake.parse(url, listName: listName) else { return nil }
        if case .pending(let action) = parsed { pending = action }
        return parsed
    }

    mutating func stage(_ action: PendingLinkAction) {
        pending = action
    }

    /// Applies `expected` only when it is still the action on the sheet. Anything else does nothing.
    mutating func confirm(_ expected: PendingLinkAction) -> PendingLinkAction? {
        guard let pending, pending == expected else { return nil }
        self.pending = nil
        return pending
    }

    mutating func cancel() {
        pending = nil
    }
}

/// The sentence on the confirmation dialog. The system title is a string, so the limit lives on this text.
struct LinkConfirmationMessage: View {
    let summary: String

    var body: some View {
        Text(summary)
            .font(.body)
            .lineLimit(3)
    }
}
