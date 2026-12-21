//
//  PublicAddressTests.swift
//  ClearlistTests
//
//  Which addresses a recipe page may come from, and how a host written as an
//  address is read. Port of Android `PublicAddressTest`. No network.
//

import Foundation
import Testing
@testable import Clearlist

@Suite struct PublicAddressTests {
    private func bytes(_ host: String) throws -> [UInt8] {
        try #require(PublicAddress.literal(host)?.first)
    }

    @Test func publicIPv4AddressesAreAllowedAndEveryOtherKindRefused() throws {
        for address in [
            "93.184.216.34", "8.8.8.8", "1.1.1.1", "9.255.255.255", "11.0.0.0",
            "100.63.255.255", "100.128.0.0", "126.255.255.255", "128.0.0.0",
            "169.253.255.255", "169.255.0.0", "172.15.255.255", "172.32.0.0",
            "192.0.1.1", "192.167.255.255", "192.169.0.0", "198.17.255.255",
            "198.20.0.0", "223.255.255.255",
        ] {
            #expect(PublicAddress.isPublic(try bytes(address)), "\(address)")
        }
        for address in [
            "0.0.0.0", "0.1.2.3",
            "10.0.0.1", "10.255.255.255",
            "100.64.0.1", "100.127.255.255",
            "127.0.0.1", "127.255.255.254",
            "169.254.169.254", "169.254.0.1",
            "172.16.0.1", "172.31.255.255",
            "192.168.0.1", "192.168.1.1",
            "192.0.0.8", "192.0.2.1",
            "198.18.0.1", "198.19.255.255", "198.51.100.7", "203.0.113.9",
            "224.0.0.1", "239.255.255.250",
            "240.0.0.1", "255.255.255.255",
        ] {
            #expect(!PublicAddress.isPublic(try bytes(address)), "\(address)")
        }
    }

    @Test func publicIPv6AddressesAreAllowedAndEveryOtherKindRefused() throws {
        for address in [
            "2606:4700:4700::1111", "2a00:1450:4009:81f::200e", "2001:4860:4860::8888",
            "64:ff9b::808:808", "2002:808:808::1", "::ffff:93.184.216.34",
        ] {
            #expect(PublicAddress.isPublic(try bytes(address)), "\(address)")
        }
        for address in [
            "::", "::1",
            "::ffff:127.0.0.1", "::ffff:7f00:1", "0:0:0:0:0:ffff:10.0.0.1",
            "::ffff:10.0.0.1", "::ffff:169.254.169.254",
            "::127.0.0.1",
            "64:ff9b::7f00:1", "64:ff9b::a00:1", "64:ff9b:1::1",
            "2002:7f00:1::", "2002:c0a8:101::1",
            "fe80::1", "febf:ffff::1", "fec0::1",
            "fc00::1", "fd12:3456:789a::1",
            "ff02::1", "ff05::1:3",
            "100::1", "2001::1", "2001:2::1", "2001:db8::1", "3fff::1", "4000::1",
            "::ffff:0:7f00:1",
        ] {
            #expect(!PublicAddress.isPublic(try bytes(address)), "\(address)")
        }
    }

    @Test func aHostWrittenAsAnAddressIsReadEveryWayAResolverWouldReadIt() throws {
        #expect(PublicAddress.literal("127.1") == [[127, 0, 0, 1]])
        #expect(PublicAddress.literal("127.0.1") == [[127, 0, 0, 1]])
        #expect(PublicAddress.literal("2130706433") == [[127, 0, 0, 1]])
        #expect(PublicAddress.literal("0") == [[0, 0, 0, 0]])
        #expect(PublicAddress.literal("0x7f.1") == [[127, 0, 0, 1]])
        #expect(PublicAddress.literal("0177.0.0.1")?.contains([127, 0, 0, 1]) == true)
        #expect(PublicAddress.literal("127.0.0.1.") == [[127, 0, 0, 1]])
        #expect(try bytes("::ffff:127.0.0.1") == bytes("::ffff:7f00:1"))
        #expect(PublicAddress.literal("example.com") == nil)
        #expect(PublicAddress.literal("1.2.3.4.5") == [])
        #expect(!PublicAddress.isPublic([1, 2, 3, 4, 5]))
    }
}
