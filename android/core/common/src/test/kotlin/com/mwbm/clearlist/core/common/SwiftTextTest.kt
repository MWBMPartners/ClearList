package com.mwbm.clearlist.core.common

import kotlin.test.Test
import kotlin.test.assertEquals

class SwiftTextTest {
    @Test
    fun `trims Swift's whitespaces and newlines - spaces, separators, tab, line breaks and NEL`() {
        assertEquals("a b", SwiftText.trimmed(" \t\n\u000B\u000C\r\u0085    a b　 "))
        assertEquals("", SwiftText.trimmed("\u0085"))
        assertEquals("", SwiftText.trimmed(""))
    }

    @Test
    fun `keeps what Swift keeps, where Kotlin's trim differs`() {
        // Information separators: Kotlin's isWhitespace drops them; Swift's set doesn't hold them.
        assertEquals("\u001C\u001D\u001E\u001F", SwiftText.trimmed("\u001C\u001D\u001E\u001F"))
        // Zero-width space and the BOM are format characters, not spaces.
        assertEquals("​x﻿", SwiftText.trimmed("​x﻿"))
    }
}
