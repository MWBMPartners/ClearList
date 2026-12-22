package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

private const val MINE =
    """{"v":1,"type":"tile","fields":[{"id":"f1","label":"Price","kind":"money","minor":2450,"currency":"GBP","basis":"you"}],""" +
        """"places":[{"id":"p1","role":"taken","lat":52.2001,"lon":0.12,"basis":"seen"}],"source":{"import":"abc","subject":0}}"""

/** iOS `ItemFactsStorageTests`: how item details and a list's purpose are stored and synced (API_CONTRACT §19). */
class ItemFactsStorageTest {
    @BeforeEach fun live() = UniversalColumns.seen()

    @AfterEach fun reset() {
        UniversalColumns.live = false
    }

    @Test
    fun `where a photo was taken and its capture stay on the phone`() {
        val sent = ItemFactsWire.shared(MINE)!!
        assertTrue("taken" !in sent && "source" !in sent && "places" !in sent)
        assertTrue("\"minor\":2450" in sent)
        val back = ItemFactsWire.keepingLocal(sent, MINE)
        assertTrue("\"role\":\"taken\"" in back && "\"import\":\"abc\"" in back)
        assertEquals(sent, ItemFactsWire.shared(back))
    }

    @Test
    fun `a newer version travels as it is and an oversize one is not sent`() {
        assertEquals("""{"later":[1,2.5,true,null],"v":7}""", ItemFactsWire.shared("""{"v":7,"later":[1,2.50,true,null]}"""))
        for (bad in listOf("", "[1]", "{}", """{"v":"1"}""", """{"v":1,"summary":"${"a".repeat(16_400)}"}""")) {
            assertNull(ItemFactsWire.shared(bad))
        }
    }

    /** ios/ClearlistTests/ItemFactsWireVectors.json, which iOS's `ItemFactsStorageTests` runs too. */
    @Test
    fun `a shared list gets only what a preview shows`() {
        val cases = (Json.parseToJsonElement(IosSources.read("ClearlistTests/ItemFactsWireVectors.json")) as JsonObject)["cases"]
        for (case in cases as JsonArray) {
            case as JsonObject
            val name = case["name"].toString()

            fun value(text: String?) = text?.let(Json::parseToJsonElement)
            val local = case["local"].toString()
            val sent = ItemFactsWire.forList(local)
            assertEquals(case["sent"], value(sent), name)
            assertEquals(sent, ItemFactsWire.forList(sent), name)
            val received = case["received"] ?: continue
            val after = ItemFactsWire.keepingLocal(ItemFactsWire.forList(received.toString())!!, local)
            assertEquals(case["after"], value(after), name)
        }
    }

    /** The two routes to a shared list: an item's first push, and a first share's sole-writer row. The backup keeps the rest. */
    @Test
    fun `only the owner's backup keeps quotes`() {
        var item = ListItem(name = "Tile")
        item = item.copy(factsJson = """{"v":1,"fields":[{"id":"f1","label":"Size","kind":"text","text":"S","said":"Ms Ode, size S"}]}""")
        for (sole in listOf(false, true)) {
            assertFalse("Ode" in SupabaseRows.item(item, UUID.randomUUID(), "u", sole)["facts"].toString())
        }
        assertTrue("Ode" in SupabaseRows.item(item, UUID.randomUUID(), "u", soleWriter = true, backup = true)["facts"].toString())
        assertFalse("Ode" in SyncedItemFields.from(item).facts!!)
        val huge = item.copy(factsJson = """{"v":1,"summary":"${"a".repeat(16_400)}"}""")
        assertEquals(JsonNull, SupabaseRows.item(huge, UUID.randomUUID(), "u", soleWriter = true)["facts"])
    }

    @Test
    fun `rows name details only for an item that had them`() {
        val item = ListItem(name = "Tile")
        for (sole in listOf(false, true)) assertFalse("facts" in SupabaseRows.item(item, UUID.randomUUID(), "u", sole))
        val column = SupabaseRows.item(item.copy(factsJson = MINE), UUID.randomUUID(), "u")["facts"] as JsonObject
        assertEquals(JsonPrimitive("tile"), column["type"])
        assertTrue("source" !in column && "places" !in column)
        val cleared = item.copy(factsJson = "")
        assertEquals(JsonNull, SupabaseRows.item(cleared, UUID.randomUUID(), "u", soleWriter = true)["facts"])
        assertFalse("facts" in SupabaseRows.item(cleared, UUID.randomUUID(), "u"))
    }

