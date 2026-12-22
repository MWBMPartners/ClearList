package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals

/** ios/ClearlistTests/AttentionInviteVectors.json through [AttentionInvites]. A test of the build: the iOS tree is not on a device. */
class AttentionInvitesTest {
    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.long

    private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.boolean

    @Test
    fun `every attention invite vector`() {
        val cases = VectorCases.read("AttentionInviteVectors.json")
        assertEquals(15, cases.size)
        cases.forEach { case ->
            val links =
                case.objects("links").map {
                    AttentionInvites.Link(
                        it.text("id")!!,
                        it.text("listID")!!,
                        it.number("created"),
                        it.number("expires"),
                        it.flag("used"),
                        it.flag("revoked"),
                    )
                }
            val dismissed =
                case
                    .getValue("dismissed")
                    .jsonArray
                    .map { it.jsonPrimitive.content }
                    .toSet()
            val rows =
                AttentionInvites.rows(case.flag("opened"), links, dismissed, case.number("now")).map {
                    json("kind" to it.kind.name.lowercase(), "inviteID" to it.inviteId, "listID" to it.listId)
                }
            assertEquals(case.getValue("expect"), JsonArray(rows), case.text("name"))
        }
    }
}
