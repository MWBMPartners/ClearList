package com.mwbm.clearlist.feature.analytics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Analytics' AI hint (iOS `AIHintBanner`, ViewsAnalyticsView.swift:70-73) through the tab's view model: only while AI &
 * Automation is on, and once dismissed gone for good (`clearlist.ai.hint.analytics.dismissed`), apart from the list's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AnalyticsAiHintTest : AnalyticsTestBase() {
    @Test
    fun `the hint shows only with AI & Automation on, and Dismiss Tip stores that it's gone`() =
        runTest {
            database()
            val vm = analytics()
            runCurrent()
            assertFalse(vm.aiHint.value)
            settings.set(AppSetting.AI_ENABLED, true)
            runCurrent()
            assertTrue(vm.aiHint.value)
            // The list's hint dismissed doesn't dismiss this one.
            settings.set(AppSetting.AI_HINT_LIST_DETAIL_DISMISSED, true)
            runCurrent()
            assertTrue(vm.aiHint.value)

            vm.dismissAiHint()
            runCurrent()
            assertFalse(vm.aiHint.value)
            assertTrue(settings[AppSetting.AI_HINT_ANALYTICS_DISMISSED])
        }
}
