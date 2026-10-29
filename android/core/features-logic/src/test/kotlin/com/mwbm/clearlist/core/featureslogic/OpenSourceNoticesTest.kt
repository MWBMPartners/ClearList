package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings ▸ Credits ▸ Open-Source Libraries over Licensee's report, in the shapes it writes (1.14.1). */
class OpenSourceNoticesTest {
    private val report =
        """
        [
          {"groupId":"org.slf4j","artifactId":"slf4j-api","version":"2.0.19","name":"SLF4J API Module",
           "unknownLicenses":[{"name":"MIT","url":"https://opensource.org/license/mit"}],"scm":{"url":"https://github.com/qos-ch/slf4j"}},
          {"groupId":"androidx.activity","artifactId":"activity","version":"1.13.0","name":"Activity",
           "spdxLicenses":[{"identifier":"Apache-2.0","name":"Apache License 2.0","url":"https://www.apache.org/licenses/LICENSE-2.0"}],
           "scm":{"url":"https://cs.android.com/androidx/platform/frameworks/support"}},
          {"groupId":"com.google.firebase","artifactId":"firebase-messaging","version":"26.0.0",
           "spdxLicenses":[{"identifier":"Apache-2.0","name":"Apache License 2.0","url":"https://www.apache.org/licenses/LICENSE-2.0"}]},
          {"groupId":"androidx.camera","artifactId":"camera-core","version":"1.6.2","name":"Camera Core",
           "spdxLicenses":[{"identifier":"Apache-2.0","name":"Apache License 2.0","url":"https://www.apache.org/licenses/LICENSE-2.0"},
                           {"identifier":"BSD-3-Clause","name":"BSD 3-Clause \"New\" or \"Revised\" License","url":"https://opensource.org/licenses/BSD-3-Clause"}]},
          {"groupId":"com.google.mlkit","artifactId":"text-recognition","version":"16.0.1","name":"text-recognition",
           "unknownLicenses":[{"name":"ML Kit Terms of Service","url":"https://developers.google.com/ml-kit/terms"}]},
          {"groupId":"androidx.compose.ui","artifactId":"ui","version":"1.12.1","name":"Compose UI",
           "spdxLicenses":[{"identifier":"Apache-2.0","name":"Apache License 2.0","url":"https://www.apache.org/licenses/LICENSE-2.0"}]}
        ]
        """.trimIndent()

    @Test
    fun `every library comes by title, case ignored, with its licences`() {
        val libraries = OpenSourceNotices.parse(report)
        assertEquals(
            listOf("Activity", "Camera Core", "Compose UI", "firebase-messaging", "SLF4J API Module", "text-recognition"),
            libraries.map { it.title },
        )
        val camera = libraries.single { it.artifactId == "camera-core" }
        assertEquals("androidx.camera:camera-core", camera.coordinates)
        assertEquals("1.6.2", camera.version)
        assertEquals(listOf("Apache-2.0", "BSD-3-Clause"), camera.licenses.map { it.spdxId })
        assertEquals("Apache License 2.0, BSD 3-Clause \"New\" or \"Revised\" License", camera.licenseNames)
        assertEquals("https://cs.android.com/androidx/platform/frameworks/support", libraries.first().scmUrl)
        // No POM name: the artifact.
        assertNull(libraries.single { it.artifactId == "firebase-messaging" }.name)
    }

    @Test
    fun `Apache libraries share its text, MIT and BSD ones bring their own notice, Google's terms are a link`() {
        val byArtifact = OpenSourceNotices.parse(report).associateBy { it.artifactId }
        assertEquals(listOf("licenses/spdx/Apache-2.0.txt"), OpenSourceNotices.textPaths(byArtifact.getValue("activity")))
        assertEquals(
            listOf("licenses/notices/androidx.camera/camera-core.txt", "licenses/spdx/Apache-2.0.txt"),
            OpenSourceNotices.textPaths(byArtifact.getValue("camera-core")),
        )
        // MIT named by a URL Licensee doesn't know is still MIT, with SLF4J's own notice.
        val slf4j = byArtifact.getValue("slf4j-api")
        assertEquals("MIT", slf4j.licenses.single().spdxId)
        assertTrue(slf4j.needsOwnNotice)
        assertEquals(listOf("licenses/notices/org.slf4j/slf4j-api.txt"), OpenSourceNotices.textPaths(slf4j))
        // The ML Kit terms: no text to bundle, its address to open.
        val mlKit = byArtifact.getValue("text-recognition")
        assertEquals(emptyList(), OpenSourceNotices.textPaths(mlKit))
        assertFalse(mlKit.needsOwnNotice)
        assertEquals(
            OpenSourceNotices.License(null, "ML Kit Terms of Service", "https://developers.google.com/ml-kit/terms"),
            mlKit.licenses.single(),
        )
    }

    @Test
    fun `an empty report lists nothing, and anything else isn't a report`() {
        assertEquals(emptyList(), OpenSourceNotices.parse("[]"))
        assertFailsWith<IllegalArgumentException> { OpenSourceNotices.parse("{}") }
    }
}
