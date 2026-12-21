//
//  UtilitiesPublicAddress.swift
//  Clearlist
//
//  Which addresses a recipe page may come from: public unicast ones only, so a
//  pasted link or a redirect can't make the phone reach itself or its network
//  (SSRF). Port of Android `PublicAddress`.
//
//  Refused: this network and the unspecified address (0.0.0.0/8, `::`),
//  loopback (127/8, `::1`), private (10/8, 172.16/12, 192.168/16), shared
//  (100.64/10), link-local (169.254/16, the cloud metadata address among them;
//  fe80::/10), unique- and site-local (fc00::/7, fec0::/10), multicast (224/4,
//  ff00::/8), the reserved and documentation ranges of IANA's special-purpose
//  registries, and anything outside IPv6's global unicast 2000::/3. An IPv4
//  address written inside an IPv6 one (mapped `::ffff:a.b.c.d`, compatible
//  `::a.b.c.d`, NAT64 `64:ff9b::/96`, 6to4 `2002::/16`) is judged as that IPv4
//  address.
//

import Foundation
#if canImport(Darwin)
import Darwin
#elseif canImport(Glibc)
import Glibc
#endif

/// DNS lookup for a recipe host. Production uses `getaddrinfo`; tests inject a stub.
nonisolated protocol RecipeHostResolving: Sendable {
    /// Every address `host` resolves to, as 4-byte IPv4 or 16-byte IPv6. Throws or
    /// returns empty when the name cannot be resolved; the caller fails closed.
    /// Redirect checks call this on `URLSession`'s background delegate queue.
    func resolve(_ host: String) throws -> [[UInt8]]
}

