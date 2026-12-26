package com.mwbm.clearlist.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The classes and methods the app runs from a cold start to Home and into a list, compiled ahead of time on install
 * (the baseline profile) and placed first in the dex (its start-up profile). Run on the emulator or a phone with
 * `./gradlew :app:generateBaselineProfile` (docs/PERFORMANCE.md): it writes `app/src/release/generated/baselineProfiles/`,
 * which is committed, so release builds ship it without a device.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startupAndFirstList() =
        rule.collect(packageName = PACKAGE_NAME, includeInStartupProfile = true) {
            pressHome()
            startActivityAndWait()
            reachHome()
            openStarterList()
        }

    /** V2's pages. Not in the start-up profile: they don't belong first in the dex. */
    @Test
    fun v2Pages() =
        rule.collect(packageName = PACKAGE_NAME) {
            pressHome()
            startActivityAndWait()
            reachHome()
            turnOnV2()
            openStarterList()
            visitPages()
        }
}
