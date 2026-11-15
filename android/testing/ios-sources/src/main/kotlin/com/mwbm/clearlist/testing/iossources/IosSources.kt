package com.mwbm.clearlist.testing.iossources

import java.io.File

/**
 * Where a source-pin test finds the iOS app (this repository's `ios/`). Tests run from their module's folder, so the
 * walk goes up from `user.dir`. A file that isn't there is an error, never an empty string, so an `assertFalse(x in swift)`
 * can't pass because nothing was read. The Gradle side declares the same files as the test task's `iosSources` input.
 */
public object IosSources {
    /** The repository's `ios/` folder. */
    public val ios: File by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        generateSequence(start) { it.parentFile }
            .map { File(it, "ios") }
            .firstOrNull { it.isDirectory }
            ?: error("ios/ not found above $start")
    }

    /** The app's Swift folder, `ios/Clearlist`. */
    public val clearlist: File by lazy { File(ios, "Clearlist").also { check(it.isDirectory) { "ios/Clearlist not found at $it" } } }

    /** A file or folder under `ios/`, such as `Clearlist/ViewsFoo.swift` or `ClearlistWidget`. */
    public fun file(path: String): File = File(ios, path).also { check(it.exists()) { "ios/$path not found at $it" } }

    /** The text of `ios/<path>`. */
    public fun read(path: String): String = file(path).readText()

    /** The text of `ios/Clearlist/<name>`. */
    public fun swift(name: String): String = read("Clearlist/$name")

    /** The folder the module's build hands its tests as `clearlist.iosSources` (the one it declares as the test input). */
    public fun inputDir(): File = File(checkNotNull(System.getProperty("clearlist.iosSources")) { "clearlist.iosSources isn't set" })
}
