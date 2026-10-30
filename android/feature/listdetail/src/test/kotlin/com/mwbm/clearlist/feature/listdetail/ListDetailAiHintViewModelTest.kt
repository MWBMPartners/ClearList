package com.mwbm.clearlist.feature.listdetail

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
 * The list's AI hint (iOS `AIHintBanner`, ViewsComponentsAIHintBanner.swift and ViewsListDetailView.swift:351-354)
 * through the screen's view model: shown only while AI & Automation is on, and once dismissed, gone for good
 * (`clearlist.ai.hint.listdetail.dismissed`, which iOS keeps for every list), whatever AI & Automation does after.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailAiHintViewModelTest : ViewModelTestBase() {
    @Test
    fun `the hint shows only with AI & Automation on, and Dismiss Tip stores that it's gone`() =
        runTest {
            val screen = screen { it.insertList(groceries, listOf(milk)) }
            assertFalse(screen.vm.aiHint.value)
            settings.set(AppSetting.AI_ENABLED, true)
            runCurrent()
            assertTrue(screen.vm.aiHint.value)

            screen.vm.dismissAiHint()
            runCurrent()
            assertFalse(screen.vm.aiHint.value)
            assertTrue(settings[AppSetting.AI_HINT_LIST_DETAIL_DISMISSED])
            settings.set(AppSetting.AI_ENABLED, false)
            settings.set(AppSetting.AI_ENABLED, true)
            runCurrent()
            assertFalse(screen.vm.aiHint.value)
        }
}
