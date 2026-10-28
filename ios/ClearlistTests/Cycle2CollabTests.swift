import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct CollaboratorAvatarColorTests {
    @Test func stableHashMatchesPublishedFNV1aVectors() {
        #expect(Collaborator.stableHash("") == Int(truncatingIfNeeded: UInt64(0xcbf2_9ce4_8422_2325)))
        #expect(Collaborator.stableHash("a") == Int(truncatingIfNeeded: UInt64(0xaf63_dc4c_8601_ec8c)))
        #expect(Collaborator.stableHash("foobar") == Int(truncatingIfNeeded: UInt64(0x8594_4171_f739_67e8)))
    }

    /// Pinned values: `hashValue` is reseeded every launch, so it could not pass this across runs.
    @Test func sameKeyAlwaysGetsTheSameColour() {
        let userID = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"
        #expect(Collaborator.avatarPaletteIndex(forHash: Collaborator.stableHash(userID)) == 0)
        #expect(Collaborator.avatarColorHex(for: userID) == "#2DD4BF")
        #expect(Collaborator.avatarColorHex(for: "Alex") == "#AF52DE")
        #expect(Collaborator.avatarColorHex(for: String(["A", "l", "e", "x"])) == "#AF52DE")

        let member = Collaborator(id: userID, name: "Sam", isCurrentUser: false)
        #expect(member.avatarColorHex == Collaborator.avatarColorHex(for: userID))
    }

    @Test func everyKeyMapsInsideThePalette() {
        let range = 0..<Collaborator.avatarPalette.count
        let indices = (0..<200).map { Collaborator.avatarPaletteIndex(forHash: Collaborator.stableHash("user-\($0)")) }
        #expect(indices.allSatisfy(range.contains))
        #expect(Set(indices).count == Collaborator.avatarPalette.count)
    }
}

@MainActor
@Suite struct AppleAuthorizationNonceTests {
    /// The sign-in screen's former generator: 32 characters from this URL-safe set (192 bits).
    private let formerSignInCharset = Set("0123456789ABCDEFGHIJKLMNOPQRSTUVXYZabcdefghijklmnopqrstuvwxyz-._")

    @Test func nonceIsFreshHexWithMoreEntropyThanEitherFormerGenerator() throws {
        let nonces = try (0..<50).map { _ in try AppleAuthorizationNonce.make() }
        for nonce in nonces {
            #expect(nonce.count == 64)   // 32 random bytes = 256 bits
            #expect(nonce.allSatisfy { "0123456789abcdef".contains($0) })
            #expect(nonce.allSatisfy(formerSignInCharset.contains))
        }
        #expect(Set(nonces).count == nonces.count)
    }

    @Test func hashIsLowercaseHexSHA256() {
        #expect(AppleAuthorizationNonce.hash("abc")
                == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        #expect(AppleAuthorizationNonce.hash("")
                == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    }
}
