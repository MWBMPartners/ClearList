//
//  IncomingLink.swift
//  Clearlist
//
//  One parser for every link that opens the app, and the confirmation that
//  has to happen before a link writes anything. The wording matches Android's
//  LinkConfirmationCopy. DisplayNamePrompt is a different sheet.
//

import Foundation

enum LinkConfirmationCopy {
    static let confirm = "Confirm"
    static let cancel = "Cancel"
    static let signInToJoin = "Sign in to join this shared list — open Settings → Account to sign in. You'll be asked to confirm before you join."
    static let recipe = "Import this shared recipe"

    static func addItems(count: Int, listName: String?, recipe: String?) -> String {
        let list = cleaned(listName) ?? "this list"
        let noun = count == 1 ? "item" : "items"
        let from = cleaned(recipe).map { " from \($0)" } ?? ""
        return "Add \(count) \(noun)\(from) to \(list)"
    }

    static func join(listName: String? = nil, sharedBy: String? = nil) -> String {
        let list = cleaned(listName)
        let by = cleaned(sharedBy)
        if let list, let by { return "Join list \(list) shared by \(by)" }
        if let list { return "Join list \(list)" }
        return "Join this shared list"
    }

    static func shortcut(title: String) -> String { "Run the \(title) shortcut" }

    private static func cleaned(_ value: String?) -> String? {
        guard let value else { return nil }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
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
}

/// What a link asks the app to do. A malformed or unknown link is nil. http joins are nil.
/// `clearlist://list?id=` is navigation. The AI & Automation setting is not an input.
enum LinkIntake {
    static func parse(_ url: URL, listName: (String) -> String? = { _ in nil }) -> IncomingLink? {
        if let token = ClearlistApp.joinToken(from: url) {
            guard !OutgoingShare.isSuppressed(token) else { return nil }
            return .pending(.join(token: token, summary: LinkConfirmationCopy.join()))
        }
        guard url.scheme?.lowercased() == "clearlist",
              let comps = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        var params: [String: String] = [:]
        comps.queryItems?.forEach { params[$0.name] = $0.value ?? "" }
        switch url.host?.lowercased() {
        case "additems":
            guard let listID = params["listId"], !listID.isEmpty,
                  let itemsParam = params["items"], !itemsParam.isEmpty else { return nil }
            let recipe = params["recipe"].flatMap { $0.isEmpty ? nil : $0 }
            let items = itemsParam
                .components(separatedBy: ",")
                .map { $0.trimmingCharacters(in: .whitespaces) }
                .filter { !$0.isEmpty }
            let summary = LinkConfirmationCopy.addItems(count: items.count, listName: listName(listID), recipe: recipe)
            return .pending(.addItems(listID: listID, itemsParam: itemsParam, items: items, recipe: recipe, summary: summary))
        case "list":
            guard let id = params["id"], !id.isEmpty else { return nil }
            return .openList(id: id, stop: params["stop"], day: params["day"])
        case "recipe":
            guard let code = params["code"], !code.isEmpty else { return nil }
            return .pending(.recipe(code: code, summary: LinkConfirmationCopy.recipe))
        default:
            return nil
        }
    }
}

/// Holds a write until Confirm. Receiving a link does not call a writer. Cancel drops it.
struct LinkWriteGate {
    private(set) var pending: PendingLinkAction?

    mutating func receive(_ url: URL, listName: (String) -> String? = { _ in nil }) -> IncomingLink? {
        guard let parsed = LinkIntake.parse(url, listName: listName) else { return nil }
        if case .pending(let action) = parsed { pending = action }
        return parsed
    }

    mutating func stage(_ action: PendingLinkAction) {
        pending = action
    }

    @discardableResult
    mutating func confirm() -> PendingLinkAction? {
        let action = pending
        pending = nil
        return action
    }

    mutating func cancel() {
        pending = nil
    }
}
