package com.mwbm.clearlist.feature.itemdetail

import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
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
                // The price check (M9e §6): the button and the busy label, in the Link section.
                listOf(
                    "item_link_check_price",
                    section,
                    "Label(\"Check Price Now\", systemImage: \"arrow.triangle.2.circlepath\")",
                    "Check Price Now",
                ),
                listOf("item_link_checking_price", section, "Text(\"Checking price…\")", "Checking price…"),
            )
        for ((name, file, source, text) in table) {
            assertTrue("$name: `$source` isn't in $file", source in swift(file))
            assertEquals(name, text, strings[name])
        }
    }

    /** The price block's words are built in `LinkPriceText` (UtilitiesLinkPrice.swift), whose Swift is the source of each. */
    @Test
    fun `the price check strings are iOS's words`() {
        val text = swift("UtilitiesLinkPrice.swift").substringAfter("enum LinkPriceText")
        val table =
            listOf(
                listOf(
                    "item_link_price_when_added",
                    "\"Price when added: \\(MinorUnits.text(was.amountMinor, code: was.currency, locale: locale)) on \"",
                    "Price when added: %1\$s on %2\$s",
                ),
                listOf("item_link_price_checked_at", "\"Checked at \\(time(at, locale: locale, timeZone: timeZone))\"", "Checked at %1\$s"),
                listOf("item_link_price_now", "\"Now \\(money(\$0.amountMinor, \$0.currency))\"", "Now %1\$s"),
                listOf("item_link_price_lower", "\"\\(money(by, was.currency)) less than when added\"", "%1\$s less than when added"),
                listOf("item_link_price_higher", "\"\\(money(by, was.currency)) more than when added\"", "%1\$s more than when added"),
                listOf("item_link_price_same", "\"Same as when added\"", "Same as when added"),
                listOf("item_link_price_saved", "\"Saved as the starting price.\"", "Saved as the starting price."),
                listOf(
                    "item_link_price_no_baseline",
                    "\"No starting price was saved for this link.\"",
                    "No starting price was saved for this link.",
                ),
                listOf(
                    "item_link_price_other_currency",
                    "\"The price was in \\(was.currency) when added, so it can't be compared.\"",
                    "The price was in %1\$s when added, so it can't be compared.",
                ),
                listOf("item_link_price_none", "\"No price found on the page.\"", "No price found on the page."),
                listOf(
                    "item_link_price_was",
                    "when added on \\(date(\$0.at, locale: locale, timeZone: timeZone)).\"",
                    "It was %1\$s when added on %2\$s.",
                ),
                listOf(
                    "item_link_price_failed",
                    "\"Couldn't check the price. Try again later.\"",
                    "Couldn't check the price. Try again later.",
                ),
                listOf(
                    "item_link_price_offline",
                    "\"You're offline. Try again when you're connected.\"",
                    "You're offline. Try again when you're connected.",
                ),
                listOf(
                    "item_link_price_rate_limited",
                    "\"Too many checks. Try again in \\(minutes(until: until, from: now)) min.\"",
                    "Too many checks. Try again in %1\$d min.",
                ),
            )
        for ((name, source, expected) in table) {
            assertTrue("$name: `$source` isn't in LinkPriceText", source in text)
            assertEquals(name, expected, strings[name])
        }
        assertTrue("It was \\(money(" in text)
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
                        "item-link-check-price",
                        "item-link-price-checking",
                        "item-link-price-baseline",
                        "item-link-price-result",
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
        // The card shows its price again (M9e §5.1): in the accent colour, semibold 15, after the title.
        for (line in listOf(
            "Text(MinorUnits.text(price.amountMinor, code: price.currency))",
            ".font(.app(size: 15, weight: .semibold))",
            ".foregroundStyle(accentColor)",
        )) {
            assertTrue("`$line` isn't in LinkPreviewCard", line in card)
        }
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
        val androidCardBody = androidCard.substringBefore("private fun LinkPictureView")
        for (line in listOf(
            "MinorUnits.text(price.amountMinor, price.currency)",
            "appText(15f, accent, FontWeight.SemiBold)",
        )) {
            assertTrue("`$line` isn't in the preview card", line in androidCardBody)
        }
        val androidIcon = android.substringAfter("private fun LinkIcon").substringBefore("private fun LinkPreviewCard")
        for (line in listOf("size(20.dp)", "RoundedCornerShape(4.dp)", "rememberLinkIcon(icon?.base64, 20)")) {
            assertTrue("`$line` isn't in the link icon", line in androidIcon)
        }
    }

    /**
     * The price block (M9e §5.2-§5.4, §5.7): its metrics, colours and accessibility, each looked for in the Swift
     * `ItemLinkSection` (before the preview card) and the Kotlin it is ported to.
     */
    @Test
    fun `the price block is iOS's`() {
        val linkSection = swift(section).substringBefore("struct LinkPreviewCard")
        for (line in listOf(
            "VStack(alignment: .leading, spacing: 8)",
            ".font(.app(size: 15, weight: .semibold))",
            ".font(.app(size: 13))",
            "VStack(alignment: .leading, spacing: 4)",
            "Image(systemName: mark == .down ? \"arrow.down\" : \"arrow.up\")",
            // The arrow: a drop's in the accent, a rise's in the warning colour (§5.3); the words take the line's colour.
            ".foregroundStyle(mark == .down ? accentColor : Color.warningText)",
            ".accessibilityHidden(true)",
            "lines.mark == .up ? Color.warningText",
            "lines.mark == .down ? Theme.current.text : Color.secondary",
            ".accessibilityElement(children: .combine)",
            ".padding(.vertical, 14)",
            "accentColor.opacity(0.08)",
            "RoundedRectangle(cornerRadius: 12",
            ".opacity(coolingDown ? 0.5 : 1)",
            ".disabled(coolingDown)",
            // The announcement is the result's whole text, "Checked at" included, as Android's live region reads it.
            "AccessibilityNotification.Announcement(LinkPriceText.announcement(lines, checkedAt: fetchedAt)).post()",
            "if !isEditing { priceBlock(link) }",
            "if applying != nil || previews.canFetch {",
        )) {
            assertTrue("`$line` isn't in ItemLinkSection", line in linkSection)
        }
        val androidSection = kotlin("feature/itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/LinkSection.kt")
        val block = androidSection.substringAfter("private fun LinkPriceBlock").substringBefore("private fun LinkPictureView")
        for (line in listOf(
            "Arrangement.spacedBy(8.dp)",
            "priceText(15f, labels.primary, FontWeight.SemiBold)",
            "priceText(13f, color)",
            // Words take their paragraph direction from themselves, as iOS's Text does (right-to-left layouts).
            "appText(size, color, weight).copy(textDirection = TextDirection.Content)",
            "Arrangement.spacedBy(4.dp)",
            "Symbol(\"arrow.down\", 13f, accent)",
            "Symbol(\"arrow.up\", 13f, WarningText.color())",
            "LinkPriceText.Mark.UP -> WarningText.color()",
            "LinkPriceText.Mark.DOWN -> tokens.colors.text",
            "semantics(mergeDescendants = true)",
            "liveRegion = LiveRegionMode.Polite",
            "contentDescription = LinkPriceText.announcement(lines, checkedAt)",
            "DateFormat.is24HourFormat(context)",
            "padding(vertical = 14.dp)",
            "accent.copy(alpha = 0.08f)",
            "RoundedCornerShape(12.dp)",
            "alpha(if (coolingDown) 0.5f else 1f)",
            "enabled = !coolingDown",
            "Symbol(\"arrow.triangle.2.circlepath\", 15f, accent)",
            "if (price.canCheck)",
        )) {
            assertTrue("`$line` isn't in the Android price block", line in block)
        }
        assertTrue("the block is hidden while the link is edited", "if (linkPrice != null) LinkPriceBlock" in androidSection)
        // The words' arithmetic: minutes rounded up to at least one, the spoken text sentences joined with ". " (no doubled
        // full stop), dates as the device writes them, times as the app does (TripText.time, the weather strip's).
        val iosText = swift("UtilitiesLinkPrice.swift").substringAfter("enum LinkPriceText")
        for (line in listOf(
            "max(1, Int((until.timeIntervalSince(now) / 60).rounded(.up)))",
            ".joined(separator: \". \")",
            "index < parts.count - 1 && part.hasSuffix(\".\") ? String(part.dropLast()) : part",
            "Date.FormatStyle(date: .abbreviated, time: .omitted",
            "TripText.time(date, zone: timeZone, locale: locale)",
        )) {
            assertTrue("`$line` isn't in LinkPriceText", line in iosText)
        }
        val androidText = kotlin("feature/itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/LinkPriceText.kt")
        for (line in listOf(
            "maxOf(1, ceil(Duration.between(from, until).toMillis() / MILLIS_PER_MINUTE).toInt())",
            "joinToString(\". \")",
            "if (index < parts.lastIndex && part.endsWith(\".\")) part.dropLast(1) else part",
            "ofLocalizedDate(FormatStyle.MEDIUM)",
            "TripText.time(at, zone, locale, use24Hour)",
        )) {
            assertTrue("`$line` isn't in LinkPriceText.kt", line in androidText)
        }
    }

    /** Who writes a baseline, and when (M9e §2.4, §2.6): the helpers iOS's views call, and where each Android view model calls them. */
    @Test
    fun `the baseline writes are iOS's`() {
        val sectionSwift = swift(section).substringBefore("struct LinkPreviewCard")
        for (line in listOf(
            "LinkPriceRules.baselineAfterLinkChange(from: link, to: nil, existing: baseline)",
            "LinkPriceRules.baselineAfterLinkChange(from: link, to: normalized, existing: baseline)",
            "LinkPriceRules.toSaveAfterCommit(",
            "LinkPriceRules.toSave(price: preview.price,",
            "if comparison == .firstPrice,",
            "committedLink == link",
        )) {
            assertTrue("`$line` isn't in ItemLinkSection", line in sectionSwift + swift("UtilitiesLinkPrice.swift"))
        }
        // Remove Link clears the starting price in the same write as the link (§2.6).
        val remove = sectionSwift.substringAfter("Button(role: .destructive) {").substringBefore("label: { Label(\"Remove Link\"")
        assertTrue("Remove Link keeps the baseline", "baseline = nil" in remove && "self.link = nil" in remove)
        assertTrue("baseline: editableBinding(\\.linkPriceBaseline)" in swift("ViewsItemDetailSheet.swift"))
        val bar = swift(screen)
        for (line in listOf(
            "LinkPriceRules.toSave(price: preview?.price,",
            "LinkPriceRules.lateEdits(",
            "existing: nil, itemLink: link, isEditable: true",
        )) {
            assertTrue("`$line` isn't in ViewsListDetailView.swift", line in bar)
        }
        val details = kotlin("feature/itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/ItemDetailViewModel.kt")
        for (line in listOf(
            "LinkPriceRules.baselineAfterLinkChange(",
            "LinkPriceRules.toSaveAfterCommit(",
            ".toSave(",
            "committedLink = link",
        )) {
            assertTrue("`$line` isn't in ItemDetailViewModel", line in details)
        }
        val list = kotlin("feature/listdetail/src/main/kotlin/com/mwbm/clearlist/feature/listdetail/ListDetailViewModel.kt")
        for (line in listOf("LinkPriceRules.toSave(", "LinkPriceRules.lateEdits(", "existing = null,", "linkPrice = baseline")) {
            assertTrue("`$line` isn't in ListDetailViewModel", line in list)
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
