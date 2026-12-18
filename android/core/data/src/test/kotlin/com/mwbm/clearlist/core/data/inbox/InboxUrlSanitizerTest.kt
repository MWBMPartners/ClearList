package com.mwbm.clearlist.core.data.inbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The link cleaner against the shared vectors `supabase/tests/url-sanitize-vectors.json` (read from the repository, never copied). */
class InboxUrlSanitizerTest {
    @Test
    fun everySharedVectorGetsTheSameAnswer() {
        assertTrue(cases.size >= 20)
        for (case in cases) {
            val input =
                case.jsonObject
                    .getValue("input")
                    .jsonPrimitive.content
            assertEquals(
                case.jsonObject
                    .getValue("expected")
                    .jsonPrimitive.content,
                InboxUrlSanitizer.clean(input),
                case.jsonObject
                    .getValue("name")
                    .jsonPrimitive.content,
            )
        }
    }

    @Test
    fun theOutboxQueuesTheCleanedLink() {
        val dir =
            kotlin.io.path
                .createTempDirectory("inbox-url")
                .toFile()
        try {
            val box = InboxOutbox(dir)
            val item = box.enqueueUrl("https://shop.example/p/1?utm_source=a&color=red&token=zz#top", "alice", java.util.UUID.randomUUID())
            assertEquals("https://shop.example/p/1?color=red", item.url)
            assertEquals("https://shop.example/p/1?color=red", box.items("alice").single().url)
        } finally {
            dir.deleteRecursively()
        }
    }

    private companion object {
        val cases: JsonArray by lazy {
            val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
            val file =
                generateSequence(start) { it.parentFile }
                    .map { File(it, "supabase/tests/url-sanitize-vectors.json") }
                    .firstOrNull { it.isFile }
                    ?: error("supabase/tests/url-sanitize-vectors.json not found above $start")
            Json
                .parseToJsonElement(file.readText())
                .jsonObject
                .getValue("cases")
                .jsonArray
        }
    }
}
