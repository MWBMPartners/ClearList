package com.mwbm.clearlist.testing.networkguard

import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Keeps every JVM and Robolectric test off the network: no test may reach a real server (the production Supabase
 * project, its realtime socket, Open Food Facts, a recipe page …). Every build's test runtime has this module
 * (the convention plugins add it), and with it [NetworkGuardResolverProvider], the JDK's host-name resolver for the
 * whole test JVM (JDK 18+, `java.net.spi.InetAddressResolverProvider`; no security manager). Any name but this
 * machine's own is refused with an [UnknownHostException], so nothing is ever sent, and recorded in this JVM's report,
 * a file in [REPORT_DIR_PROPERTY] (or the temporary directory). Code under test often treats a refused request as
 * "offline" and carries on, so the refusal alone can't fail a test; the report does:
 *
 * - JUnit 5 tests: [NetworkGuardExtension] (auto-detected) fails the test during which an attempt was recorded;
 * - Robolectric tests run with `AndroidJUnit4`: [GuardedRobolectricTestRunner] does the same;
 * - every test task: the build fails after the tests when any report holds an attempt (one made from a background
 *   thread after its test ended, or under another runner), listing each with its stack trace.
 *
 * The report is a file rather than memory because Robolectric loads its own copy of every class (this one too) for
 * each sandbox; the file is the one record every copy shares.
 */
public object NetworkGuard {
    /** The directory the reports go to: a test task sets it to its own, and fails when one is left non-empty. */
    public const val REPORT_DIR_PROPERTY: String = "clearlist.networkGuard.reportDir"

    /** What a refused lookup and a failed test say. */
    public const val REFUSAL: String = "No test may reach a real server"

    /** This JVM's report. */
    public val report: File by lazy {
        val dir =
            System.getProperty(REPORT_DIR_PROPERTY)?.let(::File) ?: File(System.getProperty("java.io.tmpdir"), "clearlist-network-guard")
        dir.mkdirs()
        File(dir, "${ProcessHandle.current().pid()}.txt")
    }

    /** Where the report ends now: [attemptsSince] it gives what was recorded after this point. */
    public fun mark(): Long {
        ensureInstalled()
        return report.length()
    }

    /** The attempts recorded since [mark], or null when there were none. */
    public fun attemptsSince(mark: Long): String? =
        synchronized(this) {
            val length = report.length()
            if (length <= mark) return null
            RandomAccessFile(report, "r").use { file ->
                file.seek(mark)
                ByteArray((length - mark).toInt()).also(file::readFully).decodeToString()
            }
        }

    /** Takes the attempts since [mark] out of the report: only for the guard's own tests, which make them on purpose. */
    public fun forgetSince(mark: Long): Unit =
        synchronized(this) {
            if (report.length() > mark) RandomAccessFile(report, "rw").use { it.setLength(mark) }
        }

    /** The failure a test that made [attempts] ends with. */
    public fun failure(attempts: String): AssertionError =
        AssertionError("$REFUSAL. This test tried to reach the network (use a fake transport or socket):\n$attempts")

    /**
     * Makes sure this JVM resolves host names through the guard. The JDK picks its resolver once, at the first lookup,
     * through the thread's context class loader; doing a lookup here, with this class's loader, means it's this module's.
     */
    public fun ensureInstalled() {
        if (installed) return
        val thread = Thread.currentThread()
        val previous = thread.contextClassLoader
        thread.contextClassLoader = NetworkGuard::class.java.classLoader
        try {
            InetAddress.getByName("localhost")
        } finally {
            thread.contextClassLoader = previous
        }
        installed = true
    }

    @Volatile private var installed = false

    /**
     * Whether the resolver in use is the guard's, asked with a name that never exists (RFC 2606), which the guard
     * refuses without recording. The JDK's own resolver would ask the network about it.
     */
    public fun isActive(): Boolean {
        ensureInstalled()
        return try {
            InetAddress.getAllByName(PROBE)
            false
        } catch (e: UnknownHostException) {
            e.message.orEmpty().startsWith(REFUSAL)
        }
    }

    internal const val PROBE: String = "network-guard-probe.invalid"

    /** Records a refused lookup of [host] and throws: called by the resolver. */
    internal fun refuse(host: String): Nothing {
        val error = UnknownHostException("$REFUSAL: a test tried to look up $host")
        if (host != PROBE) {
            val entry =
                buildString {
                    append("- ")
                        .append(host)
                        .append(" (thread \"")
                        .append(Thread.currentThread().name)
                        .append("\")\n")
                    error.stackTrace
                        .dropWhile { it.className.startsWith(NetworkGuard::class.java.packageName) }
                        .take(STACK_DEPTH)
                        .forEach { append("    at ").append(it).append('\n') }
                }
            synchronized(this) { report.appendText(entry) }
        }
        throw error
    }

    private const val STACK_DEPTH = 40
}
