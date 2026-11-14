package com.mwbm.clearlist.feature.itemdetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
                listOf("item_link", section, "Text(\"Link\")", "Link"),
                listOf("item_add_link", section, "Label(\"Add Link\", systemImage: \"link\")", "Add Link"),
                listOf("item_link_placeholder", section, "TextField(\"Paste or type a link\", text: \$draft)", "Paste or type a link"),
                listOf(
                    "item_link_invalid",
                    section,
                    "Text(\"Enter a link starting with https://\")",
                    "Enter a link starting with https://",
                ),
                listOf("item_open_link", section, ".accessibilityLabel(\"Open Link\")", "Open Link"),
                listOf("item_link_options", section, ".accessibilityLabel(\"Link Options\")", "Link Options"),
                listOf("item_edit_link", section, "Label(\"Edit Link\", systemImage: \"pencil\")", "Edit Link"),
                listOf("item_copy_link", section, "Label(\"Copy Link\", systemImage: \"doc.on.doc\")", "Copy Link"),
                listOf("item_remove_link", section, "Label(\"Remove Link\", systemImage: \"trash\")", "Remove Link"),
                listOf("item_link_preview_hint", section, ".accessibilityHint(\"Opens the page\")", "open the page"),
                listOf("item_link_open_host", row, ".accessibilityLabel(\"Open \\(host)\")", "Open %1\$s"),
                listOf("menu_open_link", screen, "Button(\"Open Link\", action: openLink)", "Open Link"),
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
        // Each metric is looked for in the struct it belongs to: `cornerRadius: 12` is also the Add Link button's.
        val chip = swift(row).substringAfter("struct LinkChip").substringBefore("\n}\n")
        for (line in listOf(
            ".frame(width: 14, height: 14)",
            "cornerRadius: 3",
            ".frame(maxWidth: 140)",
            "isChecked ? 0.45 : 1",
            ".app(size: 12, weight: .medium)",
        )) {
            assertTrue("`$line` isn't in LinkChip", line in chip)
        }
        val sectionSwift = swift(section)
        val card = sectionSwift.substringAfter("struct LinkPreviewCard")
        for (line in listOf("frame(height: 160)", "cornerRadius: 12", ".lineLimit(3)")) {
            assertTrue("`$line` isn't in LinkPreviewCard", line in card)
        }
        assertFalse("the iOS preview card shows no price", "price" in card.lowercase())
        val linkSection = sectionSwift.substringBefore("struct LinkPreviewCard")
        for (line in listOf("frame(width: 20, height: 20)", "cornerRadius: 4", "Text(\"Link\")")) {
            assertTrue("`$line` isn't in ItemLinkSection", line in linkSection)
        }
        val code = kotlin("core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/component/LinkChip.kt")
        for (line in listOf("size(14.dp)", "RoundedCornerShape(3.dp)", "140.dp", "0.45f", "appText(12f")) {
            assertTrue("`$line` isn't in LinkChip", line in code)
        }
        val android = kotlin("feature/itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/LinkSection.kt")
        val androidCard = android.substringAfter("private fun LinkPreviewCard")
        for (line in listOf("height(160.dp)", "RoundedCornerShape(12.dp)", "maxLines = 3")) {
            assertTrue("`$line` isn't in the preview card", line in androidCard)
        }
        assertFalse(
            "the Android preview card shows no price",
            "price" in androidCard.substringBefore("private fun LinkPictureView").lowercase(),
        )
        val androidIcon = android.substringAfter("private fun LinkIcon").substringBefore("private fun LinkPreviewCard")
        for (line in listOf("size(20.dp)", "RoundedCornerShape(4.dp)", "rememberLinkIcon(icon?.base64, 20)")) {
            assertTrue("`$line` isn't in the link icon", line in androidIcon)
        }
    }

    /**
     * Renaming an item named after a link (F1): the toast's words, its two identifiers and its time on screen; the long-press
     * menu's Rename; the pencil in Item Details. Each is looked for in the Swift type it belongs to.
     */
    @Test
    fun `the rename toast, menu entry and pencil are iOS's`() {
        val naming = swift("UtilitiesLinkURL.swift").substringAfter("enum LinkItemNaming").substringBefore("static func name(")
        assertTrue("static let toastText = \"Named from the link\"" in naming)
        assertTrue("voiceOver ? 15 : 6" in naming)
        assertEquals("Named from the link", strings["link_toast"])
        val logic = kotlin("core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/LinkItemNaming.kt")
        assertTrue("TOAST_TEXT: String = \"Named from the link\"" in logic)
        assertTrue("if (voiceOver) 15.0 else 6.0" in logic)

        val toast = swift(screen).substringAfter("private struct LinkNamedToast").substringBefore("\n}\n")
        for (line in listOf(
            "Text(LinkItemNaming.toastText)",
            "Button(\"Rename\", action: onRename)",
            ".padding(.horizontal, 14)",
            ".padding(.vertical, 10)",
        )) {
            assertTrue("`$line` isn't in LinkNamedToast", line in toast)
        }
        for (id in listOf("link-toast", "link-toast-rename")) {
            assertTrue(
                "$id isn't in LinkNamedToast",
                "accessibilityIdentifier(\"$id\")" in toast,
            )
        }
        assertEquals("Rename", strings["link_toast_rename"])
        val panel = kotlin("feature/listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/AddPanel.kt")
        val androidToast = panel.substringAfter("private fun LinkNamedToast")
        for (id in listOf("link-toast", "link-toast-rename")) assertTrue("$id isn't tagged on Android", "testTag(\"$id\")" in androidToast)
        assertTrue("padding(horizontal = 14.dp, vertical = 10.dp)" in androidToast)

        // The row's menu: Rename with the pencil, after View Details and before Mark Collected, on lists that aren't read-only.
        val menu =
            swift(
                screen,
            ).substringAfter("Label(\"View Details\", systemImage: \"info.circle\")").substringBefore("toggleCheck(item)")
        assertTrue("if !isReadOnlyShare {" in menu)
        assertTrue("Label(\"Rename\", systemImage: \"pencil\")" in menu)
        assertEquals("Rename", strings["menu_rename"])
        val items = kotlin("feature/listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/ListDetailItems.kt")
        val androidMenu = items.substringAfter("R.string.menu_view_details").substringBefore("R.string.menu_mark_collected")
        assertTrue("!content.isReadOnly" in androidMenu)
        assertTrue("MenuEntry(stringResource(R.string.menu_rename), \"pencil\")" in androidMenu)

        // The pencil: label "Rename", id item-name-edit, hidden when read-only, 32 square, 8 after the name.
        val sheet = swift("ViewsItemDetailSheet.swift")
        val header = sheet.substringAfter("// Name\n").substringBefore("private func beginRenaming")
        for (line in listOf(
            "if !isReadOnly {",
            "Image(systemName: \"pencil\")",
            ".font(.app(size: 16, weight: .semibold))",
            ".frame(width: 32, height: 32)",
            ".accessibilityLabel(\"Rename\")",
            ".accessibilityIdentifier(\"item-name-edit\")",
        )) {
            assertTrue("`$line` isn't in the name row", line in header)
        }
        assertEquals("Rename", strings["item_rename"])
        val androidSheet = kotlin("feature/itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/ItemDetailSheet.kt")
        val androidName = androidSheet.substringAfter("private fun NameField").substringBefore("// Photo")
        for (line in listOf(
            "if (!readOnly) {",
            "Symbol(\"pencil\", 16f, accent)",
            "size(32.dp)",
            "padding(start = 8.dp)",
            "testTag(ITEM_NAME_EDIT_TAG)",
        )) {
            assertTrue("`$line` isn't in the Android name row", line in androidName)
        }
        assertTrue("const val ITEM_NAME_EDIT_TAG: String = \"item-name-edit\"" in androidSheet)
    }
}
