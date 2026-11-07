package com.mwbm.clearlist.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

/** `link-preview`'s replies read (iOS `LinkPreviews.outcome`), port of LinkPreviewTests.swift:63-106. */
class LinkPreviewReplyTest {
    private fun json(vararg fields: Pair<String, Any>): String =
        JsonObject(fields.associate { (key, value) -> key to element(value) }).toString()

    private fun element(value: Any): kotlinx.serialization.json.JsonElement =
        when (value) {
            is String -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is Map<*, *> -> JsonObject(value.entries.associate { (key, item) -> key as String to element(item!!) })
            else -> error("unsupported $value")
        }

    /** iOS `LinkPreviewTests.repliesDecodeAndBadFieldsAreDropped`. */
    @Test
    fun `replies decode and bad fields are dropped`() {
        val icon = Base64.getEncoder().encodeToString(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3))
        val full =
            LinkPreviewReply.outcome(
                200,
                json(
                    "title" to "  Le Creuset Casserole ",
                    "imageURL" to "https://Media.Example.com/p/123.jpg",
                    "price" to mapOf("amountMinor" to 23900, "currency" to "GBP"),
                    "icon" to mapOf("mimeType" to "image/png", "base64" to icon),
                ),
            )
        assertEquals(
            LinkPreviewOutcome.Preview(
                LinkPreview(
                    "Le Creuset Casserole",
                    "https://media.example.com/p/123.jpg",
                    LinkPreview.Price(23900, "GBP"),
                    LinkPreview.Icon("image/png", icon),
                ),
            ),
            full,
        )
        // Each bad field is dropped on its own; the title is kept.
        val tooBig = Base64.getEncoder().encodeToString(ByteArray(32 * 1024 + 1))
        val bad: List<Pair<String, Any>> =
            listOf(
                "imageURL" to "http://media.example.com/p.jpg",
                "imageURL" to "https://localhost/p.jpg",
                "imageURL" to 7,
                "price" to mapOf("amountMinor" to 0, "currency" to "GBP"),
                "price" to mapOf("amountMinor" to 10_000_000_000, "currency" to "GBP"),
                "price" to mapOf("amountMinor" to 12.5, "currency" to "GBP"),
                "price" to mapOf("amountMinor" to 1299, "currency" to "gbp"),
                "price" to mapOf("amountMinor" to 1299, "currency" to "POUND"),
                "price" to mapOf("amountMinor" to true, "currency" to "GBP"),
                "price" to mapOf("amountMinor" to "1299", "currency" to "GBP"),
                "icon" to mapOf("mimeType" to "image/svg+xml", "base64" to icon),
                "icon" to mapOf("mimeType" to "image/png", "base64" to tooBig),
                "icon" to mapOf("mimeType" to "image/png", "base64" to "not base64!"),
                // Foundation's Data(base64Encoded:) wants the padding.
                "icon" to mapOf("mimeType" to "image/png", "base64" to icon.trimEnd('=')),
            )
        for (field in bad) {
            assertEquals(
                LinkPreviewOutcome.Preview(LinkPreview("Kettle")),
                LinkPreviewReply.outcome(200, json(field, "title" to "Kettle")),
                "$field",
            )
        }
        assertEquals(
            LinkPreviewOutcome.Preview(LinkPreview("Car", price = LinkPreview.Price(9_999_999_999, "JPY"))),
            LinkPreviewReply.outcome(200, json("price" to mapOf("amountMinor" to 9_999_999_999, "currency" to "JPY"), "title" to "Car")),
        )
        // A whole number written with a fraction or an exponent is still a whole number, as NSNumber reads it.
        assertEquals(
            LinkPreviewOutcome.Preview(LinkPreview("Mug", price = LinkPreview.Price(1200, "GBP"))),
            LinkPreviewReply.outcome(200, """{"title":"Mug","price":{"amountMinor":1.2e3,"currency":"GBP"}}"""),
        )
        // No usable title, or not a preview at all: unavailable.
        for (reply in listOf(
            json("title" to " \n "),
            json("imageURL" to "https://example.com/p.jpg"),
            json("title" to 3),
            "<html>",
            "",
            "[]",
        )) {
            assertEquals(LinkPreviewOutcome.Unavailable, LinkPreviewReply.outcome(200, reply), reply)
        }
        // Rate limits carry their wait; every other status is unavailable.
        assertEquals(
            LinkPreviewOutcome.RetryAfter(120.0),
            LinkPreviewReply.outcome(429, json("error" to "Too many", "code" to "rate_limited", "retryAfter" to 120)),
        )
        assertEquals(LinkPreviewOutcome.Unavailable, LinkPreviewReply.outcome(429, json("error" to "Too many", "code" to "rate_limited")))
        assertEquals(LinkPreviewOutcome.Unavailable, LinkPreviewReply.outcome(429, json("retryAfter" to "120")))
        assertEquals(LinkPreviewOutcome.Unavailable, LinkPreviewReply.outcome(429, json("retryAfter" to -1)))
        for (status in listOf(401, 403, 422, 500, 502, 504)) {
            assertEquals(LinkPreviewOutcome.Unavailable, LinkPreviewReply.outcome(status, json("error" to "x", "code" to "no_preview")))
        }
        assertEquals(
            LinkPreviewOutcome.Preview(LinkPreview("Kettle")),
            LinkPreviewReply.outcome(HttpResponse(200, json("title" to "Kettle"))),
        )
        // The JSON is the cache's, and the wire's: absent fields are left out.
        val encoder = Json { explicitNulls = false }
        assertEquals(
            setOf("title"),
            encoder.parseToJsonElement(encoder.encodeToString(LinkPreview.serializer(), LinkPreview("Kettle"))).jsonObject.keys,
        )
    }
}
