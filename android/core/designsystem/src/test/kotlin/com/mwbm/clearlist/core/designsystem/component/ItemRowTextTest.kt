package com.mwbm.clearlist.core.designsystem.component

import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.iosSource
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** What an item row says beside and under its name (ViewsComponentsItemRow.swift:157-229). */
class ItemRowTextTest {
    private val now = Instant.parse("2026-10-28T12:00:00Z")

    private fun minutesAgo(minutes: Long) = now.minusSeconds(minutes * 60)

    @Test
    fun `short ages count whole minutes, hours, days and weeks`() {
        assertEquals("1m", ItemRowText.shortAge(now, now))
        assertEquals("1m", ItemRowText.shortAge(now.minusSeconds(59), now))
        assertEquals("1m", ItemRowText.shortAge(now.plusSeconds(300), now))
        assertEquals("51m", ItemRowText.shortAge(minutesAgo(51), now))
        assertEquals("59m", ItemRowText.shortAge(minutesAgo(59).minusSeconds(59), now))
        assertEquals("1h", ItemRowText.shortAge(minutesAgo(60), now))
        assertEquals("23h", ItemRowText.shortAge(minutesAgo(60 * 24 - 1), now))
        assertEquals("1d", ItemRowText.shortAge(minutesAgo(60 * 24), now))
        assertEquals("6d", ItemRowText.shortAge(minutesAgo(60 * 24 * 7 - 1), now))
        assertEquals("1w", ItemRowText.shortAge(minutesAgo(60 * 24 * 7), now))
        assertEquals("5w", ItemRowText.shortAge(minutesAgo(60 * 24 * 7 * 5 + 30), now))
    }

    @Test
    fun `compact meta names who added a shared item and when`() {
        assertEquals("S · 51m", ItemRowText.compactMeta(true, false, "  Sam ", minutesAgo(51), now))
        assertEquals("51m", ItemRowText.compactMeta(true, false, null, minutesAgo(51), now))
        assertEquals("51m", ItemRowText.compactMeta(true, false, "   ", minutesAgo(51), now))
        // The first character as written (Swift's String.first is a grapheme, kept in its case).
        assertEquals("é · 3h", ItemRowText.compactMeta(true, false, "élodie", minutesAgo(180), now))
        assertEquals("👩‍🍳 · 2d", ItemRowText.compactMeta(true, false, "👩‍🍳 Chef", minutesAgo(60 * 48), now))
        assertNull(ItemRowText.compactMeta(false, false, "Sam", minutesAgo(51), now))
        assertNull(ItemRowText.compactMeta(true, true, "Sam", minutesAgo(51), now))
    }

    private val me = AssignablePerson("Xavier", colorHex = "#5856D6", isMe = true)

    @Test
    fun `the second line takes the first thing there is to say`() {
        val style = ClearlistStyle.NATIVE
        // Whose it is comes first, with its due date.
        assertEquals(
            ItemSecondLine.Assignee(me, "Due today, 18:00", false),
            ItemSecondLine.of(
                style,
                false,
                me,
                "Due today, 18:00",
                notes = "note",
                recipeSource = "Pesto",
                isShared = true,
                addedText = "Added",
            ),
        )
        // Then a due date and/or a note (trimmed; blank is none).
        assertEquals(ItemSecondLine.DueAndNote(null, false, "Extra virgin"), ItemSecondLine.of(style, false, notes = "  Extra virgin\n"))
        assertEquals(
            ItemSecondLine.DueAndNote("Overdue · Mon, 18:00", true, ""),
            ItemSecondLine.of(style, false, dueText = "Overdue · Mon, 18:00", isOverdue = true, notes = " "),
        )
        // Then the recipe, then (collected) who collected it, then (shared, not Compact) who added it.
        assertEquals(ItemSecondLine.Recipe("Pesto"), ItemSecondLine.of(style, false, notes = " ", recipeSource = "Pesto"))
        assertEquals(
            ItemSecondLine.CollectedBy("Sam"),
            ItemSecondLine.of(style, true, me, "Due", notes = "n", recipeSource = "Pesto", checkedBy = "Sam"),
        )
        assertEquals(
            ItemSecondLine.Added("Added 5 min ago by Sam"),
            ItemSecondLine.of(style, false, isShared = true, addedText = "Added 5 min ago by Sam"),
        )
        assertNull(ItemSecondLine.of(ClearlistStyle.COMPACT, false, isShared = true, addedText = "Added 5 min ago by Sam"))
        assertNull(ItemSecondLine.of(style, true, isShared = true, addedText = "Added"))
        assertNull(ItemSecondLine.of(style, false))
    }

