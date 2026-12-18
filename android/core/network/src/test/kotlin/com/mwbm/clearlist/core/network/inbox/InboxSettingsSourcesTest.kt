package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The words, calls and numbers of the Smart Inbox settings, rules, export and notification models against the Swift they come from
 * (ServicesInboxSettings.swift, ServicesInboxRules.swift, ServicesInboxExport.swift, ServicesInboxNotify.swift), so a change on iOS fails
 * here until Android follows.
 */
class InboxSettingsSourcesTest {
    private val settings by lazy { IosSources.swift("ServicesInboxSettings.swift") }
    private val rules by lazy { IosSources.swift("ServicesInboxRules.swift") }
    private val export by lazy { IosSources.swift("ServicesInboxExport.swift") }
    private val notify by lazy { IosSources.swift("ServicesInboxNotify.swift") }

    private fun assertQuoted(
        source: String,
        vararg texts: String,
    ) {
        for (text in texts) assertTrue("\"$text\"" in source, "\"$text\" isn't in the iOS source")
    }

    @Test
    fun `the settings calls and sentences are iOS's`() {
        assertQuoted(settings, "inbox_get_settings", "inbox_set_settings", "inbox_grant_consent", "inbox_revoke_consent")
        assertQuoted(settings, "smart_filing", "default_lane", "auto_file", "retention_days", "p_settings", "p_version")
        assertQuoted(settings, InboxSettingsModel.READ_FAILED, InboxSettingsModel.SAVE_FAILED, InboxSettingsModel.UNAVAILABLE)
        assertTrue("static let retentionChoices = [0, 30, 90]" in settings)
        assertEquals(listOf(0, 30, 90), InboxSettings.RETENTION_CHOICES)
        assertTrue(
            "var retentionDays = 30" in settings && "var defaultLane = \"instant\"" in settings && "var autoFile = false" in settings,
        )
        // Withdrawing turns smart filing off here: revoke, then the switch.
        assertTrue(settings.indexOf("revokeConsent()") < settings.indexOf("[\"smart_filing\": false]"))
    }

    @Test
    fun `the notification calls and sentences are iOS's`() {
        assertQuoted(notify, "inbox_get_notify_prefs", "inbox_set_notify_prefs", "digest", "urgent_alerts", "digest_time", "p_prefs")
        assertQuoted(notify, InboxNotifyModel.READ_FAILED, InboxNotifyModel.SAVE_FAILED)
        assertTrue("var digestTime = \"08:00\"" in notify && "var urgentAlerts = true" in notify && "var digest = false" in notify)
    }

    @Test
    fun `the rules calls and every word are iOS's`() {
        assertQuoted(
            rules,
            "inbox_rules",
            "inbox_rule_edit",
            "inbox_rule_disable",
            "inbox_rule_reset",
            "inbox_rules_reset",
            "inbox_rule_from_action",
            "p_rule",
            "p_version",
            "p_changes",
            "p_disabled",
            "p_action",
            "p_outcome",
            "p_fields",
        )
        val text = rules
        val rule = InboxRule(id = "x", label = "L", domain = "link", fields = null)
        for (state in listOf("active", "suggested", "conflict", "disabled", "expired")) assertQuoted(text, InboxRulesText.stateLabel(state))
        for (action in InboxRulesText.Action.entries) assertQuoted(text, InboxRulesText.title(action))
        assertQuoted(text, "Suggest Dismissing", "File")
        assertTrue("\"File in \\u{201C}" in text || "\"File in \u201C\\(hint)\u201D\"" in text)
        assertEquals(
            "File in \u201Chint\u201D",
            InboxRulesText.target(
                rule.copy(
                    fields =
                        kotlinx.serialization.json.JsonObject(
                            mapOf(
                                "list_hint" to kotlinx.serialization.json.JsonPrimitive("hint"),
                            ),
                        ),
                ),
            ),
        )
        for (domain in listOf("Receipts from", "Recipes from", "Bookings from", "Links from")) {
            assertTrue(
                "\"$domain \\(rule.label)\"" in text,
            )
        }
        assertTrue("\"Filed by your rule: \\(text)\"" in text)
        assertQuoted(
            text,
            "That rule changed on another device. It has been reloaded.",
            "That rule is already gone.",
            "That rule can't be saved like that.",
            "ClearList can't make a rule from this item.",
            "ClearList couldn't reach your rules. Check your connection and try again.",
            InboxRulesText.SAVE_FAILED,
            InboxRulesText.READ_FAILED,
        )
        // The buttons each state offers, in iOS's order.
        for (
        (state, expected) in
        mapOf(
            "active" to "return [.edit, .pause, .reset]",
            "suggested" to "return [.use, .edit, .reset]",
            "conflict" to "return [.use, .edit, .reset]",
            "expired" to "return [.use, .reset]",
            "disabled" to "return [.resume, .reset]",
        )
        ) {
            assertTrue("case \"$state\": $expected" in text)
            assertEquals(
                expected.removePrefix("return [").removeSuffix("]").split(", ").map {
                    it.removePrefix(".")
                },
                InboxRulesText.actions(state).map { it.raw },
            )
        }
    }

