package com.mwbm.clearlist.shortcuts

import android.content.Context
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.MainActivity
import com.mwbm.clearlist.R
import com.mwbm.clearlist.core.data.AppIntent
import com.mwbm.clearlist.core.data.AppIntentRequest
import com.mwbm.clearlist.core.network.DeepLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser
import java.net.URLEncoder
import com.mwbm.clearlist.feature.analytics.R as AnalyticsR
import com.mwbm.clearlist.feature.listdetail.R as ListDetailR
import com.mwbm.clearlist.feature.settings.R as SettingsR

/**
 * The app's shortcuts.xml as the launcher and Google Assistant read it (M13c): the static Start Shopping shortcut, and
 * one App Action per intent of iOS's ([AppIntent]), each opening the app's Activity on its link with iOS's parameters;
 * every phrase names only its intent's parameters and says every one it needs, and its link runs that intent; and the
 * phrases AI Shortcuts Pack and the AI hints tell people to say are ones Assistant knows.
 */
@RunWith(AndroidJUnit4::class)
class AppShortcutsXmlTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private class Parameter(
        val name: String,
        val key: String,
        val type: String,
        val required: Boolean,
    )

    private class Capability(
        val name: String,
        val phrases: List<String>,
        val action: String,
        val targetPackage: String,
        val targetClass: String,
        val template: String,
        val parameters: List<Parameter>,
    )

    private class StaticShortcut(
        val id: String,
        val shortLabel: String,
        val longLabel: String,
        val icon: Int,
        val action: String,
        val targetClass: String,
        val data: String,
    )

    private var shortcuts = mutableListOf<StaticShortcut>()
    private var capabilities = mutableListOf<Capability>()

    init {
        read(context.resources.getXml(R.xml.shortcuts))
    }

    private fun XmlResourceParser.android(name: String): String = getAttributeValue(ANDROID, name).orEmpty()

    private fun XmlResourceParser.androidResource(name: String): Int = getAttributeResourceValue(ANDROID, name, 0)

    private fun read(parser: XmlResourceParser) {
        var capability: Capability? = null
        var shortcut: Triple<String, Int, Int>? = null
        var icon = 0
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.END_TAG && parser.name == "capability") capabilities += checkNotNull(capability)
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "shortcut" -> {
                    shortcut =
                        Triple(
                            parser.android("shortcutId"),
                            parser.androidResource("shortcutShortLabel"),
                            parser.androidResource("shortcutLongLabel"),
                        )
                    icon = parser.androidResource("icon")
                    capability = null
                }
                "capability" -> {
                    val phrases = parser.getAttributeResourceValue(RES_AUTO, "queryPatterns", 0)
                    capability =
                        Capability(parser.android("name"), context.resources.getStringArray(phrases).toList(), "", "", "", "", emptyList())
                    shortcut = null
                }
                "intent" ->
                    if (capability != null) {
                        capability =
                            Capability(
                                capability.name,
                                capability.phrases,
                                parser.android("action"),
                                parser.android("targetPackage"),
                                parser.android("targetClass"),
                                "",
                                emptyList(),
                            )
                    } else {
                        val (id, short, long) = checkNotNull(shortcut)
                        shortcuts +=
                            StaticShortcut(
                                id,
                                context.getString(short),
                                context.getString(long),
                                icon,
                                parser.android("action"),
                                parser.android("targetClass"),
                                parser.android("data"),
                            )
                    }
                "url-template" -> capability = checkNotNull(capability).copy(template = parser.android("value"))
                "parameter" ->
                    capability =
                        checkNotNull(capability).copy(
                            parameters =
                                capability.parameters +
                                    Parameter(
                                        parser.android("name"),
                                        parser.android("key"),
                                        parser.android("mimeType"),
                                        parser.getAttributeBooleanValue(ANDROID, "required", false),
                                    ),
                        )
            }
        }
    }

    private fun Capability.copy(
        template: String = this.template,
        parameters: List<Parameter> = this.parameters,
    ) = Capability(name, phrases, action, targetPackage, targetClass, template, parameters)

    /** iOS's id as an App Action's custom intent: `AddToGroceryList` → `custom.actions.intent.ADD_TO_GROCERY_LIST`. */
    private fun capabilityName(intent: AppIntent) = "custom.actions.intent." + intent.name

    @Test
    fun `the static shortcut is Start Shopping, opening its link in the app`() {
        val start = shortcuts.single()
        assertEquals(AppIntent.START_SHOPPING.id, start.id)
        assertEquals(AppIntent.START_SHOPPING.shortTitle, start.shortLabel)
        assertEquals(AppIntent.START_SHOPPING.title, start.longLabel)
        assertEquals(R.drawable.ic_shortcut_start_shopping, start.icon)
        assertEquals("android.intent.action.VIEW", start.action)
        assertEquals(MainActivity::class.java.name, start.targetClass)
        assertEquals(AppIntent.START_SHOPPING.link(), start.data)
    }

    @Test
    fun `every intent of iOS's is an App Action opening the app on its link, with iOS's parameters`() {
        assertEquals(AppIntent.entries.map(::capabilityName), capabilities.map { it.name })
        for (intent in AppIntent.entries) {
            val capability = capabilities.single { it.name == capabilityName(intent) }
            assertEquals("android.intent.action.VIEW", capability.action)
            assertEquals(context.packageName, capability.targetPackage)
            assertEquals(MainActivity::class.java.name, capability.targetClass)
            val names = intent.required + intent.optional
            val query = if (names.isEmpty()) "" else names.joinToString(",", "{?", "}")
            assertEquals(intent.id, "clearlist://shortcut/${intent.id}$query", capability.template)
            assertEquals(intent.id, names, capability.parameters.map { it.name })
            assertTrue(capability.parameters.all { it.key == it.name })
            assertEquals(intent.id, intent.required, capability.parameters.filter { it.required }.map { it.name })
            for (parameter in capability.parameters) {
                val type = if (parameter.name == "days") "https://schema.org/Number" else "https://schema.org/Text"
                assertEquals("${intent.id} ${parameter.name}", type, parameter.type)
            }
        }
    }

    private val placeholder = Regex("""\$(\w+)""")

    @Test
    fun `every phrase says what its intent needs, and its link runs that intent`() {
        for (intent in AppIntent.entries) {
            val capability = capabilities.single { it.name == capabilityName(intent) }
            assertTrue(intent.id, capability.phrases.isNotEmpty())
            for (phrase in capability.phrases) {
                val said = placeholder.findAll(phrase).map { it.groupValues[1] }.toList()
                assertTrue(phrase, said.all { name -> capability.parameters.any { it.name == name } })
                assertTrue(phrase, intent.required.all { it in said })
                // Assistant fills the template with what was said.
                val values = said.associateWith { if (it == "days") "5" else "x $it" }
                val query = values.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8").replace("+", "%20")}" }
                val link = capability.template.substringBefore('{') + if (query.isEmpty()) "" else "?$query"
                val request = AppIntentRequest.of(DeepLink.parse(link) as DeepLink.Shortcut)
                assertEquals(phrase, AppIntentRequest(intent, values), request)
            }
        }
    }

    /** The App Action a spoken [phrase] ("pack for a 5 day trip to Lisbon") matches, if any. */
    private fun heard(phrase: String): AppIntent? =
        AppIntent.entries.firstOrNull { intent ->
            capabilities.single { it.name == capabilityName(intent) }.phrases.any { pattern ->
                val regex = pattern.split(placeholder).joinToString(".+") { Regex.escape(it) }
                Regex(regex, RegexOption.IGNORE_CASE).matches(phrase)
            }
        }

    /** What [text] tells people to say: each quoted "Hey Google, … in Clearlist" (or a hint's "… in Clearlist"). */
    private fun phrases(text: String): List<String> =
        Regex("""(?:Hey Google, )?([^'"“”]+?) in Clearlist""").findAll(text).map { it.groupValues[1].trim() }.toList()

    @Test
    fun `the phrases AI Shortcuts Pack and the AI hints give are App Actions`() {
        val told =
            mapOf(
                SettingsR.string.ai_trip_step_1 to AppIntent.GENERATE_PACKING_LIST,
                SettingsR.string.ai_trip_step_2 to AppIntent.GENERATE_PACKING_LIST,
                SettingsR.string.ai_trip_step_3 to AppIntent.GENERATE_PACKING_LIST,
                SettingsR.string.ai_weekly_step_1 to AppIntent.READ_GROCERY_LIST,
                SettingsR.string.ai_weekly_step_2 to AppIntent.START_SHOPPING,
                SettingsR.string.ai_budget_step_1 to AppIntent.GROCERY_SPENDING,
                SettingsR.string.ai_budget_step_2 to AppIntent.GET_SPENDING_DATA,
                ListDetailR.string.ai_hint_list to AppIntent.ADD_TO_GROCERY_LIST,
                AnalyticsR.string.ai_hint_analytics to AppIntent.GROCERY_SPENDING,
            )
        for ((text, intent) in told) {
            val said = phrases(context.getString(text))
            assertEquals(context.getString(text), 1, said.size)
            assertEquals(said.single(), intent, heard(said.single()))
        }
        // Each card names its actions by iOS's titles.
        assertEquals(AppIntent.GENERATE_PACKING_LIST.title, context.getString(SettingsR.string.ai_trip_tag))
        assertEquals(AppIntent.READ_GROCERY_LIST.title, context.getString(SettingsR.string.ai_weekly_tag_read))
        assertEquals(AppIntent.START_SHOPPING.title, context.getString(SettingsR.string.ai_weekly_tag_shop))
        assertEquals(AppIntent.GROCERY_SPENDING.title, context.getString(SettingsR.string.ai_budget_tag_spending))
        assertEquals(AppIntent.GET_SPENDING_DATA.title, context.getString(SettingsR.string.ai_budget_tag_data))
        assertEquals(AppIntent.GET_FULL_ANALYTICS_EXPORT.title, context.getString(SettingsR.string.ai_export_tag))
        // And the launcher's shortcut the weekly shop names.
        assertTrue(context.getString(SettingsR.string.ai_weekly_step_3).contains("'${AppIntent.START_SHOPPING.shortTitle}'"))
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"
        const val RES_AUTO = "http://schemas.android.com/apk/res-auto"
    }
}
