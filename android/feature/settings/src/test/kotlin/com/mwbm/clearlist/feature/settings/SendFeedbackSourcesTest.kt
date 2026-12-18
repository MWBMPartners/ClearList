package com.mwbm.clearlist.feature.settings

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Send Feedback's link against the Swift it comes from (ViewsSettingsView.swift:898-901; F8 §3,
 * docs/plans/designs/F8-suggestions-you-can-trust.md): this device's suggestion counts go under the email, read when it is tapped,
 * so a change on iOS fails here until Android follows.
 */
class SendFeedbackSourcesTest {
    private fun kotlin(file: String): String = File("src/main/kotlin/com/mwbm/clearlist/feature/settings/$file").readText()

    @Test
    fun `Send Feedback carries this device's suggestion counts, as iOS's does`() {
        val swift = IosSources.swift("ViewsSettingsView.swift")
        assertTrue("Link(destination: URL(string: SuggestionTally.onDevice.feedbackMail(" in swift)
        assertTrue("\"mailto:feedback@clearlist.app?subject=" in swift)
        assertTrue(
            "public fun feedbackMail(): String = SuggestionTallyStore.tally(settings).feedbackMail(FEEDBACK_MAIL)" in
                kotlin("SettingsViewModel.kt"),
        )
        val sheet = kotlin("SettingsSheet.kt")
        assertTrue("sendFeedback = { context.open(Intent(Intent.ACTION_SENDTO, viewModel.feedbackMail().toUri())) }," in sheet)
        assertTrue("internal const val FEEDBACK_MAIL: String = \"mailto:feedback@clearlist.app?subject=" in sheet)
    }
}
