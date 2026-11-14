//
//  UtilitiesLinkURL.swift
//  Clearlist
//
//  Links on items (holiday plan M1): which text counts as an item's web page,
//  and the item names made from one. One spec on three platforms (iOS
//  `LinkURL`, Android `LinkUrl`, the server's `normalizeLink`), all string
//  based and checked scalar by scalar, with no URLComponents, so every
//  platform gives the same answer (docs/plans/designs/M1-links.md §2).
//

import Foundation

/// The https links an item can carry.
nonisolated enum LinkURL {
    /// The longest link, in Unicode scalars (`ServerBounds.linkLength`).
    static let maxLength = ServerBounds.linkLength

    /// Set S: Unicode White_Space, the C0 and C1 controls, and the zero-width
    /// characters. Refused anywhere in a link and trimmed from the ends of input.
    static func isRefused(_ scalar: Unicode.Scalar) -> Bool {
        isWhitespaceOrControl(scalar) || isZeroWidth(scalar)
    }

    /// Unicode White_Space and the C0/C1 controls (set S without the
    /// zero-width characters, which join emoji in titles).
    static func isWhitespaceOrControl(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x0000...0x0020, 0x007F...0x00A0, 0x1680, 0x2000...0x200A,
             0x2028, 0x2029, 0x202F, 0x205F, 0x3000:
            return true
        default:
            return false
        }
    }

    private static func isZeroWidth(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF: return true
        default: return false
        }
    }

    /// `text` with set S trimmed from both ends.
    static func trimmed(_ text: String) -> String {
        var scalars = Substring(text).unicodeScalars
        while let first = scalars.first, isRefused(first) { scalars.removeFirst() }
        while let last = scalars.last, isRefused(last) { scalars.removeLast() }
        return String(scalars)
    }

    /// The canonical `https://host/rest` for `raw`, or nil when it isn't one
    /// public https page. `allowSchemeless` (the Item Details field only) adds
    /// `https://` to input without a scheme.
    static func normalized(_ raw: String, allowSchemeless: Bool = false) -> String? {
        // 1. Trim S from both ends; S or a backslash anywhere else refuses.
        var scalars = Array(trimmed(raw).unicodeScalars)
        guard !scalars.contains(where: { isRefused($0) || $0 == "\\" }) else { return nil }

        // 2. A scheme (`^[A-Za-z][A-Za-z0-9+.-]*:`), else https:// when allowed.
        let schemeEnd = schemeLength(scalars)
        if schemeEnd == nil {
            guard allowSchemeless else { return nil }
            scalars = Array("https://".unicodeScalars) + scalars
        }

        // 3. `scheme://authority rest`, with the scheme https.
        guard let colon = schemeLength(scalars),
              String(String.UnicodeScalarView(scalars[..<colon])).lowercased() == "https",
              scalars.count >= colon + 3, scalars[colon] == ":", scalars[colon + 1] == "/", scalars[colon + 2] == "/"
        else { return nil }
        let afterSlashes = colon + 3
        let authorityEnd = scalars[afterSlashes...].firstIndex { $0 == "/" || $0 == "?" || $0 == "#" } ?? scalars.endIndex
        let authority = Array(scalars[afterSlashes..<authorityEnd])
        var rest = Array(scalars[authorityEnd...])

        // 4. No user info, no IP-literal brackets.
        guard !authority.contains("@"), authority.first != "[" else { return nil }

        // 5. The port, after the last colon: none, or 443 (dropped).
        var hostScalars = authority
        if let portColon = authority.lastIndex(of: ":") {
            let port = authority[(portColon + 1)...]
            guard port.allSatisfy({ ("0"..."9").contains($0) }) else { return nil }
            if !port.isEmpty {
                let digits = port.drop { $0 == "0" }
                guard String(String.UnicodeScalarView(digits)) == "443" else { return nil }
            }
            hostScalars = Array(authority[..<portColon])
        }

        // 6. An ASCII DNS name of 2+ labels whose last label has a letter
        //    (no IPv4 form). Checked as ASCII before lowercasing, so no
        //    Unicode case folding (U+212A KELVIN SIGN to "k") lets a
        //    non-ASCII host through.
        guard hostScalars.allSatisfy(\.isASCII) else { return nil }
        var host = String(String.UnicodeScalarView(hostScalars)).lowercased()
        if host.hasSuffix(".") { host.removeLast() }
        guard isValidHost(host) else { return nil }

        // 7. No local or special-use names.
        let refusedSuffixes = [".localhost", ".local", ".internal", ".arpa", ".invalid"]
        guard host != "localhost", !refusedSuffixes.contains(where: { host.hasSuffix($0) }) else { return nil }

        // 8–9. The rest byte for byte, starting with "/"; at most 2048 scalars.
        if rest.first != "/" { rest.insert("/", at: 0) }
        let result = "https://" + host + String(String.UnicodeScalarView(rest))
        guard result.unicodeScalars.count <= maxLength else { return nil }
        return result
    }

    /// Text pasted or typed into a list's add bar is a link only when the
    /// whole input, trimmed, is one https URL (no scheme-less forms).
    static func pastedLink(_ text: String) -> String? {
        normalized(text, allowSchemeless: false)
    }

    /// The link's host for display, minus a leading "www." when what remains
    /// still has a dot ("www.com" stays). Nil when `link` isn't a valid link.
    static func displayHost(_ link: String) -> String? {
        guard let normalized = normalized(link, allowSchemeless: false) else { return nil }
        let afterScheme = normalized.dropFirst("https://".count)
        let host = String(afterScheme.prefix { $0 != "/" })
        if host.hasPrefix("www.") {
            let rest = host.dropFirst(4)
            if rest.contains(".") { return String(rest) }
        }
        return host
    }

    /// The URL to open for a stored link: only a valid public https link
    /// (a link from CloudKit or an older build may be anything).
    static func openURL(_ link: String) -> URL? {
        normalized(link, allowSchemeless: false).flatMap { URL(string: $0) }
    }

    /// What committing Item Details' link field does.
    enum Edit: Equatable {
        /// Empty after trimming: remove the link.
        case clear
        /// A valid link, normalised.
        case set(String)
        /// Neither: show the error and keep the old link.
        case invalid
    }

    static func edit(_ draft: String) -> Edit {
        guard !trimmed(draft).isEmpty else { return .clear }
        guard let link = normalized(draft, allowSchemeless: true) else { return .invalid }
        return .set(link)
    }

    /// The length of a leading `[A-Za-z][A-Za-z0-9+.-]*` followed by ":", or nil.
    private static func schemeLength(_ scalars: [Unicode.Scalar]) -> Int? {
        guard let first = scalars.first, isASCIILetter(first) else { return nil }
        var index = 1
        while index < scalars.count {
            let scalar = scalars[index]
            if scalar == ":" { return index }
            guard isASCIILetter(scalar) || ("0"..."9").contains(scalar) || scalar == "+" || scalar == "." || scalar == "-" else {
                return nil
            }
            index += 1
        }
        return nil
    }

    private static func isASCIILetter(_ scalar: Unicode.Scalar) -> Bool {
        ("a"..."z").contains(scalar) || ("A"..."Z").contains(scalar)
    }

    /// At most 253 characters and 2+ labels; each label 1–63 of `[a-z0-9-]`,
    /// not starting or ending with "-"; the last label has a letter and is
    /// neither all digits nor `0x` plus hex digits.
    private static func isValidHost(_ host: String) -> Bool {
        guard host.unicodeScalars.count <= 253 else { return false }
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        guard labels.count >= 2 else { return false }
        for label in labels {
            let scalars = label.unicodeScalars
            guard (1...63).contains(scalars.count), scalars.first != "-", scalars.last != "-",
                  scalars.allSatisfy({ ("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "-" })
            else { return false }
        }
        // The last label must not read as an IPv4 part (WHATWG "ends in a
        // number"): all digits, or "0x" plus hex digits (127.0.0.0x1 is
        // 127.0.0.1 to a browser), and must contain a letter.
        guard let last = labels.last?.unicodeScalars else { return false }
        if last.allSatisfy({ ("0"..."9").contains($0) }) { return false }
        if last.count >= 2, last.starts(with: "0x".unicodeScalars),
           last.dropFirst(2).allSatisfy({ ("0"..."9").contains($0) || ("a"..."f").contains($0) }) { return false }
        return last.contains { ("a"..."z").contains($0) }
    }
}

/// Names for items added from a link.
nonisolated enum LinkItemNaming {
    /// The toast shown after a link item is added (the same whether the name came from the title or the host).
    static let toastText = "Named from the link"

    /// How long the toast stays: 6 s, longer with VoiceOver so Rename can be reached.
    static func toastSeconds(voiceOver: Bool) -> Double { voiceOver ? 15 : 6 }

    /// The page's title with whitespace runs collapsed to one space, cut to
    /// the server's name length; the host when that leaves nothing.
    static func name(title: String?, host: String) -> String {
        var collapsed = String.UnicodeScalarView()
        var pendingSpace = false
        for scalar in (title ?? "").unicodeScalars {
            if LinkURL.isWhitespaceOrControl(scalar) {
                pendingSpace = !collapsed.isEmpty
            } else {
                if pendingSpace { collapsed.append(" ") }
                pendingSpace = false
                collapsed.append(scalar)
            }
        }
        var name = ServerBounds.text(String(collapsed), limit: ServerBounds.nameLength)
        while name.hasSuffix(" ") { name.removeLast() }   // a cut just after a space
        return name.isEmpty ? host : name
    }

    /// Whether a title that arrived late may rename the item: the list must
    /// still exist and the user still be able to edit it (it can be deleted,
    /// left or demoted to viewer within the load's window).
    static func mayApplyLateName(listAvailable: Bool, isViewer: Bool) -> Bool {
        listAvailable && !isViewer
    }

    /// The name for a title that arrived after the item was added under its
    /// host: only while the item still has that link and is still named after
    /// the host (a name the user changed is never overwritten), and only when
    /// the title gives a different name. Nil otherwise.
    static func lateName(current: String, host: String, itemLink: String?, link: String, title: String?) -> String? {
        guard itemLink == link, current == host else { return nil }
        let named = name(title: title, host: host)
        return named == host ? nil : named
    }
}

extension AddBarPaste {
    /// A whole https link pasted into an empty add bar (it grew by more than
    /// one character), else nil. Checked before `items(from:to:)`, so a URL
    /// with commas is never split into a bulk paste.
    static func link(from old: String, to new: String) -> String? {
        guard LinkURL.trimmed(old).isEmpty, new.count - old.count > 1 else { return nil }
        return LinkURL.pastedLink(new)
    }
}
