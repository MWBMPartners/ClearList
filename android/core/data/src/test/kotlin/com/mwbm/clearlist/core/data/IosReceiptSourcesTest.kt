package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AnthropicReceiptClient
import com.mwbm.clearlist.core.network.ClaudeReceiptError
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Reads iOS's receipt AI service (ios/Clearlist/ServicesClaudeReceiptService.swift, in this repository) and checks the
 * personal-key request against it: the prompt word for word, the model, the headers and the error wording. A change
 * there fails this test until Android's [AnthropicReceiptClient] follows it. Runs on the JDK only (`JvmTests.buildOnly`).
 */
class IosReceiptSourcesTest {
    private val swift: String by lazy {
        val directory =
            System.getProperty("clearlist.iosSources")?.let(::File)
                ?: fail("clearlist.iosSources isn't set (core/data/build.gradle.kts sets it)")
        File(directory, "ServicesClaudeReceiptService.swift").readText()
    }

    @Test
    fun `the prompt is iOS's, word for word`() {
        val start = swift.indexOf("let prompt = \"\"\"\n")
        assertTrue(start >= 0, "iOS's prompt literal")
        val body = swift.substring(start + "let prompt = \"\"\"\n".length)
        val closing = body.indexOf("\n        \"\"\"")
        // A Swift multi-line literal drops its closing delimiter's indentation (8 spaces) from every line.
        val prompt = body.substring(0, closing).lines().joinToString("\n") { it.removePrefix("        ") }
        assertEquals(prompt, AnthropicReceiptClient.PROMPT)
    }

    @Test
    fun `the model, headers and body settings are iOS's`() {
        assertTrue("private static let model    = \"${AnthropicReceiptClient.MODEL}\"" in swift)
        assertTrue("URL(string: \"${AnthropicReceiptClient.ENDPOINT}\")" in swift)
        assertTrue(
            "request.setValue(\"${AnthropicReceiptClient.ANTHROPIC_VERSION}\",       forHTTPHeaderField: \"anthropic-version\")" in swift,
        )
        assertTrue("request.setValue(\"${AnthropicReceiptClient.ANTHROPIC_BETA}\", forHTTPHeaderField: \"anthropic-beta\")" in swift)
        assertTrue("request.timeoutInterval = ${AnthropicReceiptClient.TIMEOUT.inWholeSeconds}" in swift)
        assertTrue("\"max_tokens\": 8000," in swift)
        assertTrue("\"output_config\": [\"effort\": \"low\"]," in swift)
        assertTrue("\"fallbacks\": \"default\"," in swift)
    }

    @Test
    fun `the errors read as iOS words them`() {
        val messages =
            listOf(
                ClaudeReceiptError.NoApiKey().message,
                ClaudeReceiptError.ImageEncodingFailed().message,
                ClaudeReceiptError.ApiError(401, "").message,
                ClaudeReceiptError.ApiError(429, "").message,
                ClaudeReceiptError.ResponseParsingFailed().message,
                ClaudeReceiptError.JsonParseFailed().message,
            )
        for (message in messages) assertTrue("\"$message\"" in swift, message)
        assertTrue("return \"API error \\(code). Check your key and connection.\"" in swift)
        assertEquals("API error 500. Check your key and connection.", ClaudeReceiptError.ApiError(500, "").message)
    }
}
