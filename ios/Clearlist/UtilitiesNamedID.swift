//
//  UtilitiesNamedID.swift
//  Clearlist
//
//  An id worked out from a name: a UUID (version 5 layout) from the name's SHA-256. Every device and Android make the
//  same one, so a write that is repeated, or made on two phones, makes one record. Android: `NamedId.kt`.
//

import CryptoKit
import Foundation

nonisolated enum NamedID {
    static func uuid(_ name: String) -> UUID {
        var b = Array(SHA256.hash(data: Data(name.utf8)).prefix(16))
        b[6] = (b[6] & 0x0F) | 0x50
        b[8] = (b[8] & 0x3F) | 0x80
        return UUID(uuid: (b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]))
    }
}