    @Test
    fun `the crossed-out line names who crossed it out`() {
        val style = ClearlistStyle.NATIVE
        // The first branch, ahead of whose it is, a due date, the recipe and who added it.
        assertEquals(
            ItemSecondLine.CrossedOutBy("Sam"),
            ItemSecondLine.of(
                style,
                false,
                me,
                "Due",
                notes = "n",
                recipeSource = "Pesto",
                isShared = true,
                addedText = "Added",
                isCrossedOut = true,
                crossedOutBy = "  Sam\n",
            ),
        )
        // No name (a personal list, or an older build): the row keeps its usual line.
        assertEquals(ItemSecondLine.Assignee(me, null, false), ItemSecondLine.of(style, false, me, isCrossedOut = true))
        assertEquals(
            ItemSecondLine.Recipe("Pesto"),
            ItemSecondLine.of(style, false, recipeSource = "Pesto", isCrossedOut = true, crossedOutBy = " "),
        )
        // Only while crossed out: a restored item keeps no line from a leftover name.
        assertNull(ItemSecondLine.of(style, false, crossedOutBy = "Sam"))
        // The name is trimmed as Swift trims it (NEL is blank to it).
        assertNull(ItemSecondLine.of(style, false, isCrossedOut = true, crossedOutBy = "\u0085"))
    }

    @Test
    fun `the fade is 45 percent, or 70 percent in high-contrast text`() {
        assertEquals(1f, CrossOutFade.alpha(isCrossedOut = false, highContrast = false), 0f)
        assertEquals(1f, CrossOutFade.alpha(isCrossedOut = false, highContrast = true), 0f)
        assertEquals(0.45f, CrossOutFade.alpha(isCrossedOut = true, highContrast = false), 0f)
        assertEquals(0.7f, CrossOutFade.alpha(isCrossedOut = true, highContrast = true), 0f)
    }

    @Test
    fun `a note is trimmed as Swift trims it`() {
        val style = ClearlistStyle.NATIVE
        // NEL is blank to Swift's `.whitespacesAndNewlines` (Kotlin's trim keeps it), so there's no note.
        assertNull(ItemSecondLine.of(style, false, notes = "\u0085"))
        // An information separator isn't (Kotlin's trim drops it), so the note shows.
        assertEquals(ItemSecondLine.DueAndNote(null, false, "\u001F"), ItemSecondLine.of(style, false, notes = " \u001F\u0085"))
    }

    /** The row's words and thresholds in the Swift source, so a change on iOS fails here until Android follows. */
    @Test
    fun `item row text matches the iOS source`() {
        val swift = iosSource("Clearlist/ViewsComponentsItemRow.swift").readText()
        for (text in listOf(
            "case ..<60: return \"\\(max(1, minutes))m\"",
            "case ..<(60 * 24): return \"\\(minutes / 60)h\"",
            "case ..<(60 * 24 * 7): return \"\\(minutes / (60 * 24))d\"",
            "default: return \"\\(minutes / (60 * 24 * 7))w\"",
            "first.map { \"\\(\$0) · \" }",
            "assignee.isMe ? \"Yours\" : assignee.name",
            "Text(\"Collected by \\(checkedBy)\")",
            ".accessibilityLabel(\"Has a photo\")",
            "\"💬 \" + note",
            "isShared, !item.isChecked, theme.style != .compact",
            ".accessibilityValue(isChecked ? \"Collected\" : (isPending ? \"Waiting for approval\" : \"Not collected\"))",
            ".accessibilityHint(isChecked ? \"Double-tap to uncollect\" : \"Double-tap to collect\")",
            ".accessibilityIdentifier(\"item-toggle-\\(item.name)\")",
            "HapticFeedback.impact(isChecked ? .light : .medium)",
        )) {
            assertTrue(text, swift.contains(text))
        }
        // The confetti: five dots of 5 pt at 85%, 72° apart, 22 pt out.
        assertTrue(swift.contains("ForEach(0..<$CONFETTI_DOTS"))
        assertTrue(swift.contains(".frame(width: ${CONFETTI_DOT.toInt()}, height: ${CONFETTI_DOT.toInt()})"))
        assertTrue(swift.contains("color.opacity($CONFETTI_ALPHA)"))
        assertTrue(swift.contains("progress * ${CONFETTI_DISTANCE.toInt()} * CGFloat(cos(angle))"))
        assertTrue(swift.contains("Double(i) * 72"))
        assertTrue(swift.contains("glowOpacity = $COLLABORATOR_GLOW_ALPHA"))
    }
}
