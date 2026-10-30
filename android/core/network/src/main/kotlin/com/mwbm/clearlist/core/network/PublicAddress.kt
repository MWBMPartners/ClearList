package com.mwbm.clearlist.core.network

import java.net.InetAddress

/**
 * Which addresses a recipe page may come from: public unicast ones only, so a pasted link or a redirect can't make
 * the phone reach itself or its network (SSRF). Refused: this network and the unspecified address (0.0.0.0/8, `::`),
 * loopback (127/8, `::1`), private (10/8, 172.16/12, 192.168/16), shared (100.64/10), link-local (169.254/16, the
 * cloud metadata address among them; fe80::/10), unique- and site-local (fc00::/7, fec0::/10), multicast (224/4,
 * ff00::/8), the reserved and documentation ranges of IANA's special-purpose registries, and anything outside IPv6's
 * global unicast 2000::/3. An IPv4 address written inside an IPv6 one (mapped `::ffff:a.b.c.d`, compatible
 * `::a.b.c.d`, NAT64 `64:ff9b::/96`, 6to4 `2002::/16`) is judged as that IPv4 address.
 *
 * [literal] reads a URL's host as every address a resolver could take it for: OkHttp hands a host made of digits and
 * dots to the platform's own `InetAddress.getByName`, which on the JDK reads "127.1" and "2130706433" as 127.0.0.1,
 * and the C resolver (`inet_aton`) reads "0x7f.1" and "0177.0.0.1" as 127.0.0.1 too.
 */
public object PublicAddress {
    public fun isPublic(address: InetAddress): Boolean = isPublic(address.address)

    /** [address] is 4 bytes (IPv4) or 16 (IPv6); anything else is refused. */
    public fun isPublic(address: ByteArray): Boolean =
        when (address.size) {
            4 -> isPublicV4(address.u(0), address.u(1), address.u(2))
            16 -> isPublicV6(address)
            else -> false
        }

    /**
     * Every address [host] (a URL's host, IPv6 without brackets) could be read as; null when it is a name to look up,
     * and empty when it is neither: digits and dots, or a colon, that make no address (OkHttp would hand it to the
     * platform's resolver rather than to its own `Dns`, so it is refused).
     */
    public fun literal(host: String): List<ByteArray>? {
        if (':' in host) return listOfNotNull(parseV6(host))
        val readings = readingsV4(host)
        if (readings.isNotEmpty()) return readings
        return if (host.isNotEmpty() && host.all { it in '0'..'9' || it == '.' }) emptyList() else null
    }

    private fun ByteArray.u(index: Int): Int = this[index].toInt() and 0xFF

    private fun isPublicV4(
        a: Int,
        b: Int,
        c: Int,
    ): Boolean =
        when {
            a == 0 || a == 10 || a == 127 -> false
            a == 100 && b in 64..127 -> false
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 0 && (c == 0 || c == 2) -> false
            a == 192 && b == 168 -> false
            a == 198 && (b == 18 || b == 19) -> false
            a == 198 && b == 51 && c == 100 -> false
            a == 203 && b == 0 && c == 113 -> false
            // Multicast (224/4), reserved (240/4) and the broadcast address.
            a >= 224 -> false
            else -> true
        }

    private fun isPublicV6(bytes: ByteArray): Boolean {
        fun v4At(index: Int) = isPublicV4(bytes.u(index), bytes.u(index + 1), bytes.u(index + 2))
        val firstTenZero = (0 until 10).all { bytes[it].toInt() == 0 }
        return when {
            // `::/96` (`::`, `::1`, IPv4-compatible) and `::ffff:0:0/96` (IPv4-mapped): the IPv4 address in the last four bytes.
            firstTenZero && bytes.u(10) == 0 && bytes.u(11) == 0 -> v4At(12)
            firstTenZero && bytes.u(10) == 0xFF && bytes.u(11) == 0xFF -> v4At(12)
            // NAT64's well-known prefix, 64:ff9b::/96.
            bytes.u(0) == 0x00 &&
                bytes.u(1) == 0x64 &&
                bytes.u(2) == 0xFF &&
                bytes.u(3) == 0x9B &&
                (4 until 12).all { bytes[it].toInt() == 0 } ->
                v4At(12)
            // Only 2000::/3 is global unicast.
            (bytes.u(0) and 0xE0) != 0x20 -> false
            // 6to4: the IPv4 address after 2002.
            bytes.u(0) == 0x20 && bytes.u(1) == 0x02 -> v4At(2)
            // IETF protocol assignments (2001::/23: Teredo, benchmarking, ORCHID) and documentation (2001:db8::/32).
            bytes.u(0) == 0x20 && bytes.u(1) == 0x01 && (bytes.u(2) and 0xFE) == 0 -> false
            bytes.u(0) == 0x20 && bytes.u(1) == 0x01 && bytes.u(2) == 0x0D && bytes.u(3) == 0xB8 -> false
            // Documentation, 3fff::/20.
            bytes.u(0) == 0x3F && bytes.u(1) == 0xFF && (bytes.u(2) and 0xF0) == 0 -> false
            else -> true
        }
    }

