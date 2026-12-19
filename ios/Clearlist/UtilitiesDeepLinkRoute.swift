//
//  UtilitiesDeepLinkRoute.swift
//  Clearlist
//
//  The widget deep links (docs/widgets/DESIGN.md W21) and the `UserDefaults` routes a Control writes (W22), as pure
//  values. `ContentView.handleDeepLink` turns a `DeepLinkRoute` into an action; Android's `AppLinkRouter` reads the same
//  table. `clearlist://list?id=` (open a list) and `clearlist://additems` keep their own handlers.
//

import Foundation

nonisolated enum DeepLinkRoute: Equatable {
    /// The list, with its add bar focused (and the keyboard up) when the person can still add.
    case add(list: String)
    /// The list, then Shopping Mode.
    case shop(list: String)
    /// The receipt scanner.
    case scan
    /// The Smart Inbox sheet.
    case inbox
    /// The list, then the Ticks to Approve sheet (admins).
    case review(list: String)
    /// The group's page.
    case group(id: String)
    /// Directions to a plan's place.
    case directions(trip: String, plan: String)

    /// The route a `clearlist://` URL names, or nil for a URL that isn't one (or whose ids aren't UUIDs). Ids come back
    /// lowercase. A host the table doesn't know, and a host without its parameter, give nil.
    static func parse(_ url: URL) -> DeepLinkRoute? {
        guard url.scheme?.lowercased() == "clearlist", let host = url.host?.lowercased(),
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        func value(_ name: String) -> String? {
            guard let raw = components.queryItems?.first(where: { $0.name == name })?.value,
                  let id = UUID(uuidString: raw) else { return nil }
            return id.uuidString.lowercased()
        }
        switch host {
        case "add": return value("list").map { .add(list: $0) }
        case "shop": return value("list").map { .shop(list: $0) }
        case "review": return value("list").map { .review(list: $0) }
        case "group": return value("id").map { .group(id: $0) }
        case "scan": return .scan
        case "inbox": return .inbox
        case "directions":
            guard let trip = value("trip"), let plan = value("plan") else { return nil }
            return .directions(trip: trip, plan: plan)
        default: return nil
        }
    }

    /// The URL for a route (what the widgets and Live Activities link to).
    var url: URL? {
        var components = URLComponents()
        components.scheme = "clearlist"
        switch self {
        case .add(let list): components.host = "add"; components.queryItems = [URLQueryItem(name: "list", value: list)]
        case .shop(let list): components.host = "shop"; components.queryItems = [URLQueryItem(name: "list", value: list)]
        case .review(let list): components.host = "review"; components.queryItems = [URLQueryItem(name: "list", value: list)]
        case .group(let id): components.host = "group"; components.queryItems = [URLQueryItem(name: "id", value: id)]
        case .scan: components.host = "scan"
        case .inbox: components.host = "inbox"
        case .directions(let trip, let plan):
            components.host = "directions"
            components.queryItems = [URLQueryItem(name: "trip", value: trip), URLQueryItem(name: "plan", value: plan)]
        }
        return components.url
    }
}

/// What the person wants done once a list is open (W21, W22): a deep link or a Control writes it beside
/// `clearlist.openListID`; HomeView hands it to the list it opens; the list's screen consumes it.
nonisolated enum ListOpenAction: String, Equatable {
    case add, shop, review

    /// `clearlist.openListAction`: written with `clearlist.openListID` (Controls write it from their intents).
    static let requestKey = "clearlist.openListAction"
    /// `clearlist.openReceiptScanner`: a Control's Scan Receipt.
    static let scannerKey = "clearlist.openReceiptScanner"
    /// "<list id lowercase>|<action>": the request, attached to the list it opened for.
    static let handedKey = "clearlist.listActionHandOff"

    /// Asks for `action` on `listID`'s list. Written before `clearlist.openListID`, so a view that sees the list also sees it.
    static func request(_ action: ListOpenAction, in defaults: UserDefaults = .standard) {
        defaults.set(action.rawValue, forKey: requestKey)
    }

    /// Attaches a waiting request to the list that just opened, and clears it. Anything unknown is dropped.
    static func handOff(listID: UUID, in defaults: UserDefaults = .standard) {
        let raw = defaults.string(forKey: requestKey)
        defaults.removeObject(forKey: requestKey)
        guard let raw, let action = ListOpenAction(rawValue: raw) else { return }
        defaults.set("\(listID.uuidString.lowercased())|\(action.rawValue)", forKey: handedKey)
    }

    /// The action waiting for `listID`'s screen, once; a request for another list is left alone.
    static func consume(for listID: UUID, in defaults: UserDefaults = .standard) -> ListOpenAction? {
        guard let stored = defaults.string(forKey: handedKey) else { return nil }
        let parts = stored.split(separator: "|", omittingEmptySubsequences: false)
        guard parts.count == 2, parts[0] == listID.uuidString.lowercased() else { return nil }
        defaults.removeObject(forKey: handedKey)
        return ListOpenAction(rawValue: String(parts[1]))
    }

    /// A request nobody opened a list for (the list never arrived, or the account changed).
    static func clear(in defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: requestKey)
        defaults.removeObject(forKey: handedKey)
    }
}

/// Where `clearlist://directions` goes (W21).
nonisolated enum DirectionsTarget: Equatable {
    /// Apple Maps, with directions to the plan's place.
    case maps(URL)
    /// The plan has no place: the trip's day, as a Now and Next tap opens it.
    case day(trip: String, stop: String, day: String?)
    /// An unknown plan or trip: Home.
    case none
}
