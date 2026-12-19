package com.mwbm.clearlist.feature.settings

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Settings ▸ Smart Inbox, Learned Rules and Capture Shortcuts against the Swift they come from (ViewsInboxSettingsSection.swift,
 * ViewsInboxRulesView.swift, ViewsInboxCaptureHelp.swift, ViewsSettingsView.swift), so a change on iOS fails here until Android follows.
 * The Capture Shortcuts steps and the digest's time picker are Android's own and are not pinned word for word.
 */
class InboxSettingsSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read("src/main/res/values/strings_inbox.xml") }
    private val section by lazy { IosSources.swift("ViewsInboxSettingsSection.swift") }
    private val rules by lazy { IosSources.swift("ViewsInboxRulesView.swift") }
    private val help by lazy { IosSources.swift("ViewsInboxCaptureHelp.swift") }
    private val views by lazy { section + rules + help }

    /** Android's own words, with the reason. Everything else in the file is in the iOS views, apart from the two that differ in one word. */
    private val androidOwn =
        setOf(
            // The digest time's dialog (iOS's compact date picker has none).
            "inbox_settings_digest_time_title",
            "inbox_settings_digest_time_save",
        )

    @Test
    fun `every string is iOS's text or says it is Android's own`() {
        val problems = mutableListOf<String>()
        for ((name, text) in strings) {
            when {
                name in androidOwn -> Unit
                // Capture Shortcuts' steps are Android's (the Action Button and Back Tap are iPhone's); the page's title is iOS's.
                name.startsWith("inbox_help_") && name != "inbox_help_title" -> Unit
                // iOS says "this iPhone"; the rest is word for word.
                name == "inbox_settings_delete_message" ->
                    if ("\"${text.replace("this phone", "this iPhone")}\"" !in section) problems += "$name: $text"
                name == "inbox_rules_reset_title" ->
                    if ("\"${text.replace("%1\$s", "\\(resetting?.label ?? \"\")")}\"" !in rules) problems += "$name: $text"
                else -> if ("\"$text\"" !in views) problems += "$name: \"$text\" isn't in the iOS views"
            }
        }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
        assertTrue("found only ${strings.size} strings", strings.size > 50)
    }

    @Test
    fun `the iOS owner review consent words are the same`() {
        assertTrue("static let consentTitle = \"${strings.getValue("inbox_settings_consent_title")}\"" in section)
        assertTrue("static let consentMessage = \"${strings.getValue("inbox_settings_consent_message")}\"" in section)
        assertTrue("static let retentionNote = \"${strings.getValue("inbox_settings_retention_note")}\"" in section)
    }

    @Test
    fun `the identifiers are iOS's and Android tags every one`() {
        val android =
            listOf("InboxSettingsSection.kt", "InboxRulesPage.kt", "InboxCaptureHelpPage.kt")
                .joinToString("\n") { File("src/main/kotlin/com/mwbm/clearlist/feature/settings/$it").readText() }
        val settingsIds =
            listOf(
                "inbox-smart-filing",
                "inbox-lane",
                "inbox-auto-file",
                "inbox-withdraw-consent",
                "inbox-settings-note",
                "inbox-digest",
                "inbox-digest-time",
                "inbox-urgent-alerts",
                "inbox-notify-note",
                "inbox-settings-retention",
                "inbox-settings-retention-note",
                "inbox-settings-delete",
                "inbox-settings-data-note",
            )
        for (id in settingsIds) {
            assertTrue("iOS: $id", "accessibilityIdentifier(\"$id\")" in section)
            assertTrue("Android: $id", "\"$id\"" in android)
        }
        for (id in listOf("inbox-rules-link", "inbox-rules-list", "inbox-rules-empty", "inbox-rules-note", "inbox-rules-reset-all")) {
            assertTrue("iOS: $id", "accessibilityIdentifier(\"$id\")" in rules)
            assertTrue("Android: $id", "\"$id\"" in android)
        }
        for (id in listOf("inbox-rules-edit-outcome", "inbox-rules-edit-list", "inbox-rules-edit-save", "inbox-rules-edit-cancel")) {
            assertTrue("iOS: $id", "accessibilityIdentifier(\"$id\")" in rules)
            assertTrue("Android: $id", "\"$id\"" in android)
        }
        for (id in listOf("inbox-settings-shortcuts-link", "inbox-settings-shortcuts-help")) {
            assertTrue("iOS: $id", "accessibilityIdentifier(\"$id\")" in help)
            assertTrue("Android: $id", "\"$id\"" in android)
        }
        // The per-rule identifiers, each ending in the lower case rule id, and the per-topic ones.
        for (prefix in listOf("row", "state", "explanation")) {
            assertTrue("iOS: $prefix", "accessibilityIdentifier(\"inbox-rules-$prefix-\\(id)\")" in rules)
            assertTrue("Android: $prefix", "\"inbox-rules-$prefix-\$id\"" in android)
        }
        assertTrue("accessibilityIdentifier(\"inbox-rules-\\(action.rawValue)-\\(id)\")" in rules)
        assertTrue("\"inbox-rules-\${action.raw}-\$id\"" in android)
        assertTrue("case use, edit, pause, resume, reset" in IosSources.swift("ServicesInboxRules.swift"))
        assertTrue("accessibilityIdentifier(\"inbox-settings-shortcuts-\\(topic.id)\")" in help)
        assertTrue("\"inbox-settings-shortcuts-\${topic.id}\"" in android)
    }

    @Test
    fun `Download My Data is in Account before Delete Account, for every signed in person, and not in Smart Inbox`() {
        val settings = IosSources.swift("ViewsSettingsView.swift")
        val download = IosSources.swift("ViewsAccountDownloadRows.swift")
        assertTrue("Label(\"Download My Data\"" in download && "Label(\"Download My Data\"" !in section)
        for (id in listOf("account-download-my-data", "account-download-my-data-note")) {
            assertTrue("iOS: $id", "accessibilityIdentifier(\"$id\")" in download)
            assertTrue(
                "Android: $id",
                "\"$id\"" in File("src/main/kotlin/com/mwbm/clearlist/feature/settings/AccountDownloadRows.kt").readText(),
            )
        }
        val actions = settings.indexOf("private var accountActionsSection")
        val signOut = settings.indexOf("Button(\"Sign Out\"", actions)
        val rows = settings.indexOf("AccountDownloadRows()", actions)
        val delete = settings.indexOf("Button(\"Delete Account…\"", actions)
        assertTrue(signOut in 1 until rows && rows < delete)
        // iOS shows the row inside the signed in group only; Android's section is null when signed out.
        assertTrue(settings.indexOf("if supabase.isAuthenticated {", actions) in 1 until rows)
        val order = File("src/main/kotlin/com/mwbm/clearlist/feature/settings/SettingsSections.kt").readText()
        assertTrue(order.indexOf("signOut, resume, resumeNote, downloadRow, downloadNote, delete") > 0)
        assertEquals("Download My Data", AndroidStrings.read("src/main/res/values/strings.xml").getValue("settings_download_my_data"))
    }

    @Test
    fun `the section comes right after Payments and shows for a signed in person only`() {
        val settings = IosSources.swift("ViewsSettingsView.swift")
        val payments = settings.indexOf("if supabase.isAuthenticated { PaymentLinksSection() }")
        val inbox = settings.indexOf("if supabase.isAuthenticated { InboxSettingsSection() }")
        val appearance = settings.indexOf("appearanceSection\n", inbox)
        assertTrue(payments in 1 until inbox && inbox < appearance)
        val order = File("src/main/kotlin/com/mwbm/clearlist/feature/settings/SettingsSections.kt").readText()
        assertTrue(
            order.indexOf("        payments,") < order.indexOf("        inbox,") &&
                order.indexOf("        inbox,") < order.indexOf("appearanceSection("),
        )
    }

    @Test
    fun `the rows come in iOS's order with iOS's conditions`() {
        val android = File("src/main/kotlin/com/mwbm/clearlist/feature/settings/InboxSettingsSection.kt").readText()
        val ios =
            listOf("inbox-smart-filing", "inbox-lane", "inbox-auto-file", "inbox-digest", "inbox-urgent-alerts", "inbox-settings-retention")
        assertEquals(ios, ios.sortedBy { section.indexOf("accessibilityIdentifier(\"$it\")") })
        assertEquals(ios, ios.sortedBy { android.indexOf("\"$it\"") })
        // Lane, auto filing, rules, the digest and urgent alerts only while smart filing is on; retention once the settings are read.
        assertTrue("if model.settings.smartFiling {" in section && "if (settings.smartFiling) {" in android)
        assertTrue("if model.isLoaded {" in section && "if (state.loaded) {" in android)
        assertTrue("if notify.prefs.digest {" in section && "if (state.prefs.digest) {" in android)
        assertTrue("if model.settings.consentGiven {" in section && "if (settings.consentGiven) {" in android)
        // Smart filing needs a loaded, idle, available account; the digest and alerts a loaded, idle notification state.
        assertTrue(".disabled(!model.isLoaded || model.isSaving || !model.settings.ingestAvailable)" in section)
        assertTrue("enabled = state.loaded && !state.saving && settings.ingestAvailable" in android)
        assertTrue(".disabled(model.isSaving || !model.settings.autoFileAvailable)" in section)
        assertTrue("enabled = !state.saving && settings.autoFileAvailable" in android)
        assertTrue(".disabled(!notify.isLoaded || notify.isSaving)" in section)
        assertTrue("enabled = state.notifyLoaded && !state.saving" in android)
    }

    @Test
    fun `retention offers the choices the server accepts`() {
        assertTrue("static let retentionChoices = [0, 30, 90]" in IosSources.swift("ServicesInboxSettings.swift"))
        assertEquals(listOf(0, 30, 90), com.mwbm.clearlist.core.network.inbox.InboxSettings.RETENTION_CHOICES)
        assertTrue(
            "Text(\"Don't Keep\").tag(0)" in section && "Text(\"30 Days\").tag(30)" in section && "Text(\"90 Days\").tag(90)" in section,
        )
    }

    @Test
    fun `the rules rows show iOS's lines and buttons`() {
        // The scope, then its state; the target; the server's explanation; the buttons in the order the state gives.
        val scope = rules.indexOf("Text(InboxRulesText.scope(rule))")
        val label = rules.indexOf("Text(InboxRulesText.stateLabel(rule.state))")
        val target = rules.indexOf("Text(InboxRulesText.target(rule))")
        val explanation = rules.indexOf("Text(rule.explanation)")
        assertTrue(scope in 0 until label && label < target && target < explanation)
        assertTrue("role: action == .reset ? .destructive : nil" in rules)
        assertTrue("foregroundStyle(rule.state == \"active\" ? Color.secondary : Color.warningText)" in rules)
        // iOS's two footers, by whether automation is on, and the Reset All section only while there are rules.
        assertTrue("model.automation" in rules && "if !model.rules.isEmpty {" in rules)
        assertTrue("if model.isLoaded && model.rules.isEmpty {" in rules)
    }
}
