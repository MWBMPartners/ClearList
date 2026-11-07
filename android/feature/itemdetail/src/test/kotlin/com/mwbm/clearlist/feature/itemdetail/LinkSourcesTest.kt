package com.mwbm.clearlist.feature.itemdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Links on items against the Swift they come from (holiday plan M1: ViewsItemLinkSection.swift,
 * ViewsComponentsItemRow.swift, ViewsListDetailView.swift), so a change on iOS fails here until Android follows: each
 * string and each accessibility identifier, and the metrics the design pins.
 */
class LinkSourcesTest {
    private val module = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
    private val android = generateSequence(module) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    private fun strings(path: String): Map<String, String> {
        val nodes =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File(android, path))
                .getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to node.textContent.replace("\\'", "'")
        }
    }

    private val strings =
        strings("feature/itemdetail/src/main/res/values/strings.xml") +
            strings("feature/listdetail/src/main/res/values/strings.xml") +
            strings("core/designsystem/src/main/res/values/strings.xml")

    private fun swift(file: String): String = File(android.parentFile, "ios/Clearlist/$file").readText()

    private fun kotlin(path: String): String = File(android, path).readText()

    private val section = "ViewsItemLinkSection.swift"
    private val row = "ViewsComponentsItemRow.swift"
    private val screen = "ViewsListDetailView.swift"

    @Test
    fun `the link strings are iOS's words`() {
        val table =
            listOf(
                listOf("link_title", section, "Text(\"Link\")", "Link"),
                listOf("link_add", section, "Label(\"Add Link\", systemImage: \"link\")", "Add Link"),
                listOf("link_placeholder", section, "TextField(\"Paste or type a link\", text: \$draft)", "Paste or type a link"),
                listOf("link_error", section, "Text(\"Enter a link starting with https://\")", "Enter a link starting with https://"),
                listOf("link_open", section, ".accessibilityLabel(\"Open Link\")", "Open Link"),
                listOf("link_options", section, ".accessibilityLabel(\"Link Options\")", "Link Options"),
                listOf("link_edit", section, "Label(\"Edit Link\", systemImage: \"pencil\")", "Edit Link"),
                listOf("link_copy", section, "Label(\"Copy Link\", systemImage: \"doc.on.doc\")", "Copy Link"),
                listOf("link_remove", section, "Label(\"Remove Link\", systemImage: \"trash\")", "Remove Link"),
                listOf("link_preview_hint", section, ".accessibilityHint(\"Opens the page\")", "Opens the page"),
                listOf("item_link_open_host", row, ".accessibilityLabel(\"Open \\(host)\")", "Open %1\$s"),
                listOf("menu_open_link", screen, "Button(\"Open Link\") { linkTarget = LinkTarget(url: url) }", "Open Link"),
                listOf("menu_open_link", screen, "Label(\"Open Link\", systemImage: \"safari\")", "Open Link"),
                listOf("add_bar_adding_link", screen, ".accessibilityLabel(\"Adding link\")", "Adding link"),
            )
        for ((name, file, source, text) in table) {
            assertTrue("$name: `$source` isn't in $file", source in swift(file))
            assertEquals(name, text, strings[name])
        }
    }

    @Test
    fun `the link identifiers are iOS's`() {
        val iosIds =
            mapOf(
                section to
                    listOf(
                        "item-link-add",
                        "item-link-field",
                        "item-link-paste",
                        "item-link-error",
                        "item-link-open",
                        "item-link-menu",
                        "item-link-preview",
                    ),
                row to listOf("item-link-\\(itemName)"),
                screen to listOf("add-item-link-progress"),
            )
        for ((file, ids) in iosIds) for (id in ids) assertTrue("$id isn't in $file", "accessibilityIdentifier(\"$id\")" in swift(file))
        val code =
            kotlin("feature/itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/LinkSection.kt") +
                kotlin("core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/component/LinkChip.kt") +
                kotlin("core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/component/AddItemBar.kt")
        for (id in iosIds.values.flatten().filter { '\\' !in it }) assertTrue("$id isn't tagged on Android", "testTag(\"$id\")" in code)
        assertTrue("item-link-\$itemName" in code)
    }

    @Test
    fun `the link metrics are iOS's`() {
        val chip = swift(row)
        for (line in listOf(
            ".frame(width: 14, height: 14)",
            "cornerRadius: 3",
            ".frame(maxWidth: 140)",
            "isChecked ? 0.45 : 1",
            ".app(size: 12, weight: .medium)",
        )) {
            assertTrue("`$line` isn't in the row", line in chip)
        }
        val card = swift(section)
        for (line in listOf("frame(height: 160)", "cornerRadius: 12", ".lineLimit(3)", "frame(width: 20, height: 20)", "Text(\"Link\")")) {
            assertTrue("`$line` isn't in the section", line in card)
        }
        val code = kotlin("core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/component/LinkChip.kt")
        for (line in listOf("size(14.dp)", "RoundedCornerShape(3.dp)", "140.dp", "0.45f", "appText(12f")) {
            assertTrue(
                "`$line` isn't in LinkChip",
                line in code,
            )
        }
        val section = kotlin("feature/itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/LinkSection.kt")
        for (line in listOf("height(160.dp)", "RoundedCornerShape(12.dp)", "maxLines = 3", "size(20.dp)")) {
            assertTrue("`$line` isn't in LinkSection", line in section)
        }
    }
}