    @Test
    fun `the export pages, limits and sentences are iOS's`() {
        assertTrue("static let pageSize = 25" in export && InboxExportBuilder.PAGE_SIZE == 25)
        assertTrue("static let maxPages = 400" in export && InboxExportBuilder.MAX_PAGES == 400)
        assertQuoted(export, "op", "export", "limit", "cursor", "imports", "more", "originals", "url", "expires_in", "owner_id", "account")
        assertTrue("/functions/v1/inbox-api" in export && InboxOriginalLinks.FUNCTION == "inbox-api")
        assertTrue("/rest/v1/rpc/inbox_delete_my_data" in export)
        assertQuoted(export, InboxDataModel.EXPORT_FAILED, InboxDataModel.DELETE_FAILED, InboxDataModel.DELETED)
        assertTrue("static let folderPrefix = \"${InboxExportFiles.FOLDER_PREFIX}\"" in export)
        assertTrue("static let jsonName = \"${InboxExportFiles.JSON_NAME}\"" in export)
        assertTrue("static let readmeName = \"${InboxExportFiles.README_NAME}\"" in export)
        // The README keeps iOS's first line and its two closing paragraphs (about filed records and keeping the file private); the
        // middle is Android's, because Android's zip holds the originals as files.
        assertTrue("ClearList Smart Inbox export" in export && InboxExportFiles.README.startsWith("ClearList Smart Inbox export"))
        val filed = "Records already filed into your lists and trips are not part of this file; they stay in ClearList."
        assertTrue(filed in export && filed in InboxExportFiles.README)
        assertTrue("Keep this file somewhere private. It can contain the full text of what you sent" in export)
        assertTrue("Keep this file somewhere private. It can contain the full text of what you sent" in InboxExportFiles.README)
        // The originals: the bounds, the reasons an original is left out, the folder and zip names, and the file names.
        assertTrue(
            "static let maxTotalBytes: Int64 = 200 * 1024 * 1024" in export && InboxExportBuilder.MAX_TOTAL_BYTES == 200L * 1024 * 1024,
        )
        assertTrue(
            "static let maxOriginalBytes: Int64 = 50 * 1024 * 1024" in export && InboxExportBuilder.MAX_ORIGINAL_BYTES == 50L * 1024 * 1024,
        )
        for (reason in InboxExportMissing.Reason.entries) assertTrue("\"${reason.text}\"" in export)
        assertTrue("static let originalsFolder = \"${InboxExportBuilder.ORIGINALS_FOLDER}\"" in export)
        assertTrue("static let contentName = \"${InboxExportFiles.CONTENT_NAME}\"" in export)
        for ((mime, extension) in listOf(
            "application/pdf" to "pdf",
            "image/jpeg" to "jpg",
            "image/webp" to "webp",
            "message/rfc822" to "eml",
            "x" to "bin",
        )) {
            assertTrue("\"$mime\"" in export || mime == "x")
            assertEquals(extension, InboxExportBuilder.fileExtension(mime))
        }
        // Delete asks the server first and leaves the device alone when that fails.
        assertTrue(export.indexOf("try await api.deleteMyData()") < export.indexOf("forgetDevice()"))
    }
}
