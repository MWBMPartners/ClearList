package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** ios/ClearlistTests/SavedPlaceVectors.json through [SavedPlaces]. A test of the build: the iOS tree is not on a device. */
class SavedPlacesTest {
    @Test
    fun `every saved place vector`() {
        val cases = VectorCases.read("SavedPlaceVectors.json")
        assertEquals(10, cases.size)
        cases.forEach { case ->
            val entries =
                case.objects("entries").map {
                    SavedPlaces.Entry(
                        id = it.text("id")!!,
                        name = it.text("name")!!,
                        placeName = it.text("placeName"),
                        lat = it["lat"]?.jsonPrimitive?.doubleOrNull,
                        lng = it["lng"]?.jsonPrimitive?.doubleOrNull,
                        mapsId = it.text("mapsID"),
                        day = it.text("day"),
                        list = it.text("list"),
                        crossedOut = it["crossedOut"]?.jsonPrimitive?.booleanOrNull == true,
                    )
                }
            val rows = SavedPlaces.rows(entries).map { json("id" to it.id, "title" to it.title, "day" to it.day, "list" to it.list) }
            assertEquals(case.getValue("expect"), JsonArray(rows), case.text("name"))
        }
    }
}
