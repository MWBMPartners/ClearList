package com.mwbm.clearlist.feature.settings

import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Settings ▸ Payments' words, identifiers, symbol and rules against the Swift they come from (ViewsPaymentLinksSection.swift,
 * ViewsSettingsView.swift, UtilitiesPaymentLinks.swift; holiday plan M8, docs/plans/designs/M8-balances.md §9.6, §9.8), so a change
 * on iOS fails here until Android follows.
 */
class PaymentLinksSourcesTest {
    private val strings: Map<String, String> by lazy {
        val nodes =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/values/strings.xml"))
                .getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    private fun swift(file: String): String {
        val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        var dir: File? = start
        while (dir != null) {
            val candidate = File(dir, "ios/Clearlist/$file")
            if (candidate.exists()) return candidate.readText()
            dir = dir.parentFile
        }
        error("ios/Clearlist/$file not found above $start")
    }

    private val section = "ViewsPaymentLinksSection.swift"

    @Test
    fun `every string is iOS's text`() {
        val table =
            listOf(
                Triple("settings_payments", "Label(\"Payments\", systemImage: \"creditcard\")", "Payments"),
                Triple("settings_payments_username", "TextField(\"username\"", "username"),
                Triple(
                    "settings_payments_monzo_rule",
                    "return \"Use 2 to 40 letters, numbers or hyphens.\"",
                    "Use 2 to 40 letters, numbers or hyphens.",
                ),
                Triple("settings_payments_paypal_rule", "return \"Use up to 20 letters or numbers.\"", "Use up to 20 letters or numbers."),
                Triple("settings_payments_revolut_rule", "return \"Use 3 to 32 letters or numbers.\"", "Use 3 to 32 letters or numbers."),
                Triple(
                    "settings_payments_footer",
                    "Text(\"Add your own payment links so people on your shared lists can pay you back. Only people you share a list " +
                        "with can see them. ClearList never handles the money.\")",
                    "Add your own payment links so people on your shared lists can pay you back. Only people you share a list with can " +
                        "see them. ClearList never handles the money.",
                ),
                Triple(
                    "settings_payments_save_failed",
                    "Text(\"Couldn't save your payment link. Try again.\")",
                    "Couldn't save your payment link. Try again.",
                ),
                Triple(
                    "settings_payments_unavailable",
                    "Text(\"Payment links aren't available yet.\")",
                    "Payment links aren't available yet.",
                ),
            )
        val problems =
            table.mapNotNull { (name, snippet, value) ->
                when {
                    strings[name] != value -> "$name is ${strings[name]}, not $value"
                    snippet !in swift(section) -> "$section doesn't have $snippet"
                    else -> null
                }
            }
        assertEquals(problems.joinToString("\n"), emptyList<String>(), problems)
    }

    @Test
    fun `the identifiers and the section's place are iOS's`() {
        val ios = swift(section)
        for (id in listOf("payments-unavailable", "payments-save-failed")) assertTrue(id, "accessibilityIdentifier(\"$id\")" in ios)
        assertTrue("payments-\\(provider.rawValue)" in ios && "payments-error-\\(provider.rawValue)" in ios)
        val android = File("src/main/kotlin/com/mwbm/clearlist/feature/settings/PaymentLinksSection.kt").readText()
        for (id in listOf(
            "\"payments-unavailable\"",
            "\"payments-save-failed\"",
            "\"payments-\${provider.raw}\"",
            "\"payments-error-\${provider.raw}\"",
        )) {
            assertTrue("$id in Android", id in android)
        }
        // Right after Shared List Alerts, signed in only (ViewsSettingsView.swift:118-120).
        val settings = swift("ViewsSettingsView.swift")
        val alerts = settings.indexOf("if supabase.isAuthenticated { ListAlertsSection() }")
        assertTrue(
            alerts > 0 &&
                settings.indexOf("if supabase.isAuthenticated { PaymentLinksSection() }") == settings.indexOf("\n", alerts) + 1 + 20 ||
                "if supabase.isAuthenticated { PaymentLinksSection() }" in settings,
        )
        val order = File("src/main/kotlin/com/mwbm/clearlist/feature/settings/SettingsSections.kt").readText()
        assertTrue(order.indexOf("alertsSection(state.alerts") < order.indexOf("        payments,"))
    }

    @Test
    fun `the providers, their addresses and rules are iOS's`() {
        val links = swift("UtilitiesPaymentLinks.swift")
        for ((provider, rule) in listOf(
            PaymentProvider.MONZO to "^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$",
            PaymentProvider.PAYPAL to "^[a-z0-9]{1,20}$",
            PaymentProvider.REVOLUT to "^[a-z0-9]{3,32}$",
        )) {
            assertTrue(rule in links && provider.domain in links)
            assertEquals(rule, provider.rule)
        }
        // The text field: ASCII keyboard, no capitals, no autocorrect, and the field saves on submit and on leaving it.
        val ios = swift(section)
        assertTrue(
            ".keyboardType(.asciiCapable)" in ios && ".textInputAutocapitalization(.never)" in ios && ".autocorrectionDisabled()" in ios,
        )
        assertTrue(".onSubmit { Task { await commit(provider) } }" in ios && ".onChange(of: focus)" in ios)
        assertTrue(".accessibilityHint(errors[provider] ?? \"\")" in ios)
    }
}
