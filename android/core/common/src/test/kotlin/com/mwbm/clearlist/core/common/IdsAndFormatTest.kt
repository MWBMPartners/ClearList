package com.mwbm.clearlist.core.common

import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdsAndFormatTest {
    @Test
    fun `ids go out lowercase and are read in any case`() {
        val id = UUID.fromString("0A1B2C3D-4E5F-4A6B-8C7D-9E0F1A2B3C4D")
        assertEquals("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", Ids.wire(id))
        assertEquals(id, Ids.parse("0A1B2C3D-4E5F-4A6B-8C7D-9E0F1A2B3C4D"))
        assertEquals(id, Ids.parse("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"))
        assertNull(Ids.parse("1-2-3-4-5"))
        assertNull(Ids.parse("not-a-uuid"))
        assertNull(Ids.parse(null))
    }

    @Test
    fun `user ids compare without regard to case`() {
        assertTrue(Ids.sameUser("ABC-1", "abc-1"))
        assertFalse(Ids.sameUser("abc-1", "abc-2"))
        assertFalse(Ids.sameUser(null, null))
    }

    @Test
    fun `quantities read like iOS`() {
        val uk = Locale.UK
        assertEquals("", QuantityFormat.text(1.0, "each", uk))
        assertEquals("2 each", QuantityFormat.text(2.0, "each", uk))
        assertEquals("1 kg", QuantityFormat.text(1.0, "kg", uk))
        assertEquals("0.5 L", QuantityFormat.text(0.5, "L", uk))
        assertEquals("1.33 kg", QuantityFormat.text(1.3333, "kg", uk))
        assertEquals("1,500 g", QuantityFormat.text(1500.0, "g", uk))
        assertEquals("2,5 kg", QuantityFormat.text(2.5, "kg", Locale.GERMANY))
        // A tie rounds on the number as written, as ICU does on Android and iOS (the JDK alone would say 1.01 and 2.67).
        assertEquals("1.02 kg", QuantityFormat.text(1.015, "kg", uk))
        assertEquals("2.68 L", QuantityFormat.text(2.675, "L", uk))
        assertEquals("0.12 kg", QuantityFormat.text(0.125, "kg", uk))
        assertEquals("1 kg", QuantityFormat.text(1.005, "kg", uk))
        // Huge or non-finite values never throw.
        QuantityFormat.number(Double.NaN, uk)
        QuantityFormat.number(Double.POSITIVE_INFINITY, uk)
        QuantityFormat.number(1e300, uk)
    }

    @Test
    fun `quantities keep each locale's marks when locales alternate`() {
        repeat(3) {
            assertEquals("1,234.5", QuantityFormat.number(1234.5, Locale.UK))
            assertEquals("1.234,5", QuantityFormat.number(1234.5, Locale.GERMANY))
            assertEquals("1\u202F234,5", QuantityFormat.number(1234.5, Locale.FRANCE).replace('\u00A0', '\u202F'))
            assertEquals("0.5", QuantityFormat.number(0.5, Locale.US))
            assertEquals("0,5", QuantityFormat.number(0.5, Locale.GERMANY))
        }
    }
}
