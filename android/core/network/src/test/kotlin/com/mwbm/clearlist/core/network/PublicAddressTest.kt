package com.mwbm.clearlist.core.network

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Which addresses a recipe page may come from, and how a host written as an address is read. Pure byte arithmetic,
 * with no platform parsing or lookups, so the answers are the same on the JDK and on ART (`:compat:device` runs these
 * too).
 */
class PublicAddressTest {
    private fun bytes(host: String): ByteArray = PublicAddress.literal(host)!!.single()

    private fun readings(host: String): List<String>? = PublicAddress.literal(host)?.map { InetAddress.getByAddress(it).hostAddress }

    @Test
    fun `public IPv4 addresses are allowed and every other kind refused`() {
        for (public in listOf(
            "93.184.216.34",
            "8.8.8.8",
            "1.1.1.1",
            "9.255.255.255",
            "11.0.0.0",
            "100.63.255.255",
            "100.128.0.0",
            "126.255.255.255",
            "128.0.0.0",
            "169.253.255.255",
            "169.255.0.0",
            "172.15.255.255",
            "172.32.0.0",
            "192.0.1.1",
            "192.167.255.255",
            "192.169.0.0",
            "198.17.255.255",
            "198.20.0.0",
            "223.255.255.255",
        )) {
            assertTrue(PublicAddress.isPublic(bytes(public)), public)
        }
        for (private in listOf(
            // This network, loopback, private, shared (carrier NAT), link-local (the cloud metadata address).
            "0.0.0.0",
            "0.1.2.3",
            "10.0.0.1",
            "10.255.255.255",
            "100.64.0.1",
            "100.127.255.255",
            "127.0.0.1",
            "127.255.255.254",
            "169.254.169.254",
            "172.16.0.1",
            "172.31.255.255",
            "192.168.1.1",
            // IETF assignments, documentation and benchmarking.
            "192.0.0.8",
            "192.0.2.1",
            "198.18.0.1",
            "198.19.255.255",
            "198.51.100.7",
            "203.0.113.9",
            // Multicast, reserved and the broadcast address.
            "224.0.0.1",
            "239.255.255.250",
            "240.0.0.1",
            "255.255.255.255",
        )) {
            assertFalse(PublicAddress.isPublic(bytes(private)), private)
        }
    }

    @Test
    fun `public IPv6 addresses are allowed and every other kind refused, IPv4 inside IPv6 judged as IPv4`() {
        for (public in listOf(
            "2606:4700:4700::1111",
            "2a00:1450:4009:81f::200e",
            "2001:4860:4860::8888",
            // NAT64 and 6to4 of 8.8.8.8, and the mapped form of a public address.
            "64:ff9b::808:808",
            "2002:808:808::1",
            "::ffff:93.184.216.34",
        )) {
            assertTrue(PublicAddress.isPublic(bytes(public)), public)
        }
        for (private in listOf(
            "::",
            "::1",
            "::ffff:127.0.0.1",
            "::ffff:7f00:1",
            "0:0:0:0:0:ffff:10.0.0.1",
            "::127.0.0.1",
            "::ffff:169.254.169.254",
            "64:ff9b::7f00:1",
            "64:ff9b::a00:1",
            "64:ff9b:1::1",
            "2002:7f00:1::",
            "2002:c0a8:101::1",
            "fe80::1",
            "febf:ffff::1",
            "fec0::1",
            "fc00::1",
            "fd12:3456:789a::1",
            "ff02::1",
            "ff05::1:3",
            "100::1",
            "2001::1",
            "2001:2::1",
            "2001:db8::1",
            "3fff::1",
            "4000::1",
            "::ffff:0:7f00:1",
        )) {
            assertFalse(PublicAddress.isPublic(bytes(private)), private)
        }
    }

    @Test
    fun `a host written as an address is read every way a resolver would read it`() {
        // The JDK's InetAddress (OkHttp hands it a host of digits and dots): one to four decimal parts.
        assertEquals(listOf("127.0.0.1"), readings("127.1"))
        assertEquals(listOf("127.0.0.1"), readings("127.0.1"))
        assertEquals(listOf("127.0.0.1"), readings("2130706433"))
        assertEquals(listOf("0.0.0.0"), readings("0"))
        assertEquals(listOf("127.0.0.1"), readings("127.000.000.001"))
        // inet_aton: hex after "0x", octal after a leading zero; both readings when they differ.
        assertEquals(listOf("127.0.0.1"), readings("0x7f.1"))
        assertEquals(listOf("127.0.0.1"), readings("0X7F000001"))
        assertEquals(listOf("177.0.0.1", "127.0.0.1"), readings("0177.0.0.1"))
        assertEquals(listOf("10.0.0.1", "8.0.0.1"), readings("010.0.0.1"))
        assertEquals(listOf("8.0.0.1"), readings("08.0.0.1"))
        assertEquals(listOf("127.0.0.1"), readings("017700000001"))
        // A trailing dot is still an address.
        assertEquals(listOf("127.0.0.1"), readings("127.0.0.1."))

        // IPv6, the IPv4 tail and a zone too (as bytes: ART and the JDK write IPv6 addresses differently).
        fun unsigned(host: String) = bytes(host).map { it.toInt() and 0xFF }
        assertEquals(List(16) { 0 }, unsigned("::"))
        assertEquals(listOf(0xFE, 0x80) + List(13) { 0 } + 1, unsigned("fe80::1%en0"))
        assertEquals(List(10) { 0 } + listOf(0xFF, 0xFF, 127, 0, 0, 1), unsigned("::ffff:127.0.0.1"))
        assertEquals(unsigned("::ffff:7f00:1"), unsigned("::ffff:127.0.0.1"))
        assertEquals(unsigned("1:2:3:4:5:6:7:8"), unsigned("1:2:3:4:5:6:0.7.0.8"))
        assertEquals(listOf(0, 1, 0, 2) + List(10) { 0 } + listOf(0, 3), unsigned("1:2::3"))
    }

    @Test
    fun `names are names, and digits, dots and colons that make no address are no address`() {
        for (name in listOf("www.bbcgoodfood.com", "example.com", "123.com", "1.2.3.4.example", "localhost", "0x7f.example", "deadbeef")) {
            assertNull(PublicAddress.literal(name), name)
        }
        // Too big, too many parts, empty parts, not octal, not IPv6: OkHttp would ask the platform, so they're refused.
        for (junk in listOf(
            "4294967296",
            "256.0.0.1",
            "1.2.3.4.5",
            "1..2",
            "09.1.2.3.4",
            "1:2",
            "1:2:3:4:5:6:7:8:9",
            "::1::",
            "12345::",
            "::1.2.3",
        )) {
            assertEquals(emptyList(), PublicAddress.literal(junk), junk)
        }
        // A digit that isn't ASCII is no digit (Character.digit would read "١" as 1).
        assertNull(PublicAddress.literal("١٢٧.0.0.1"))
        assertFalse(PublicAddress.isPublic(ByteArray(5)))
    }
}
