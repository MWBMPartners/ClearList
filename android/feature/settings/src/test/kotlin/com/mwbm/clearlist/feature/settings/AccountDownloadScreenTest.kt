package com.mwbm.clearlist.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Account ▸ Download My Data (iOS `AccountDownloadRows`, `account-download-my-data`): in Account beside Delete Account for every
 * signed-in person, off while the export builds, with its result or failure in a note of its own, and not in Smart Inbox.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class AccountDownloadScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private fun show(
        download: AccountDownload,
        signedIn: Boolean = true,
    ) {
        val state =
            SettingsSamples.opened(ClearlistStyle.NATIVE, dark = false).let {
                if (signedIn) SettingsSamples.signedIn(ClearlistStyle.NATIVE, dark = false) else it
            }
        compose.showSettings(ClearlistStyle.NATIVE, dark = false) {
            SettingsFrame(state, subpages = SettingsSubpages(download = { download }))
        }
    }

    private fun present(id: String) = compose.onAllNodesWithTag(id).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `a signed in person can ask for the download`() {
        show(AccountDownload(export = { calls += "export" }))
        onRow().performScrollTo().assertIsEnabled().performClick()
        assertEquals(listOf("export"), calls)
        assertTrue(present(DELETE_ACCOUNT_TAG) && !present(ACCOUNT_DOWNLOAD_NOTE_TAG))
        assertTrue("it is not a Smart Inbox row", !present("inbox-settings-export"))
    }

    @Test
    fun `nobody signed out sees it`() {
        show(AccountDownload(), signedIn = false)
        assertTrue(!present(ACCOUNT_DOWNLOAD_TAG))
    }

    @Test
    fun `the row is off while the export builds`() {
        show(AccountDownload(busy = true))
        onRow().performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `a result or failure shows under the row`() {
        show(AccountDownload(message = "ClearList couldn't prepare your export. Check your connection and try again.", failure = true))
        onNodeWithTag(ACCOUNT_DOWNLOAD_NOTE_TAG).performScrollTo().assertIsDisplayed()
    }

    private fun onRow() = compose.onNodeWithTag(ACCOUNT_DOWNLOAD_TAG)

    private fun onNodeWithTag(tag: String) = compose.onNodeWithTag(tag)
}