extension RecipeHostResolving {
    /// Runs `resolve` off the caller's executor so a `MainActor` import cannot
    /// block the main thread on `getaddrinfo`.
    func resolveOffMainActor(_ host: String) async throws -> [[UInt8]] {
        try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                do {
                    continuation.resume(returning: try self.resolve(host))
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }
}

/// Looks a name up with `getaddrinfo` and returns every IPv4 and IPv6 address.
nonisolated struct SystemRecipeHostResolver: RecipeHostResolving {
    func resolve(_ host: String) throws -> [[UInt8]] {
        if Thread.isMainThread {
            return try DispatchQueue.global(qos: .userInitiated).sync {
                try lookup(host)
            }
        }
        return try lookup(host)
    }

    private func lookup(_ host: String) throws -> [[UInt8]] {
        var hints = addrinfo()
        hints.ai_family = AF_UNSPEC
        hints.ai_socktype = SOCK_STREAM
        var result: UnsafeMutablePointer<addrinfo>?
        let status = host.withCString { getaddrinfo($0, nil, &hints, &result) }
        guard status == 0, let first = result else {
            throw RecipeHostResolutionError.failed
        }
        defer { freeaddrinfo(first) }

        var addresses: [[UInt8]] = []
        var pointer: UnsafeMutablePointer<addrinfo>? = first
        while let info = pointer {
            if info.pointee.ai_family == AF_INET, let addr = info.pointee.ai_addr,
               Int(info.pointee.ai_addrlen) >= MemoryLayout<sockaddr_in>.size {
                var sin = sockaddr_in()
                memcpy(&sin, addr, Int(MemoryLayout<sockaddr_in>.size))
                addresses.append(withUnsafeBytes(of: sin.sin_addr) { Array($0) })
            } else if info.pointee.ai_family == AF_INET6, let addr = info.pointee.ai_addr,
                      Int(info.pointee.ai_addrlen) >= MemoryLayout<sockaddr_in6>.size {
                var sin6 = sockaddr_in6()
                memcpy(&sin6, addr, Int(MemoryLayout<sockaddr_in6>.size))
                addresses.append(withUnsafeBytes(of: sin6.sin6_addr) { Array($0) })
            }
            pointer = info.pointee.ai_next
        }
        return addresses
    }
}

nonisolated enum RecipeHostResolutionError: Error {
    case failed
}

nonisolated enum PublicAddress {
    /// `address` is 4 bytes (IPv4) or 16 (IPv6); anything else is refused.
    static func isPublic(_ address: [UInt8]) -> Bool {
        switch address.count {
        case 4: return isPublicV4(Int(address[0]), Int(address[1]), Int(address[2]))
        case 16: return isPublicV6(address)
        default: return false
        }
    }

    /// Every address `host` (a URL's host, IPv6 without brackets) could be read as;
    /// `nil` when it is a name to look up, and empty when it is neither: digits and
    /// dots, or a colon, that make no address.
    static func literal(_ host: String) -> [[UInt8]]? {
        if host.contains(":") { return parseV6(host).map { [$0] } ?? [] }
        let readings = readingsV4(host)
        if !readings.isEmpty { return readings }
        if !host.isEmpty && host.allSatisfy({ ($0 >= "0" && $0 <= "9") || $0 == "." }) { return [] }
        return nil
    }

    private static func isPublicV4(_ a: Int, _ b: Int, _ c: Int) -> Bool {
        if a == 0 || a == 10 || a == 127 { return false }
        if a == 100 && (64...127).contains(b) { return false }
        if a == 169 && b == 254 { return false }
        if a == 172 && (16...31).contains(b) { return false }
        if a == 192 && b == 0 && (c == 0 || c == 2) { return false }
        if a == 192 && b == 168 { return false }
        if a == 198 && (b == 18 || b == 19) { return false }
        if a == 198 && b == 51 && c == 100 { return false }
        if a == 203 && b == 0 && c == 113 { return false }
        // Multicast (224/4), reserved (240/4) and the broadcast address.
        if a >= 224 { return false }
        return true
    }

    private static func isPublicV6(_ bytes: [UInt8]) -> Bool {
        func v4At(_ index: Int) -> Bool {
            isPublicV4(Int(bytes[index]), Int(bytes[index + 1]), Int(bytes[index + 2]))
        }
        let firstTenZero = (0..<10).allSatisfy { bytes[$0] == 0 }
        // `::/96` (`::`, `::1`, IPv4-compatible) and `::ffff:0:0/96` (IPv4-mapped): the IPv4 address in the last four bytes.
        if firstTenZero && bytes[10] == 0 && bytes[11] == 0 { return v4At(12) }
        if firstTenZero && bytes[10] == 0xFF && bytes[11] == 0xFF { return v4At(12) }
        // NAT64's well-known prefix, 64:ff9b::/96.
        if bytes[0] == 0x00 && bytes[1] == 0x64 && bytes[2] == 0xFF && bytes[3] == 0x9B
            && (4..<12).allSatisfy({ bytes[$0] == 0 }) {
            return v4At(12)
        }
        // Only 2000::/3 is global unicast.
        if (bytes[0] & 0xE0) != 0x20 { return false }
        // 6to4: the IPv4 address after 2002.
        if bytes[0] == 0x20 && bytes[1] == 0x02 { return v4At(2) }
        // IETF protocol assignments (2001::/23: Teredo, benchmarking, ORCHID) and documentation (2001:db8::/32).
        if bytes[0] == 0x20 && bytes[1] == 0x01 && (bytes[2] & 0xFE) == 0 { return false }
        if bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0x0D && bytes[3] == 0xB8 { return false }
        // Documentation, 3fff::/20.
        if bytes[0] == 0x3F && bytes[1] == 0xFF && (bytes[2] & 0xF0) == 0 { return false }
        return true
    }

    /// The IPv4 addresses `host` reads as, a trailing dot allowed: as Darwin's
    /// resolver reads it (1 to 4 decimal parts, the last filling the bytes left:
    /// "127.1", "2130706433") and as `inet_aton` does (a part may also be hex after
    /// "0x", or octal after a leading "0").
    private static func readingsV4(_ host: String) -> [[UInt8]] {
        let trimmed = host.hasSuffix(".") ? String(host.dropLast()) : host
        let parts = trimmed.split(separator: ".", omittingEmptySubsequences: false).map(String.init)
        if parts.isEmpty || parts.count > 4 || parts.contains(where: \.isEmpty) { return [] }
        var readings: [[UInt8]] = []
        if let decimal = join(parts.map(decimal)) { readings.append(decimal) }
        if let cStyle = join(parts.map(cNumber)), !readings.contains(cStyle) { readings.append(cStyle) }
        return readings
    }

    /// ASCII digits as a number, nil past 32 bits or for anything else.
    private static func decimal(_ part: String) -> UInt64? { number(part, radix: 10) }

    /// `inet_aton`'s part: "0x…" hex, "0…" octal, else decimal.
    private static func cNumber(_ part: String) -> UInt64? {
        if part.hasPrefix("0x") || part.hasPrefix("0X") {
            return part.count == 2 ? 0 : number(String(part.dropFirst(2)), radix: 16)
        }
        if part.count > 1 && part.hasPrefix("0") { return number(String(part.dropFirst()), radix: 8) }
        return number(part, radix: 10)
    }

    private static func number(_ digits: String, radix: UInt64) -> UInt64? {
        var value: UInt64 = 0
        for char in digits {
            let digit: UInt64
            switch char {
            case "0"..."9": digit = UInt64(char.asciiValue! - 48)
            case "a"..."f": digit = UInt64(char.asciiValue! - 87)
            case "A"..."F": digit = UInt64(char.asciiValue! - 55)
            default: return nil
            }
            if digit >= radix { return nil }
            if value > (0xFFFF_FFFF - digit) / radix { return nil }
            value = value * radix + digit
        }
        return value
    }

    /// Parts as the classful forms read them: each but the last one byte, the last the bytes left.
    private static func join(_ parts: [UInt64?]) -> [UInt8]? {
        if parts.contains(where: { $0 == nil }) { return nil }
        let values = parts.map { $0! }
        let lastBits = 8 * (5 - values.count)
        if values.dropLast().contains(where: { $0 > 0xFF }) { return nil }
        if values.last! >= (1 << lastBits) { return nil }
        var address: UInt64 = 0
        for (index, value) in values.dropLast().enumerated() {
            address |= value << (24 - 8 * index)
        }
        address |= values.last!
        return (0..<4).map { UInt8((address >> (24 - 8 * $0)) & 0xFF) }
    }

    /// An IPv6 address as text (RFC 4291, an IPv4 address allowed in the last 32 bits, a zone after "%" ignored).
    private static func parseV6(_ text: String) -> [UInt8]? {
        var host = text.split(separator: "%", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? text
        if let colon = host.lastIndex(of: ":") {
            let tail = String(host[host.index(after: colon)...])
            if tail.contains(".") {
                let parts = tail.split(separator: ".", omittingEmptySubsequences: false).map(String.init)
                if parts.count != 4 { return nil }
                var bytes: [UInt64] = []
                for part in parts {
                    guard part.count >= 1, part.count <= 3, let value = number(part, radix: 10), value <= 0xFF else { return nil }
                    bytes.append(value)
                }
                let high = String((bytes[0] << 8) | bytes[1], radix: 16)
                let low = String((bytes[2] << 8) | bytes[3], radix: 16)
                host = String(host[..<host.index(after: colon)]) + high + ":" + low
            }
        }
        let halves = host.split(separator: "::", omittingEmptySubsequences: false).map(String.init)
        if halves.count > 2 { return nil }

        func groups(_ half: String) -> [Int]? {
            if half.isEmpty { return [] }
            var parsed: [Int] = []
            for group in half.split(separator: ":", omittingEmptySubsequences: false) {
                let text = String(group)
                guard text.count >= 1, text.count <= 4, let value = number(text, radix: 16) else { return nil }
                parsed.append(Int(value))
            }
            return parsed
        }

        guard let head = groups(halves[0]) else { return nil }
        let rest: [Int]
        if halves.count == 2 {
            guard let parsed = groups(halves[1]) else { return nil }
            rest = parsed
        } else {
            rest = []
        }
        let all: [Int]
        if halves.count == 2 {
            if head.count + rest.count > 7 { return nil }
            all = head + Array(repeating: 0, count: 8 - head.count - rest.count) + rest
        } else {
            guard head.count == 8 else { return nil }
            all = head
        }
        return (0..<16).map { index in
            UInt8((all[index / 2] >> (index % 2 == 0 ? 8 : 0)) & 0xFF)
        }
    }
}
