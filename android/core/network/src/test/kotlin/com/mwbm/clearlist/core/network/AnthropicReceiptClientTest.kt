package com.mwbm.clearlist.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The personal-key receipt read (iOS `ClaudeReceiptService.parseDirect`, ServicesClaudeReceiptService.swift:121-146)
 * over real HTTP: the Messages API request as iOS builds it, and what its replies mean.
 */
class AnthropicReceiptClientTest {
    private val server = MockWebServer()
    private lateinit var client: AnthropicReceiptClient

    @BeforeTest
    fun start() {
        server.start()
        client = AnthropicReceiptClient(OkHttpTransport(), server.url("/v1/messages").toString())
    }

    @AfterTest
    fun stop() {
        server.close()
    }

    private fun reply(
        body: String,
        code: Int = 200,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    private fun take(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    private fun finished(text: String): String =
        """{"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-5-5","stop_reason":"end_turn",""" +
            """"content":[{"type":"thinking","thinking":"","signature":"s"},{"type":"text","text":${Json.encodeToString(text)}}]}"""

    @Test
    fun `the request is iOS's, with the key only in x-api-key`() =
        runBlocking<Unit> {
            reply(finished("{}"))
            assertEquals("{}", client.read("/9j/AAAA", "sk-ant-test-key"))
            val request = take()
            assertEquals("POST", request.method)
            assertEquals("/v1/messages", request.target)
            assertEquals("sk-ant-test-key", request.headers["x-api-key"])
            assertEquals("2023-06-01", request.headers["anthropic-version"])
            assertEquals("server-side-fallback-2026-07-01", request.headers["anthropic-beta"])
            assertTrue(request.headers["content-type"]!!.startsWith("application/json"))
            assertEquals(null, request.headers["Authorization"])
            val body = Json.parseToJsonElement(request.body!!.utf8())
            val expected =
                Json.parseToJsonElement(
                    """
                    {"model":"claude-sonnet-5-5","max_tokens":8000,"output_config":{"effort":"low"},"fallbacks":"default",
                     "messages":[{"role":"user","content":[
                       {"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"/9j/AAAA"}},
                       {"type":"text","text":${Json.encodeToString(AnthropicReceiptClient.PROMPT)}}]}]}
                    """.trimIndent(),
                )
            assertEquals(expected, body)
            assertTrue(request.body!!.utf8().indexOf("sk-ant-test-key") < 0, "the key never goes in the body")
        }

    @Test
    fun `the prompt asks for JSON only, generic names and honest confidence`() {
        val prompt = AnthropicReceiptClient.PROMPT
        assertTrue(prompt.startsWith("You are a receipt parser. Analyse this receipt image carefully and extract its contents as JSON."))
        assertTrue(prompt.endsWith("  ]\n}"))
        assertTrue("   \"Tesco Perfectly Ripe Mango\" → \"mango\"" in prompt)
        assertTrue("10. confidence: your honest certainty (0.0–1.0)" in prompt)
        val body = AnthropicReceiptClient.requestBody("abc")
        val content = body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(listOf("image", "text"), content.map { it.jsonObject["type"]!!.jsonPrimitive.content })
    }

    @Test
    fun `the text block is read after an adaptive-thinking block`() =
        runBlocking<Unit> {
            reply(finished("""{"storeName":"Tesco","items":[]}"""))
            assertEquals("""{"storeName":"Tesco","items":[]}""", client.read("x", "k"))
        }

    @Test
    fun `a refusal, a cut-off reply or a reply without text can't be read`() =
        runBlocking<Unit> {
            reply("""{"stop_reason":"refusal","content":[{"type":"text","text":"{}"}]}""")
            reply("""{"stop_reason":"max_tokens","content":[{"type":"text","text":"{\"storeName"}]}""")
            reply("""{"stop_reason":"end_turn","content":[{"type":"thinking","thinking":""}]}""")
            reply("not json")
            repeat(4) {
                val error = assertFailsWith<ClaudeReceiptError.ResponseParsingFailed> { client.read("x", "k") }
                assertEquals("Could not read the API response structure.", error.message)
            }
        }

    @Test
    fun `refused requests read as iOS words them`() =
        runBlocking<Unit> {
            reply("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""", 401)
            reply("""{"type":"error","error":{"type":"rate_limit_error"}}""", 429)
            reply("""{"type":"error","error":{"type":"overloaded_error"}}""", 529)
            assertEquals(
                "Invalid API key (401). Check Settings → Receipt AI.",
                assertFailsWith<ClaudeReceiptError.ApiError> { client.read("x", "k") }.message,
            )
            assertEquals(
                "Rate limited (429). Please wait a moment and try again.",
                assertFailsWith<ClaudeReceiptError.ApiError> { client.read("x", "k") }.message,
            )
            val overloaded = assertFailsWith<ClaudeReceiptError.ApiError> { client.read("x", "k") }
            assertEquals("API error 529. Check your key and connection.", overloaded.message)
            assertEquals(529, overloaded.status)
        }

    @Test
    fun `no reply at all is the transport's error`() =
        runBlocking<Unit> {
            server.close()
            assertFailsWith<IOException> { client.read("x", "k") }
        }

    @Test
    fun `the other refusals read as iOS words them`() {
        assertEquals("No Anthropic API key configured. Add one in Settings → Receipt AI.", ClaudeReceiptError.NoApiKey().message)
        assertEquals("Could not compress the receipt image for upload.", ClaudeReceiptError.ImageEncodingFailed().message)
        assertEquals("Claude returned data that could not be parsed as a receipt.", ClaudeReceiptError.JsonParseFailed().message)
        assertEquals(90, AnthropicReceiptClient.TIMEOUT.inWholeSeconds)
    }
}
