package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.LocalizedError
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What people are told when something fails (iOS `ErrorText`, ios/Clearlist/UtilitiesErrorText.swift; audit M10). */
class ErrorTextTest {
    @Test
    fun `the app's own errors keep their words`() {
        assertEquals("Not signed in to Supabase.", ErrorText.message(SupabaseError.NotAuthenticated()))
        assertEquals("Too many attempts.", ErrorText.message(SupabaseError.RateLimited("Too many attempts.")))
        assertEquals(
            "Your name must be 1 to 60 characters long.",
            ErrorText.message(SupabaseError.InvalidInput("Your name must be 1 to 60 characters long."), ErrorText.TRY_AGAIN),
        )
        assertEquals("Supabase error 404: Not found", ErrorText.message(SupabaseError.Http(404, "Not found")))
        assertEquals("Written for people.", ErrorText.message(PeopleError("Written for people.")))
    }

    @Test
    fun `no reply reads as one plain sentence, never the system's text`() {
        listOf(
            UnknownHostException("Unable to resolve host \"example.supabase.co\": No address associated with hostname"),
            SocketTimeoutException("timeout"),
            IOException("Connection reset"),
            IOException(),
        ).forEach { error ->
            assertEquals("Check your connection and try again.", ErrorText.message(error))
            assertEquals(ErrorText.CONNECTION, ErrorText.message(error))
        }
    }

    @Test
    fun `a parser's or the platform's text is never shown`() {
        assertEquals(ErrorText.CONNECTION, ErrorText.message(SupabaseError.DecodingFailed("Unexpected JSON token at offset 0")))
        assertEquals(ErrorText.CONNECTION, ErrorText.message(IllegalStateException("Expected BEGIN_OBJECT but was STRING")))
        assertEquals(ErrorText.CONNECTION, ErrorText.message(RuntimeException()))
    }

    @Test
    fun `the given fallback replaces the connection sentence`() {
        assertEquals("Try again.", ErrorText.TRY_AGAIN)
        assertEquals("Try again.", ErrorText.message(IOException("ENOSPC (No space left on device)"), ErrorText.TRY_AGAIN))
        assertEquals("Try again.", ErrorText.message(SupabaseError.DecodingFailed("x"), ErrorText.TRY_AGAIN))
    }

    @Test
    fun `an app error with nothing to say reads as the fallback`() {
        assertEquals(ErrorText.CONNECTION, ErrorText.message(SupabaseError.InvalidInput("  ")))
        assertEquals(ErrorText.CONNECTION, ErrorText.message(PeopleError(null)))
        assertEquals(ErrorText.TRY_AGAIN, ErrorText.message(PeopleError(""), ErrorText.TRY_AGAIN))
    }

    @Test
    fun `only the error's class goes to the log, never its text, and the app's own words don't`() {
        val logged = mutableListOf<String>()
        val quiet = ErrorText.log
        ErrorText.log = { logged += it }
        try {
            val dropped = UnknownHostException("Unable to resolve host \"example.supabase.co\"")
            ErrorText.message(dropped)
            ErrorText.message(SupabaseError.RateLimited("Too many attempts."))
            assertEquals(
                listOf(
                    "Shown as \"Check your connection and try again.\": java.net.UnknownHostException",
                ),
                logged,
            )
            // The message of an exception can hold a host, a path or a person's words (GDPR sweep DEV-09).
            assertTrue(logged.none { "example.supabase.co" in it })
        } finally {
            ErrorText.log = quiet
        }
    }

    private class PeopleError(
        message: String?,
    ) : Exception(message),
        LocalizedError
}
