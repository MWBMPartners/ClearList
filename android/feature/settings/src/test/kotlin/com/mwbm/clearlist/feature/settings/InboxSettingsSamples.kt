package com.mwbm.clearlist.feature.settings

import com.mwbm.clearlist.core.network.inbox.InboxNotifyPrefs
import com.mwbm.clearlist.core.network.inbox.InboxRule
import com.mwbm.clearlist.core.network.inbox.InboxSettings

/** What Settings ▸ Smart Inbox and Learned Rules show in the tests and screenshots. */
internal object InboxSettingsSamples {
    /** Signed in, consent given, smart filing on, the digest on at 07:30. */
    val on =
        InboxSettingsState(
            settings = InboxSettings(smartFiling = true, consentGiven = true, consentCurrentVersion = 2, retentionDays = 30),
            loaded = true,
            prefs = InboxNotifyPrefs(digest = true, digestTime = "07:30", urgentAlerts = true, timeZone = "Europe/London"),
            notifyLoaded = true,
        )

    /** The first visit: loaded, smart filing off, no consent yet. */
    val off =
        InboxSettingsState(
            settings = InboxSettings(consentCurrentVersion = 2, retentionDays = 90),
            loaded = true,
            notifyLoaded = true,
        )

    /** An export finished with one original missing: the section says so in the warning colour. */
    val exported =
        on.copy(
            dataMessage = "Your export is ready, but 1 original couldn't be downloaded. Export again to include it.",
            dataFailure = true,
        )

    val tesco =
        InboxRule(
            id = "aaaaaaaa-0000-4000-8000-000000000001",
            origin = "explicit",
            domain = "receipt",
            signal = "merchant",
            label = "Tesco",
            support = 5,
            version = 3,
            state = "active",
            explanation = "You said to always file receipts from Tesco.",
        )
    val youtube =
        InboxRule(
            id = "aaaaaaaa-0000-4000-8000-000000000002",
            origin = "learned",
            domain = "link",
            signal = "host",
            label = "youtube.com",
            fields = kotlinx.serialization.json.JsonObject(mapOf("list_hint" to kotlinx.serialization.json.JsonPrimitive("Watch later"))),
            support = 3,
            needed = 2,
            version = 1,
            state = "suggested",
            explanation =
                "Learned from 3 matching choices for links from youtube.com: file them in “Watch later”. Only a suggestion " +
                    "until you make this choice twice more. It expires on 18 June 2027 unless you make this choice again.",
        )
    val boots =
        InboxRule(
            id = "aaaaaaaa-0000-4000-8000-000000000003",
            origin = "explicit",
            domain = "receipt",
            signal = "merchant",
            label = "Boots",
            version = 2,
            state = "disabled",
            explanation = "You said to always file receipts from Boots. It is paused.",
        )
    val trainline =
        InboxRule(
            id = "aaaaaaaa-0000-4000-8000-000000000004",
            origin = "learned",
            domain = "booking",
            signal = "merchant",
            label = "Trainline",
            outcome = "dismiss",
            version = 1,
            state = "expired",
            explanation = "Learned from your earlier choices, but you haven't made this choice for 180 days.",
        )

    val rules =
        InboxRulesState(
            rules = listOf(tesco, youtube, boots, trainline),
            automation = true,
            loaded = true,
        )
    val empty = InboxRulesState(loaded = true)
    val offline =
        InboxRulesState(
            rules = listOf(tesco),
            loaded = true,
            message = "ClearList couldn't reach your rules. Check your connection and try again.",
        )
}
