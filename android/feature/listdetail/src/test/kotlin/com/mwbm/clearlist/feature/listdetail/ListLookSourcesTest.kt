package com.mwbm.clearlist.feature.listdetail

import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Icon & Colour's words against the Swift they come from (ViewsComponentsListKinds.swift, ViewsListDetailView.swift),
 * so a change on iOS fails here until Android follows.
 */
class ListLookSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }

    private fun swift(file: String): String = IosSources.swift(file)

    private val sheet = "ViewsComponentsListKinds.swift"
    private val screen = "ViewsListDetailView.swift"

    /** Each string: its name, the Swift file, the Swift text there, and the Android text. */
    private val table =
        listOf(
            listOf(
                "menu_icon_colour",
                screen,
                "Label(\"Icon & Colour…\", systemImage: ListIcon.symbol(for: list.emoji, type: list.listType))",
                "Icon & Colour…",
            ),
            listOf("look_title", sheet, ".navigationTitle(\"Icon & Colour\")", "Icon & Colour"),
            listOf("look_icon", sheet, "sectionLabel(\"Icon\")", "Icon"),
            listOf("look_colour", sheet, "sectionLabel(\"Colour\")", "Colour"),
            listOf("list_done", sheet, "BarButton(\"Done\", systemImage: \"checkmark\") { dismiss() }", "Done"),
        )

    @Test
    fun `Icon & Colour's words are iOS's`() {
        for ((name, file, swiftText, text) in table) {
            assertTrue("$name: not in $file: $swiftText", swiftText in swift(file))
            assertEquals(name, text, strings[name])
        }
    }

    @Test
    fun `the sheet keeps the list's type, and only a list someone can edit offers it`() {
        val source = swift(sheet)
        assertTrue("/// An existing list's icon and colour (its type stays as it is)." in source)
        assertTrue("list.emoji = kind.emoji" in source && "list.accentColorHex = hex" in source)
        assertTrue("list.listType =" !in source.substringAfter("struct ListLookSheet"))
        val menu =
            swift(screen).substringAfter(
                "private func moreMenu(people: [AssignablePerson], @ViewBuilder label: () -> some View) -> some View {",
            )
        assertTrue(menu.indexOf("if !isReadOnlyShare {") < menu.indexOf("showLookSheet = true"))
    }
}
