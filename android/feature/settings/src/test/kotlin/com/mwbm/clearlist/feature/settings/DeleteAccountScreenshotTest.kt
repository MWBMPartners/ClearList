package com.mwbm.clearlist.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.data.AppleAccountDeletion
import com.mwbm.clearlist.core.data.DeletionMethod
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Account ▸ Delete Account in each style, light and dark, beside docs/ios-reference/settings/ (tools/
 * ios_gallery_account.patch, tools/capture_ios_components.sh): the signed-in account section (settings-account) and with
 * a deletion pending (settings-account-pending), "Delete your Clearlist account permanently?" (settings-delete-confirm),
 * and the Delete Account sheet as it opens (settings-delete), sending (settings-delete-deleting), pending
 * (settings-delete-pending) and after a failed retry (settings-delete-error). iOS's account is an Apple one; Android's
 * samples are a Google account, so the sheet's words and button are Google's, and settings-delete-apple is the Apple
 * stopgap in Continue with Apple's place. Also M12f's "Back up unassigned personal lists?" (settings-backup). Written to
 * src/test/screenshots/settings/; `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class DeleteAccountScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun path(name: String) = "src/test/screenshots/settings/$name-${style.raw}-$mode.png"

    private fun capture(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.showSettings(style, dark, content)
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.captureRoot(path(name))
    }

    private fun sheet(state: DeleteAccountState) =
        capture(
            when {
                state.method != DeletionMethod.Google -> "settings-delete-apple"
                state.errorMessage != null -> "settings-delete-error"
                state.isDeleting -> "settings-delete-deleting"
                state.pending -> "settings-delete-pending"
                else -> "settings-delete"
            },
        ) {
            OverSettings({ SettingsFrame(SettingsSamples.account(style, dark)) }) { DeleteAccountSheet(state, DeleteAccountActions()) {} }
        }

    @Test
    fun account() = capture("settings-account") { SettingsFrame(SettingsSamples.account(style, dark)) }

    @Test
    fun accountPending() = capture("settings-account-pending") { SettingsFrame(SettingsSamples.account(style, dark, pending = true)) }

    /** Material's alert, a window of its own, over Settings. */
    @Test
    fun confirm() {
        compose.showSettings(style, dark) { SettingsFrame(SettingsSamples.account(style, dark), confirmingDelete = true) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.captureScreen(path("settings-delete-confirm"))
    }

    /** M12f: "Back up unassigned personal lists?", Material's alert over Settings. */
    @Test
    fun backup() {
        compose.showSettings(style, dark) { SettingsFrame(SettingsSamples.account(style, dark), confirmingBackup = true) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.captureScreen(path("settings-backup"))
    }

    @Test
    fun opened() = sheet(DeleteAccountState())

    @Test
    fun deleting() = sheet(DeleteAccountState(isDeleting = true, pending = true))

    @Test
    fun pending() = sheet(DeleteAccountState(pending = true))

    @Test
    fun error() = sheet(DeleteAccountState(pending = true, errorMessage = RETRY_ERROR))

    @Test
    fun apple() = sheet(DeleteAccountState(method = DeletionMethod.Apple(AppleAccountDeletion.NotYet())))

    companion object {
        /** tools/ios_gallery_account.patch's `settings-delete-error`. */
        const val RETRY_ERROR: String = "Supabase error 500: Account deletion could not finish. Keep this screen open and try again."

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
