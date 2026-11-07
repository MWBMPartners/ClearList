package com.mwbm.clearlist.testing.networkguard

import java.net.InetAddress
import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolverProvider
import java.util.stream.Stream

/**
 * The test JVM's host-name resolver ([NetworkGuard]): this machine's names resolve as the JDK would (MockWebServer
 * and the local https servers tests start listen on `localhost`), any other name is refused and recorded. Robolectric
 * downloading a missing Android jar is the one lookup let through: that's the test framework, not a test.
 */
public class NetworkGuardResolverProvider : InetAddressResolverProvider() {
    override fun get(configuration: Configuration): InetAddressResolver =
        GuardedResolver(configuration.builtinResolver(), configuration.lookupLocalHostName())

    override fun name(): String = "ClearList test network guard"
}

private class GuardedResolver(
    private val builtin: InetAddressResolver,
    private val localHostName: String,
) : InetAddressResolver {
    override fun lookupByName(
        host: String,
        lookupPolicy: InetAddressResolver.LookupPolicy,
    ): Stream<InetAddress> {
        if (isLocal(host) || isFrameworkDownload()) return builtin.lookupByName(host, lookupPolicy)
        NetworkGuard.refuse(host)
    }

    /** Only this machine's own addresses are named; asking about any other would ask a DNS server. */
    override fun lookupByAddress(addr: ByteArray): String {
        val address = InetAddress.getByAddress(addr)
        if (address.isLoopbackAddress || address.isAnyLocalAddress || isFrameworkDownload()) return builtin.lookupByAddress(addr)
        NetworkGuard.refuse(address.hostAddress)
    }

    private fun isLocal(host: String): Boolean {
        val name = host.lowercase().removeSuffix(".")
        return name == "localhost" || name.endsWith(".localhost") || name == localHostName.lowercase()
    }

    private fun isFrameworkDownload(): Boolean =
        Thread.currentThread().stackTrace.any { it.className.startsWith("org.robolectric.internal.dependency.") }
}
