package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Settings ▸ Credits ▸ Open-Source Libraries (Android's own; iOS ships no third-party libraries): every library the
 * app ships, read from the report Licensee writes from the app's dependency graph at build time
 * (assets/licenses/libraries.json), and where each one's licence text is bundled:
 * - the Apache License 2.0, shared by most, once at [spdxPath];
 * - a licence that must carry the library's own copyright notice (MIT, BSD), at [noticePath] for that library;
 * - a licence the report names only by its terms' address (Google's Android SDK licence, the ML Kit terms), as a link.
 */
public object OpenSourceNotices {
    public const val LIBRARIES_PATH: String = "licenses/libraries.json"
    public const val APACHE_2_0: String = "Apache-2.0"

    /** One licence a library declares: an SPDX licence by [spdxId], or one named in its POM with [url]. */
    public data class License(
        val spdxId: String?,
        val name: String,
        val url: String?,
    )

    public data class Library(
        val groupId: String,
        val artifactId: String,
        val version: String,
        /** The POM's name; some Google libraries have none. */
        val name: String?,
        val licenses: List<License>,
        val scmUrl: String? = null,
    ) {
        val coordinates: String get() = "$groupId:$artifactId"

        /** The row's title: its name, else its artifact. */
        val title: String get() = name?.takeIf { it.isNotBlank() } ?: artifactId

        /** Its licences' names, as the row's caption ("Apache License 2.0", "MIT License, …"). */
        val licenseNames: String get() = licenses.joinToString(", ") { it.name }

        /** Under the Apache License 2.0, whose text is shared. */
        val usesApache: Boolean get() = licenses.any { it.spdxId == APACHE_2_0 }

        /** Under a licence whose text has to carry this library's own copyright notice. */
        val needsOwnNotice: Boolean get() = licenses.any { it.spdxId != null && it.spdxId != APACHE_2_0 }
    }

    /**
     * Licensee's `artifacts.json`: each library with its `spdxLicenses` and `unknownLicenses`, by title (case
     * ignored, as `String.CASE_INSENSITIVE_ORDER`, the same on every runtime), then coordinates. An unknown licence
     * named exactly as an SPDX licence with a notice of its own ("MIT", by a URL Licensee doesn't know) is that licence.
     */
    public fun parse(json: String): List<Library> {
        val rows = Json.parseToJsonElement(json) as? JsonArray ?: throw IllegalArgumentException("not a Licensee report")
        return rows
            .map { element ->
                val row = element as JsonObject
                val spdx =
                    row.array("spdxLicenses").map {
                        License(it.string("identifier"), it.string("name") ?: it.string("identifier").orEmpty(), it.string("url"))
                    }
                val unknown =
                    row.array("unknownLicenses").map {
                        val name = it.string("name").orEmpty()
                        License(
                            name.takeIf { candidate ->
                                candidate in NOTICE_SPDX_NAMES
                            },
                            name.ifEmpty { it.string("url").orEmpty() },
                            it.string("url"),
                        )
                    }
                Library(
                    groupId = row.string("groupId").orEmpty(),
                    artifactId = row.string("artifactId").orEmpty(),
                    version = row.string("version").orEmpty(),
                    name = row.string("name"),
                    licenses = spdx + unknown,
                    scmUrl = (row["scm"] as? JsonObject)?.string("url"),
                )
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Library::title).thenBy(Library::coordinates))
    }

    /** Where an SPDX licence's text is bundled (the Apache License 2.0). */
    public fun spdxPath(id: String): String = "licenses/spdx/$id.txt"

    /** Where [library]'s own notice is bundled: its licence with its copyright, as the library ships it. */
    public fun noticePath(library: Library): String = "licenses/notices/${library.groupId}/${library.artifactId}.txt"

    /** The bundled texts [library]'s licence page shows: its own notice first, then the Apache License 2.0's. */
    public fun textPaths(library: Library): List<String> =
        listOfNotNull(noticePath(library).takeIf { library.needsOwnNotice }, spdxPath(APACHE_2_0).takeIf { library.usesApache })

    /** SPDX licences whose text names the copyright holder, so each library brings its own. */
    private val NOTICE_SPDX_NAMES = setOf("MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC")

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.array(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
}
