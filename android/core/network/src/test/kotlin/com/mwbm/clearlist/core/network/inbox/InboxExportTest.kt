package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS InboxExportTests (InboxExportTests.swift): the export's paging, the file it writes then removes, and the delete flow. */
class InboxExportTest {
    private class Server {
        val calls = ArrayList<Pair<String, JsonObject>>()
        var pages: List<JsonObject> = emptyList()
        var status = 200
        var deleteStatus = 200

        /** The account export's pages, by cursor index. Empty means the server lacks the RPC (404 PGRST202). */
        var accountPages: List<JsonObject> = emptyList()
        var accountStatus = 200

        suspend fun edge(
            name: String,
            body: JsonObject,
        ): HttpResponse {
            calls += name to body
            if (status != 200) return HttpResponse(status, """{"hint":"unknown"}""")
            val cursor = (body["cursor"] as? JsonPrimitive)?.contentOrNull
            val index = cursor?.toIntOrNull() ?: 0
            return HttpResponse(200, pages[index].toString())
        }

        val transport =
            InboxTransport { name, body ->
                calls += name to body
                when {
                    name != "clearlist_account_export" -> HttpResponse(deleteStatus, "{}")
                    accountPages.isEmpty() -> HttpResponse(404, """{"code":"PGRST202","message":"no function"}""")
                    accountStatus != 200 -> HttpResponse(accountStatus, """{"code":"XX000"}""")
                    else ->
                        HttpResponse(
                            200,
                            accountPages[(body["p_cursor"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0].toString(),
                        )
                }
            }

        /** Two account pages: `lists` on both, `items` and an unknown section on one; `account` on the first only. */
        fun twoAccountPages(inbox: Boolean) {
            accountPages =
                listOf(
                    buildJsonObject {
                        put("v", 1)
                        put("generated_at", "2026-12-18T10:00:00Z")
                        put("user_id", "u1")
                        put("cursor", "1")
                        put("more", true)
                        put(
                            "account",
                            buildJsonObject {
                                put("profile", buildJsonObject { put("id", "u1") })
                                put(
                                    "betas",
                                    buildJsonObject {
                                        put("smart_inbox", if (inbox) buildJsonObject { put("user_id", "u1") } else JsonNull)
                                        put("trip_ai", JsonNull)
                                    },
                                )
                                put("inbox", buildJsonObject { put("imports", if (inbox) 3 else 0) })
                            },
                        )
                        put(
                            "sections",
                            buildJsonObject {
                                put("lists", JsonArray(listOf(buildJsonObject { put("id", "l1") })))
                                put("items", JsonArray(listOf(buildJsonObject { put("id", "i1") }, buildJsonObject { put("id", "i2") })))
                            },
                        )
                    },
                    buildJsonObject {
                        put("v", 1)
                        put("generated_at", "2026-12-18T10:00:01Z")
                        put("user_id", "u1")
                        put("cursor", JsonNull)
                        put("more", false)
                        put("account", JsonNull)
                        put(
                            "sections",
                            buildJsonObject {
                                put("lists", JsonArray(listOf(buildJsonObject { put("id", "l2") })))
                                put("future_section", JsonArray(listOf(buildJsonObject { put("x", 1) })))
                            },
                        )
                    },
                )
        }

        fun api() = InboxExportApi(transport, ::edge)

        companion object {
            /** Three pages of one import each; the middle cursor is "1", then "2". */
            fun threePages(): Server {
                val server = Server()

                fun page(
                    n: Int,
                    more: Boolean,
                ) = buildJsonObject {
                    put("v", 1)
                    put("generated_at", "2026-12-18T10:00:00Z")
                    put("owner_id", "owner")
                    put("more", more)
                    put("imports", JsonArray(listOf(buildJsonObject { put("import", buildJsonObject { put("id", "import-$n") }) })))
                    put(
                        "originals",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("import_id", "import-$n")
                                    put("attachment_id", "a$n")
                                    put("mime", "application/pdf")
                                    put("url", "https://signed.example/$n?token=secret")
                                    put("expires_in", 600)
                                },
                            ),
                        ),
                    )
                    if (more) put("cursor", "${n + 1}") else put("cursor", kotlinx.serialization.json.JsonNull)
                    put(
                        "account",
                        if (n ==
                            0
                        ) {
                            buildJsonObject { put("settings", buildJsonObject { put("retention_days", 30) }) }
                        } else {
                            kotlinx.serialization.json.JsonNull
                        },
                    )
                }
                server.pages = listOf(page(0, true), page(1, true), page(2, false))
                return server
            }
        }
    }

    private fun scratch(): File = Files.createTempDirectory("inbox-export-tests-").toFile()

    /** Downloads that answer "original" for each link, record what they were asked for, and fail or answer another status by link. */
    private class Downloads(
        val base: File,
        val status: Map<String, Int> = emptyMap(),
        val throws: Set<String> = emptySet(),
    ) {
        val asked = ArrayList<String>()
        val source =
            InboxExportOriginals(
                isAllowed = { it.startsWith("https://signed.example/") },
                download = { url ->
                    asked += url
                    val key = url.substringAfter("example/").substringBefore('?')
                    if (key in throws) throw java.io.IOException("offline")
                    val file = File(base, "dl-${asked.size}").apply { writeText("original") }
                    InboxDownload(status[key] ?: 200, "application/pdf", file)
                },
            )
    }

    private fun zipText(zip: File): Map<String, String> =
        ZipFile(zip).use { z ->
            z.entries().toList().associate {
                it.name.removePrefix("${InboxExportFiles.CONTENT_NAME}/") to
                    z.getInputStream(it).readBytes().decodeToString()
            }
        }

    private fun model(
        server: Server,
        base: File,
        downloads: Downloads? = Downloads(scratch()),
        forget: suspend () -> Unit = {},
    ) = InboxDataModel(server.api(), downloads?.source, base, forget)

    private suspend fun build(
        server: Server,
        downloads: Downloads?,
    ) = InboxExportFiles.write(scratch()) { zip, prefix -> InboxExportBuilder.build(server.api(), downloads?.source, zip, prefix) }

    private fun documentOf(built: InboxExportBuilder.Built) = Json.parseToJsonElement(built.json.decodeToString()) as JsonObject

    private fun originalsOf(built: InboxExportBuilder.Built) = documentOf(built)["originals"] as JsonArray

    @Test
    fun `export pages until the server says there is no more`() =
        runBlocking {
            val server = Server.threePages()
            val (_, built) = build(server, Downloads(scratch()))
            assertEquals(3, server.calls.size)
            assertTrue(
                server.calls.all {
                    it.first == "inbox-api" &&
                        (it.second["op"] as JsonPrimitive).content == "export" &&
                        (it.second["limit"] as JsonPrimitive).content == "25"
                },
            )
            assertEquals(listOf(null, "1", "2"), server.calls.map { (it.second["cursor"] as? JsonPrimitive)?.contentOrNull })
            assertTrue(built.imports == 3 && built.originals == 3)
            val document = documentOf(built)
            assertEquals("owner", (document["owner_id"] as JsonPrimitive).content)
            assertTrue((document["account"] as JsonObject).containsKey("settings"))
        }

    @Test
    fun `signed links never reach the file`() =
        runBlocking {
            val (files, _) = build(Server.threePages(), Downloads(scratch()))
            val entries = zipText(files.zip)
            val json = entries.getValue(InboxExportFiles.JSON_NAME)
            assertTrue(!json.contains("signed.example") && !json.contains("token=secret") && !json.contains("expires_in"))
            assertTrue(json.contains("attachment_id"))
            assertTrue(entries.values.none { it.contains("token=secret") })
        }

    @Test
    fun `a cursor that does not move stops the export`() =
        runBlocking {
            val server = Server()
            server.pages =
                listOf(
                    buildJsonObject {
                        put("more", true)
                        put("cursor", "0")
                        put("imports", JsonArray(emptyList()))
                    },
                )
            assertFailsWith<InboxApiError> { build(server, null) }
            assertEquals(2, server.calls.size)
        }

    @Test
    fun `each retained original is downloaded through its link into the folder with the link dropped`() =
        runBlocking {
            val server = Server.threePages()
            val downloads = Downloads(scratch())
            val (files, built) = build(server, downloads)
            assertEquals((0..2).map { "https://signed.example/$it?token=secret" }, downloads.asked)
            assertTrue(built.included == 3 && built.missing.isEmpty())
            val entries = zipText(files.zip)
            for (n in 0..2) assertEquals("original", entries.getValue("originals/a$n.pdf"))
            val originals = originalsOf(built).map { it as JsonObject }
            assertEquals(
                listOf("originals/a0.pdf", "originals/a1.pdf", "originals/a2.pdf"),
                originals.map { (it["file"] as JsonPrimitive).content },
            )
            assertTrue(originals.all { it["url"] == null && it["not_included"] == null })
        }

    @Test
    fun `an original that fails is listed and the export carries on`() =
        runBlocking {
            val server = Server.threePages()
            // The download is keyed by the link's last path part: "1" and "2".
            val downloads = Downloads(scratch(), status = mapOf("1" to 500), throws = setOf("2"))
            val (files, built) = build(server, downloads)
            assertTrue(built.imports == 3 && built.included == 1)
            assertEquals(
                listOf(
                    InboxExportMissing("import-1", "a1", InboxExportMissing.Reason.FAILED),
                    InboxExportMissing("import-2", "a2", InboxExportMissing.Reason.FAILED),
                ),
                built.missing,
            )
            val entries = zipText(files.zip)
            assertFalse(entries.containsKey("originals/a1.pdf"))
            val readme = InboxExportFiles.readme(built.missing)
            assertTrue(readme.contains("import import-1, attachment a1") && readme.contains("import import-2, attachment a2"))
            assertTrue(!readme.contains("signed.example") && !readme.contains("secret"))
            assertTrue(entries.getValue(InboxExportFiles.README_NAME).contains("attachment a2"))
            val originals = originalsOf(built).map { it as JsonObject }
            assertTrue(originals[0]["file"] != null && originals[1]["file"] == null)
            assertEquals("couldn't be downloaded", (originals[1]["not_included"] as JsonPrimitive).content)
        }

    @Test
    fun `the total size is bounded and an overflow is listed not fetched`() =
        runBlocking {
            val server = Server.threePages()

            // The second original says it is over the per-file bound, the third over what is left of the total.
            fun size(
                page: Int,
                bytes: Long,
            ) {
                val obj = server.pages[page]
                val original = (obj["originals"] as JsonArray)[0] as JsonObject
                val changed = JsonObject(original + ("byte_size" to JsonPrimitive(bytes)))
                server.pages =
                    server.pages.toMutableList().also { it[page] = JsonObject(obj + ("originals" to JsonArray(listOf(changed)))) }
            }
            size(0, InboxExportBuilder.MAX_ORIGINAL_BYTES)
            size(1, InboxExportBuilder.MAX_ORIGINAL_BYTES + 1)
            size(2, InboxExportBuilder.MAX_TOTAL_BYTES)
            val downloads = Downloads(scratch())
            val (_, built) = build(server, downloads)
            // The first says it is as big as one may be, but its real file is small: it counts what it really took.
            assertEquals(listOf(InboxExportMissing.Reason.TOO_LARGE, InboxExportMissing.Reason.TOO_LARGE), built.missing.map { it.reason })
            assertEquals(1, downloads.asked.size, "only the one that fits is fetched")
        }

    @Test
    fun `a link that is missing or not https is never fetched`() =
        runBlocking {
            val server = Server.threePages()

            fun set(
                page: Int,
                key: String,
                value: kotlinx.serialization.json.JsonElement,
            ) {
                val obj = server.pages[page]
                val original = (obj["originals"] as JsonArray)[0] as JsonObject
                server.pages =
                    server.pages.toMutableList().also {
                        it[page] = JsonObject(obj + ("originals" to JsonArray(listOf(JsonObject(original + (key to value))))))
                    }
            }
            set(0, "url", JsonNull)
            set(1, "url", JsonPrimitive("http://signed.example/1"))
            set(2, "attachment_id", JsonPrimitive("../escape"))
            val downloads = Downloads(scratch())
            val (_, built) = build(server, downloads)
            assertTrue(
                downloads.asked.isEmpty() &&
                    built.missing.size == 3 &&
                    built.missing.all {
                        it.reason == InboxExportMissing.Reason.NO_LINK
                    },
            )
        }

    @Test
    fun `a link that is not the storage host is never followed`() =
        runBlocking {
            val downloads = Downloads(scratch())
            val refusing = InboxExportOriginals({ false }, downloads.source.download)
            val (files, built) =
                InboxExportFiles.write(
                    scratch(),
                ) { zip, prefix -> InboxExportBuilder.build(Server.threePages().api(), refusing, zip, prefix) }
            assertTrue(downloads.asked.isEmpty())
            assertEquals(3, built.missing.size)
            assertTrue(zipText(files.zip).keys.none { it.startsWith("originals/") })
        }

    @Test
    fun `the export is one zip that is removed when the sheet closes`() =
        runBlocking {
            val base = scratch()
            val m = model(Server.threePages(), base)
            m.export()
            val files = assertNotNull(m.shareFiles)
            assertEquals(InboxExportFiles.ZIP_NAME, files.zip.name)
            // The zip's signature, "PK".
            assertEquals(
                "PK",
                files.zip
                    .readBytes()
                    .take(2)
                    .toByteArray()
                    .decodeToString(),
            )
            // Only the zip is left to share.
            assertEquals(
                listOf(InboxExportFiles.ZIP_NAME),
                files.directory
                    .list()
                    .orEmpty()
                    .toList(),
            )
            m.exportFinished()
            assertNull(m.shareFiles)
            assertFalse(files.directory.exists())
            assertTrue(base.listFiles().orEmpty().isEmpty())
            assertTrue(!m.isBusy && m.message == null)
        }

    @Test
    fun `the folder holds the JSON the readme and the originals before it is zipped`() =
        runBlocking {
            val (files, built) = build(Server.threePages(), Downloads(scratch()))
            val names = ZipFile(files.zip).use { z -> z.entries().toList().map { it.name } }
            val content = InboxExportFiles.CONTENT_NAME
            assertEquals(
                listOf(
                    "$content/README.txt",
                    "$content/clearlist-smart-inbox-export.json",
                ).plus((0..2).map { "$content/originals/a$it.pdf" }).sorted(),
                names.sorted(),
            )
            assertEquals(
                3,
                (
                    Json.parseToJsonElement(
                        zipText(files.zip).getValue(InboxExportFiles.JSON_NAME),
                    ) as JsonObject
                )["imports"]?.let {
                    (it as JsonArray).size
                },
            )
            assertTrue(
                InboxExportFiles.README.contains("\"file\" path") && !InboxExportFiles.README.contains("without the files themselves"),
            )
            assertEquals(3, built.included)
        }

    @Test
    fun `a left over export folder is cleared before the next one`() =
        runBlocking {
            val base = scratch()
            val stale = File(base, InboxExportFiles.FOLDER_PREFIX + "old").apply { mkdirs() }
            val other = File(base, "keep-me").apply { mkdirs() }
            val m = model(Server.threePages(), base)
            m.export()
            assertTrue(!stale.exists() && other.exists())
            m.exportFinished()
        }

    @Test
    fun `a failed export writes nothing and says so`() =
        runBlocking {
            val base = scratch()
            val server = Server()
            server.status = 503
            val m = model(server, base)
            m.export()
            assertTrue(m.shareFiles == null && m.isFailure && m.message != null)
            assertTrue(base.listFiles().orEmpty().isEmpty())
        }

    @Test
    fun `delete calls the server then the device`() =
        runBlocking {
            val server = Server()
            val order = ArrayList<String>()
            val api =
                InboxExportApi(
                    InboxTransport { name, body ->
                        order += "server"
                        server.transport.rpc(name, body)
                    },
                    server::edge,
                )
            val m = InboxDataModel(api, null, scratch(), { order += "device" })
            m.deleteAll()
            assertEquals(listOf("server", "device"), order)
            assertEquals(listOf("inbox_delete_my_data"), server.calls.map { it.first })
            assertTrue(!m.isFailure && m.message?.contains("deleted") == true && !m.isBusy)
        }

    // S2-22 (P1-L3): iOS deleteStopsUploadsInFlightBeforeItCallsTheServer.
    @Test
    fun `delete stops uploads in flight before it calls the server`() =
        runBlocking {
            val server = Server()
            val order = ArrayList<String>()
            val api =
                InboxExportApi(
                    InboxTransport { name, body ->
                        order += "server"
                        server.transport.rpc(name, body)
                    },
                    server::edge,
                )
            val m = InboxDataModel(api, null, scratch(), { order += "device" }) { order += "uploads" }
            m.deleteAll()
            assertEquals(listOf("uploads", "server", "device"), order)
        }

    @Test
    fun `a failed server delete leaves the device alone`() =
        runBlocking {
            val server = Server()
            server.deleteStatus = 500
            var forgot = false
            val m = InboxDataModel(server.api(), null, scratch(), { forgot = true })
            m.deleteAll()
            assertTrue(!forgot && m.isFailure && m.message != null)
        }

    // GDPR E-01: Download My Data

    @Test
    fun `the account export pages with the cursor and joins the sections`() =
        runBlocking {
            val server = Server()
            server.twoAccountPages(inbox = false)
            val built = AccountExportBuilder.build(server.api())
            assertEquals(listOf("clearlist_account_export", "clearlist_account_export"), server.calls.map { it.first })
            assertEquals(listOf(null, "1"), server.calls.map { (it.second["p_cursor"] as? JsonPrimitive)?.contentOrNull })
            assertTrue(server.calls.all { (it.second["p_limit"] as JsonPrimitive).content == "500" })
            assertEquals(2, built.pages)
            assertEquals(5, built.rows)
            assertFalse(built.inboxEnabled)
            val document = Json.parseToJsonElement(built.json.decodeToString()) as JsonObject
            assertEquals("u1", (document["user_id"] as JsonPrimitive).content)
            assertNotNull((document["account"] as JsonObject)["profile"])
            val sections = document["sections"] as JsonObject
            assertEquals(listOf("l1", "l2"), (sections["lists"] as JsonArray).map { ((it as JsonObject)["id"] as JsonPrimitive).content })
            assertEquals(2, (sections["items"] as JsonArray).size)
            // A section this app doesn't know is kept.
            assertEquals(1, (sections["future_section"] as JsonArray).size)
        }

    @Test
    fun `a missing RPC is unavailable and a cursor that stays stops the export`() =
        runBlocking {
            val server = Server()
            assertFailsWith<AccountExportUnavailable> { AccountExportBuilder.build(server.api()) }
            server.accountPages =
                listOf(
                    buildJsonObject {
                        put("more", true)
                        put("cursor", "0")
                        put("sections", JsonObject(emptyMap()))
                    },
                )
            assertFailsWith<InboxApiError> { AccountExportBuilder.build(server.api()) }
            assertEquals(3, server.calls.size)
        }

    @Test
    fun `the download is one zip with the account JSON the inbox files and a readme for both`() =
        runBlocking {
            val base = scratch()
            val server = Server.threePages()
            server.twoAccountPages(inbox = true)
            val m = model(server, base)
            m.export()
            val files = assertNotNull(m.shareFiles)
            assertEquals(InboxExportFiles.ZIP_NAME, files.zip.name)
            val entries = zipText(files.zip)
            assertTrue(InboxExportFiles.ACCOUNT_JSON_NAME in entries && InboxExportFiles.JSON_NAME in entries)
            assertEquals(3, entries.keys.count { it.startsWith("originals/") })
            val readme = entries.getValue(InboxExportFiles.README_NAME)
            assertTrue(
                InboxExportFiles.ACCOUNT_JSON_NAME in readme && InboxExportFiles.JSON_NAME in readme && "can't produce it yet" !in readme,
            )
            m.exportFinished()
            assertTrue(base.listFiles().orEmpty().isEmpty())
        }

    @Test
    fun `an account without the inbox gets no inbox files and no inbox call`() =
        runBlocking {
            val server = Server.threePages()
            server.twoAccountPages(inbox = false)
            val m = model(server, scratch())
            m.export()
            val entries = zipText(assertNotNull(m.shareFiles).zip)
            assertEquals(setOf(InboxExportFiles.ACCOUNT_JSON_NAME, InboxExportFiles.README_NAME), entries.keys)
            assertTrue(server.calls.none { it.first == InboxOriginalLinks.FUNCTION })
            assertFalse(InboxExportFiles.JSON_NAME in entries.getValue(InboxExportFiles.README_NAME))
            m.exportFinished()
        }

    @Test
    fun `a server without the RPC falls back to the inbox-only zip and the readme says so`() =
        runBlocking {
            val m = model(Server.threePages(), scratch())
            m.export()
            val entries = zipText(assertNotNull(m.shareFiles).zip)
            assertFalse(InboxExportFiles.ACCOUNT_JSON_NAME in entries)
            assertTrue(InboxExportFiles.JSON_NAME in entries)
            assertTrue("can't produce it yet" in entries.getValue(InboxExportFiles.README_NAME))
            assertFalse(m.isFailure)
            m.exportFinished()
        }

    @Test
    fun `an account export failure that is not missing stops the download`() =
        runBlocking {
            val base = scratch()
            val server = Server.threePages()
            server.twoAccountPages(inbox = true)
            server.accountStatus = 503
            val m = model(server, base)
            m.export()
            assertNull(m.shareFiles)
            assertTrue(m.isFailure && m.message == InboxDataModel.EXPORT_FAILED)
            assertTrue(base.listFiles().orEmpty().isEmpty())
        }

    @Test
    fun `the device file and its note are only there when asked`() =
        runBlocking {
            for (device in listOf(null, "{}".toByteArray())) {
                val (files, _) = InboxExportFiles.writeDownload(scratch(), "{}".toByteArray(), false, device) { _, _ -> null }
                val entries = zipText(files.zip)
                assertEquals(device != null, InboxExportFiles.DEVICE_JSON_NAME in entries)
                assertEquals(device != null, InboxExportFiles.DEVICE_JSON_NAME in entries.getValue(InboxExportFiles.README_NAME))
                files.remove()
            }
        }

    @Test
    fun `the readme names each file present`() {
        val both = InboxExportFiles.readme(InboxExportFiles.Parts(account = true, inbox = true))
        assertTrue("clearlist-account-export.json" in both && "clearlist-smart-inbox-export.json" in both)
        assertFalse("clearlist-smart-inbox-export.json" in InboxExportFiles.readme(InboxExportFiles.Parts(account = true, inbox = false)))
        val missing = listOf(InboxExportMissing("i", "a", InboxExportMissing.Reason.FAILED))
        assertTrue("attachment a" in InboxExportFiles.readme(InboxExportFiles.Parts(account = true, inbox = true, missing = missing)))
    }
}
