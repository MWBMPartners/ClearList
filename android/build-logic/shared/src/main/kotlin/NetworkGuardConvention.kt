import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.testing.Test
import org.gradle.process.CommandLineArgumentProvider

/**
 * No test may reach a real server (`:testing:network-guard`, on every test runtime): the guard refuses any host name
 * but this machine's, records the attempt in a report under the task's build directory, and fails the test that made
 * it; this fails the task too if a report is left with anything in it (an attempt made from a background thread after
 * its test ended, or under a runner the guard doesn't wrap).
 */
internal fun Test.guardNetwork() {
    val taskName = name
    val guard = project.layout.buildDirectory.dir("network-guard")
    val reports = guard.map { it.dir(taskName) }
    val security = guard.map { it.file("$taskName.security") }
    jvmArgumentProviders.add(NetworkGuardArguments(reports, security))
    systemProperty("junit.jupiter.extensions.autodetection.enabled", "true")
    doFirst {
        reports.get().asFile.deleteRecursively()
        // The JDK remembers a failed lookup for 10 s (java.security); every attempt must reach the guard to be recorded.
        security.get().asFile.apply {
            parentFile.mkdirs()
            writeText("networkaddress.cache.negative.ttl=0\n")
        }
    }
    doLast {
        val attempts = reports.get().asFile.listFiles().orEmpty().filter { it.length() > 0 }
        if (attempts.isNotEmpty()) {
            throw GradleException(
                "No test may reach a real server, but these tried (use a fake transport or socket):\n" +
                    attempts.joinToString("\n") { it.readText() },
            )
        }
    }
}

/** The report directory and the security override as JVM arguments, outside the task's cache key (absolute paths). */
private class NetworkGuardArguments(
    @get:Internal val reports: Provider<Directory>,
    @get:Internal val security: Provider<RegularFile>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        listOf(
            "-Dclearlist.networkGuard.reportDir=${reports.get().asFile.absolutePath}",
            "-Djava.security.properties=${security.get().asFile.absolutePath}",
        )
}