    /**
     * The IPv4 addresses [host] reads as, a trailing dot allowed: as the JDK reads it (1 to 4 decimal parts, the last
     * filling the bytes left: "127.1", "2130706433") and as `inet_aton` does (a part may also be hex after "0x", or
     * octal after a leading "0").
     */
    private fun readingsV4(host: String): List<ByteArray> {
        val parts = host.removeSuffix(".").split('.')
        if (parts.size !in 1..4 || parts.any { it.isEmpty() }) return emptyList()
        val readings = listOfNotNull(join(parts.map(::decimal)), join(parts.map(::cNumber)))
        return readings.distinctBy { it.toList() }
    }

    /** ASCII digits as a number, null past 32 bits or for anything else. */
    private fun decimal(part: String): Long? = number(part, 10)

    /** `inet_aton`'s part: "0x…" hex, "0…" octal, else decimal. */
    private fun cNumber(part: String): Long? =
        when {
            part.startsWith("0x") || part.startsWith("0X") -> if (part.length == 2) 0 else number(part.substring(2), 16)
            part.length > 1 && part.startsWith("0") -> number(part.substring(1), 8)
            else -> number(part, 10)
        }

    private fun number(
        digits: String,
        radix: Int,
    ): Long? {
        var value = 0L
        for (char in digits) {
            val digit =
                when (char) {
                    in '0'..'9' -> char - '0'
                    in 'a'..'f' -> char - 'a' + 10
                    in 'A'..'F' -> char - 'A' + 10
                    else -> return null
                }
            if (digit >= radix) return null
            value = value * radix + digit
            if (value > 0xFFFF_FFFFL) return null
        }
        return value
    }

    /** Parts as the classful forms read them: each but the last one byte, the last the bytes left. */
    private fun join(parts: List<Long?>): ByteArray? {
        if (parts.any { it == null }) return null
        val values = parts.map { it!! }
        val lastBits = 8 * (5 - values.size)
        if (values.dropLast(1).any { it > 0xFF } || values.last() >= 1L shl lastBits) return null
        var address = 0L
        values.dropLast(1).forEachIndexed { index, value -> address = address or (value shl (24 - 8 * index)) }
        address = address or values.last()
        return ByteArray(4) { (address shr (24 - 8 * it)).toByte() }
    }

    /** An IPv6 address as text (RFC 4291, an IPv4 address allowed in the last 32 bits, a zone after "%" ignored). */
    private fun parseV6(text: String): ByteArray? {
        var host = text.substringBefore('%')
        val tail = host.substringAfterLast(':')
        if ('.' in tail) {
            // The dotted IPv4 tail must be four plain decimal parts.
            val parts = tail.split('.')
            if (parts.size != 4) return null
            val bytes = parts.map { part -> number(part, 10)?.takeIf { part.length in 1..3 && it <= 0xFF } ?: return null }
            host =
                host.dropLast(tail.length) + ((bytes[0] shl 8) or bytes[1]).toString(16) + ":" + ((bytes[2] shl 8) or bytes[3]).toString(16)
        }
        val halves = host.split("::")
        if (halves.size > 2) return null

        fun groups(half: String): List<Int>? =
            if (half.isEmpty()) {
                emptyList()
            } else {
                half.split(':').map { group -> number(group, 16)?.takeIf { group.length in 1..4 }?.toInt() ?: return null }
            }
        val head = groups(halves[0]) ?: return null
        val rest = if (halves.size == 2) groups(halves[1]) ?: return null else emptyList()
        val all =
            if (halves.size == 2) {
                if (head.size + rest.size > 7) return null
                head + List(8 - head.size - rest.size) { 0 } + rest
            } else {
                head.takeIf { it.size == 8 } ?: return null
            }
        return ByteArray(16) { index -> (all[index / 2] shr (if (index % 2 == 0) 8 else 0)).toByte() }
    }
}
