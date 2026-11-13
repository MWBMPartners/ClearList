package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.BookingEndpoint
import com.mwbm.clearlist.core.featureslogic.BookingEntry
import com.mwbm.clearlist.core.featureslogic.BookingKind
import com.mwbm.clearlist.core.featureslogic.BookingPlace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A booking's words come from a stranger's email (M9b design §1.6 layer 5; iOS `BookingSanitizer`): hidden characters go, a link
 * or an international phone number nulls its field, markdown stays literal text. Ports of `hiddenCharactersAndLinksNeverReachTheReview`.
 */
class BookingSanitizerTest {
    @Test
    fun `hidden characters and links never reach the review`() {
        val hostile =
            BookingEntry(
                BookingKind.EVENT,
                "**Ritz** _London_‮​󠁁",
                reference = "XK42 www.evil.example/pnr",
                start =
                    BookingEndpoint(
                        "2026-06-03",
                        "19:00",
                        BookingPlace(name = "Ritz​", address = "https://evil.example/map", city = "London"),
                    ),
                details = "Call +44 20 3000 0000 to change your table",
            )
        val clean = BookingSanitizer.entry(hostile)
        assertEquals("**Ritz** _London_", clean.title, "markdown stays literal text; hidden scalars go")
        assertTrue(clean.reference == null && clean.details == null, "a link and a phone number null their field")
        assertEquals("Ritz", clean.start?.place?.name)
        assertNull(clean.start?.place?.address)
        for (value in listOf(
            clean.title,
            clean.start
                ?.place
                ?.name
                .orEmpty(),
        )) {
            assertFalse(value.codePoints().toArray().any { BookingSanitizer.isHidden(it) })
        }
    }

    @Test
    fun `a title that is only a link falls back to the number, then the place`() {
        val linkOnly = BookingSanitizer.entry(BookingEntry(BookingKind.HOTEL, "https://evil.example/book", number = "BA117"))
        assertEquals("BA117", linkOnly.bounded()?.title)
        val placeOnly =
            BookingSanitizer.entry(
                BookingEntry(BookingKind.HOTEL, "www.evil.example", start = BookingEndpoint(place = BookingPlace(name = "Hotel Arts"))),
            )
        assertEquals("Hotel Arts", placeOnly.bounded()?.title)
    }

    @Test
    fun `ordinary words stay, schemes and numbers go, emoji selectors stay`() {
        assertEquals("Booking.com", BookingSanitizer.text("Booking.com"))
        assertEquals("XKCD42", BookingSanitizer.text("XKCD42"))
        assertNull(BookingSanitizer.text("mailto:a@b.co"))
        assertNull(BookingSanitizer.text("javascript:alert(1)"))
        assertNull(BookingSanitizer.text("sms:12345"))
        assertNull(BookingSanitizer.text("ftp://host/file"))
        assertNull(BookingSanitizer.text("Call +1 (555) 010-0100"))
        assertEquals("Terminal 5, gate +3", BookingSanitizer.text("Terminal 5, gate +3"), "a plus that isn't a number stays")
        assertEquals("😀️", BookingSanitizer.text("😀️"), "emoji selectors stay")
        assertEquals("a b", BookingSanitizer.text("a\nb\tc".substring(0, 3)), "line breaks join into a space")
        assertEquals("Call us", BookingSanitizer.clean("Call⁠ us", oneLine = true))
        assertEquals("line one\nline two", BookingSanitizer.clean("line one\nline two", oneLine = false))
        assertEquals("line one line two", BookingSanitizer.clean("line one\r\nline two".replace("\r\n", "\n"), oneLine = true))
    }

    @Test
    fun `the invisible characters the server's review found are removed too`() {
        for (hidden in listOf(0x034F, 0x17B4, 0x180B, 0xFE00, 0xFE0E, 0x1BCA0, 0x1D173, 0xE0100, 0x200B, 0x202E, 0xAD)) {
            assertTrue(BookingSanitizer.isHidden(hidden), "U+${hidden.toString(16)}")
        }
        assertFalse(BookingSanitizer.isHidden(0xFE0F), "VS16 stays: emoji need it")
        assertFalse(BookingSanitizer.isHidden(0x200D), "ZWJ stays")
    }
}
