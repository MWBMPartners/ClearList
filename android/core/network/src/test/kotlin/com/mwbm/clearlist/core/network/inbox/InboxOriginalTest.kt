package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * S1-L8 (iOS InboxOriginalTests, ClearlistTests/InboxOriginalTests.swift, under the same names): the signed link to an original stays
 * in the app: only our storage host, no redirects, a private temporary file, and only the types a viewer can show. No network: the
 * download is a stub.
 */
class InboxOriginalTest {
    private val roots = ArrayList<File>()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun root(): File = createTempDirectory("inbox-original").toFile().also { roots.add(it) }

    private class Calls {
        val urls = ArrayList<String>()
    }

    private fun fetcher(
        status: Int = 200,
        mime: String? = "application/pdf",
        bytes: Int = 64,
        calls: Calls = Calls(),
        maxBytes: Long = 12L * 1024 * 1024,
    ): InboxOriginalFetcher {
        val scratch = root()
        return InboxOriginalFetcher(
            storageHost = "abc.supabase.co",
            maxBytes = maxBytes,
            download = { url ->
                calls.urls += url
                val file = File(scratch, "dl-${UUID.randomUUID()}").also { it.writeBytes(ByteArray(bytes) { 1 }) }
                InboxDownload(status, mime, file)
            },
            directory = File(root(), "inbox-original-${UUID.randomUUID()}"),
        )
    }

    @Test
    fun `only the projects storage host over HTTPS is allowed`() {
        val f = fetcher()
        assertTrue(f.isAllowed("https://abc.supabase.co/storage/v1/object/sign/inbox-private/x?token=t"))
        for (bad in listOf(
            "http://abc.supabase.co/x",
            "https://evil.example/x",
            "https://abc.supabase.co.evil.example/x",
            "https://user:pw@abc.supabase.co/x",
            "https://abc.supabase.co:8443/x",
            "file:///etc/passwd",
        )) {
            assertFalse(f.isAllowed(bad), bad)
        }
    }

    @Test
    fun `a link to another host is never requested`() =
        runBlocking {
            val calls = Calls()
            val failure = assertFailsWith<InboxOriginalException> { fetcher(calls = calls).fetch("https://evil.example/x") }
            assertEquals(InboxOriginalError.NOT_ALLOWED, failure.error)
            assertTrue(calls.urls.isEmpty())
        }

    @Test
    fun `a good download becomes a protected file with an extension`() =
        runBlocking {
            val f = fetcher(mime = "application/pdf; charset=binary")
            val file = f.fetch("https://abc.supabase.co/x?token=t")
            assertTrue(file.extension == "pdf" && file.exists())
            assertEquals(f.directory, file.parentFile)
            f.removeAll()
            assertFalse(file.exists())
        }

    @Test
    fun `refusals leave no file`() =
        runBlocking {
            val url = "https://abc.supabase.co/x?token=t"
            assertEquals(InboxOriginalError.FAILED, assertFailsWith<InboxOriginalException> { fetcher(status = 302).fetch(url) }.error)
            assertEquals(
                InboxOriginalError.UNSUPPORTED,
                assertFailsWith<InboxOriginalException> { fetcher(mime = "text/html").fetch(url) }.error,
            )
            assertEquals(InboxOriginalError.UNSUPPORTED, assertFailsWith<InboxOriginalException> { fetcher(mime = null).fetch(url) }.error)
            val big = fetcher(bytes = 2048, maxBytes = 1024)
            assertEquals(InboxOriginalError.TOO_LARGE, assertFailsWith<InboxOriginalException> { big.fetch(url) }.error)
            assertFalse(
                big.directory.exists() &&
                    big.directory
                        .list()
                        .orEmpty()
                        .isNotEmpty(),
            )
        }

    /** The settings suite's case of the same name in iOS (InboxSheetModelTests): the link must be https and the call must be the original op. */
    @Test
    fun `the originals link must be https`() =
        runBlocking {
            val good =
                InboxOriginalLinks { name, body ->
                    assertEquals("inbox-api", name)
                    assertEquals("original", body.getValue("op").jsonPrimitive.content)
                    HttpResponse(200, """{"v":1,"url":"https://files.example.com/x?sig=1","expires_in":60}""")
                }
            assertTrue(good.originalLink(UUID.randomUUID()).startsWith("https://files.example.com/"))
            val bad = InboxOriginalLinks { _, _ -> HttpResponse(200, """{"url":"javascript:alert(1)"}""") }
            assertEquals(InboxApiError.Malformed, assertFailsWith<InboxApiError> { bad.originalLink(UUID.randomUUID()) })
            val missing = InboxOriginalLinks { _, _ -> HttpResponse(404, """{"hint":"not_found"}""") }
            assertEquals(
                InboxApiError.Refused(InboxApiError.Hint.NOT_FOUND),
                assertFailsWith<InboxApiError> {
                    missing.originalLink(UUID.randomUUID())
                },
            )
        }
}