    @Test
    fun `details sync both ways and an unnamed column leaves them`() {
        var item = ListItem(name = "Tile")
        val base = SyncedItemFields.from(item)
        item = item.copy(factsJson = MINE)
        val edited = SyncedItemFields.from(item)
        assertEquals(setOf("facts"), edited.changes(base).keys)
        assertEquals(edited.facts, base.merging(edited, base).facts)

        fun row(facts: String?): RemoteListItem =
            SyncJson.decodeFromString(
                RemoteListItem.serializer(),
                """{"id":"${item.id}","list_id":"${UUID.randomUUID()}","name":"Tile","emoji":"","quantity":1,"unit":"each",""" +
                    """"category":"other","is_checked":false,"sort_order":0,"updated_at":"2026-12-22T10:00:00Z"""" +
                    (facts?.let { ",\"facts\":$it" } ?: "") + "}",
            )

        fun receive(facts: String?) {
            item = SyncedItemFields.from(row(facts), item).applyTo(item)
        }
        receive(null)
        assertEquals(MINE, item.factsJson)
        receive(edited.facts)
        assertEquals(MINE, item.factsJson)
        receive("""{"v":1,"type":"stone"}""")
        assertTrue("stone" in item.factsJson!! && "\"taken\"" in item.factsJson!!)
        receive("null")
        assertNull(item.factsJson)
    }

    @Test
    fun `nothing is sent or changed while the server has no column`() {
        UniversalColumns.live = false
        val item = ListItem(name = "Tile", factsJson = MINE)
        for (sole in listOf(false, true)) assertFalse("facts" in SupabaseRows.item(item, UUID.randomUUID(), "u", sole))
        val fields = SyncedItemFields.from(item)
        assertNull(fields.facts)
        assertEquals(MINE, fields.applyTo(item).factsJson)
        // A journal from before a restart never clears the column.
        assertTrue(fields.changes(fields.copy(facts = """{"v":1}""")).isEmpty())
        val list = ClearList(name = "Bathroom", purpose = "Ideas")
        assertFalse("purpose" in SupabaseRows.list(list, "u", soleWriter = true))
        assertEquals("Ideas", SyncedListMetadata.from(list).applyTo(list).purpose)
    }

    @Test
    fun `a list's purpose syncs and clears`() {
        var list = ClearList(name = "Bathroom")
        val base = SyncedListMetadata.from(list)
        assertFalse("purpose" in SupabaseRows.list(list, "u", soleWriter = true))
        list = list.copy(purpose = "Ideas for the bathroom")
        val edited = SyncedListMetadata.from(list)
        assertEquals(JsonPrimitive(list.purpose), edited.changes(base)["purpose"])
        assertEquals(JsonPrimitive(list.purpose), SupabaseRows.list(list, "u")["purpose"])

        fun remote(purpose: String?): SyncedListMetadata =
            SyncedListMetadata.from(
                SyncJson.decodeFromString(
                    RemoteList.serializer(),
                    """{"id":"${list.id}","user_id":"u","name":"Bathroom","emoji":"📝","list_type":"general",""" +
                        """"accent_color_hex":"#007AFF","updated_at":"2026-12-22T10:00:00Z"""" +
                        (purpose?.let { ",\"purpose\":$it" } ?: "") + "}",
                ),
            )
        list = remote(null).merging(edited, edited).applyTo(list)
        assertEquals("Ideas for the bathroom", list.purpose)
        list = remote("null").merging(edited, edited).applyTo(list)
        assertEquals("", list.purpose)
        assertEquals(JsonNull, SupabaseRows.list(list, "u", soleWriter = true)["purpose"])
        assertEquals(JsonNull, SyncedListMetadata.from(list).changes(edited)["purpose"])
    }
}
