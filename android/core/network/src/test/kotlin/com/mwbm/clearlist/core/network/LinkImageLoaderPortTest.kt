package com.mwbm.clearlist.core.network

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Ports of iOS `LinkImageLoaderLimitTests` (LinkPreviewTests.swift): a preview's picture loads within its limit and is kept in
 * memory, a picture over the limit is refused whether or not its size is declared, a reply that isn't a bitmap image is refused and
 * not kept, and a failed request gives nothing. iOS's `LinkImageLoader` over a stub `URLProtocol` is Android's [LinkImageFetcher]
 * over an OkHttp interceptor that answers in its place: no name is looked up and no socket opened.
 */
class LinkImageLoaderPortTest {
    private class Reply(
        val status: Int = 200,
        val type: String? = "image/png",
        val bytes: ByteArray,
        /** The `Content-Length` the reply owns up to; null when it declares none. */
        val declared: Long? = null,
    )

    private val requested = mutableListOf<String>()
    private var replies: Map<String, Reply> = emptyMap()

    private val client =
        OkHttpClient
            .Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    synchronized(requested) { requested += url }
                    val reply = replies[url] ?: throw IOException("cannot find host")
                    Response
                        .Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(reply.status)
                        .message("")
                        .body(body(reply))
                        .build()
                },
            ).build()

    private fun body(reply: Reply): ResponseBody =
        object : ResponseBody() {
            override fun contentType(): MediaType? = reply.type?.toMediaType()

            override fun contentLength(): Long = reply.declared ?: -1

            override fun source(): BufferedSource = Buffer().write(reply.bytes)
        }

    private val fetcher = LinkImageFetcher(client)

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64) { 7 }

    private fun withReplies(
        table: Map<String, Reply>,
        body: suspend () -> Unit,
    ) = runBlocking {
        replies = table
        requested.clear()
        body()
    }

    private fun url(name: String) = "https://media.example.com/$name-${UUID.randomUUID()}.png"

    @Test
    fun anImageWithinTheLimitLoads() {
        val url = url("ok")
        withReplies(mapOf(url to Reply(bytes = png, declared = png.size.toLong()))) {
            assertContentEquals(png, fetcher.fetch(url))
            // Kept in memory: a second ask makes no request.
            assertContentEquals(png, fetcher.fetch(url))
            assertEquals(listOf(url), requested)
        }
    }

    @Test
    fun aPictureOverTheLimitIsRefusedWhetherDeclaredOrNot() {
        val declared = url("declared")
        val streamed = url("streamed")
        val exact = url("exact")
        val max = LinkImageFetcher.MAX_BYTES.toInt()
        withReplies(
            mapOf(
                // The header owns up to it: refused before any byte is read.
                declared to Reply(bytes = byteArrayOf(1, 2, 3), declared = LinkImageFetcher.MAX_BYTES + 1),
                // No Content-Length (or a lie): refused once the bytes pass the limit.
                streamed to Reply(bytes = ByteArray(max + 1) { 1 }),
                exact to Reply(bytes = ByteArray(max) { 1 }),
            ),
        ) {
            assertNull(fetcher.fetch(declared))
            assertNull(fetcher.fetch(streamed))
            assertEquals(max, fetcher.fetch(exact)?.size, "the limit itself is allowed")
        }
    }

    @Test
    fun aReplyThatIsNotABitmapImageIsRefused() {
        val tag = UUID.randomUUID()
        val table =
            mapOf(
                "https://media.example.com/page-$tag.png" to Reply(type = "text/html", bytes = png),
                "https://media.example.com/svg-$tag.svg" to Reply(type = "image/svg+xml", bytes = "<svg onload='x()'/>".toByteArray()),
                "https://media.example.com/json-$tag.png" to Reply(type = "application/json", bytes = png),
                // No Content-Type.
                "https://media.example.com/none-$tag.png" to Reply(type = null, bytes = "plain words".toByteArray()),
                "https://media.example.com/gone-$tag.png" to Reply(status = 404, bytes = png),
                "https://media.example.com/denied-$tag.png" to Reply(status = 403, bytes = png),
                "https://media.example.com/empty-$tag.png" to Reply(bytes = ByteArray(0)),
            )
        withReplies(table) {
            for (url in table.keys) assertNull(fetcher.fetch(url), url)
            assertEquals(table.size, requested.size, "each one was asked for, and none was kept")
        }
    }

    @Test
    fun aRefusedPictureIsNotKeptInMemory() {
        val url = url("retry")
        withReplies(mapOf(url to Reply(type = "text/html", bytes = png))) { assertNull(fetcher.fetch(url)) }
        withReplies(mapOf(url to Reply(bytes = png))) { assertContentEquals(png, fetcher.fetch(url)) }
    }

    @Test
    fun aFailedRequestGivesNothing() {
        withReplies(emptyMap()) {
            assertNull(fetcher.fetch(url("unknown")))
            assertEquals(1, requested.size)
        }
    }
}
