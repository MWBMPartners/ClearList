package com.mwbm.clearlist.feature.settings

import com.mwbm.clearlist.core.featureslogic.OpenSourceNotices

/**
 * The Credits pages' assets for tests and screenshots: short stand-ins for the licence texts, and a Licensee report of a
 * few of the app's libraries in the shapes it writes (the app's own is checked in `:app`'s OpenSourceNoticesTest).
 */
internal object CreditsSamples {
    const val OFL: String =
        "Copyright 2020 The Font Project Authors\n\nThis Font Software is licensed under the SIL Open Font License, Version 1.1."
    const val APACHE: String = "Apache License\nVersion 2.0, January 2004\nhttp://www.apache.org/licenses/"
    const val LIBYUV: String = "Copyright 2011 The LibYuv Project Authors. All rights reserved."

    private const val APACHE_LICENSE =
        """{"identifier":"Apache-2.0","name":"Apache License 2.0","url":"https://www.apache.org/licenses/LICENSE-2.0"}"""

    val REPORT: String =
        """
        [
          {"groupId":"androidx.activity","artifactId":"activity","version":"1.13.0","name":"Activity","spdxLicenses":[$APACHE_LICENSE]},
          {"groupId":"androidx.camera","artifactId":"camera-core","version":"1.6.2","name":"Camera Core",
           "spdxLicenses":[$APACHE_LICENSE,
             {"identifier":"BSD-3-Clause","name":"BSD 3-Clause \"New\" or \"Revised\" License","url":"https://opensource.org/licenses/BSD-3-Clause"}]},
          {"groupId":"androidx.compose.ui","artifactId":"ui","version":"1.12.1","name":"Compose UI","spdxLicenses":[$APACHE_LICENSE]},
          {"groupId":"androidx.room3","artifactId":"room3-runtime","version":"3.0.3","name":"Room-Runtime","spdxLicenses":[$APACHE_LICENSE]},
          {"groupId":"com.google.firebase","artifactId":"firebase-messaging","version":"26.0.0","spdxLicenses":[$APACHE_LICENSE]},
          {"groupId":"com.google.mlkit","artifactId":"text-recognition","version":"16.0.1","name":"text-recognition",
           "unknownLicenses":[{"name":"ML Kit Terms of Service","url":"https://developers.google.com/ml-kit/terms"}]},
          {"groupId":"com.squareup.okhttp3","artifactId":"okhttp","version":"5.5.1","name":"okhttp","spdxLicenses":[$APACHE_LICENSE]},
          {"groupId":"org.slf4j","artifactId":"slf4j-api","version":"2.0.19","name":"SLF4J API Module",
           "unknownLicenses":[{"name":"MIT","url":"https://opensource.org/license/mit"}]}
        ]
        """.trimIndent()

    private val APACHE_PATHS = setOf("licenses/material-symbols/LICENSE.txt", OpenSourceNotices.spdxPath(OpenSourceNotices.APACHE_2_0))

    val ASSETS: CreditsAssets =
        CreditsAssets { path ->
            when {
                path == OpenSourceNotices.LIBRARIES_PATH -> REPORT
                path.startsWith("licenses/fonts/") -> "${path.substringAfterLast('/').removeSuffix(".txt")}\n$OFL"
                path in APACHE_PATHS -> APACHE
                path == "licenses/notices/androidx.camera/camera-core.txt" -> LIBYUV
                path == "licenses/notices/org.slf4j/slf4j-api.txt" -> "Copyright (c) 2004-2023 QOS.ch"
                else -> null
            }
        }
}
