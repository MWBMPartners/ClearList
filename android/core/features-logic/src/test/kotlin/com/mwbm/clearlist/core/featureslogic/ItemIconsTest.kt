package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A name leads to the picture it should: the cases iOS's ItemIconTests runs, on the pictures both phones ship. */
class ItemIconsTest {
    private val library =
        ItemIconLibrary(IosSources.read("../android/core/designsystem/src/main/assets/item-icons.txt"))

    @Test
    fun aNameLeadsToItsPicture() {
        val cases =
            Json
                .parseToJsonElement(IosSources.read("../supabase/tests/item-icon-vectors.json"))
                .jsonObject
                .getValue("cases")
                .jsonArray
                .map { it.jsonObject }
        assertTrue(cases.size >= 300)
        val failures =
            cases.mapNotNull { case ->
                val name = case.getValue("name").jsonPrimitive.content
                val wanted = case["icon"]?.jsonPrimitive?.contentOrNull
                val got = library.match(name, case.getValue("job").jsonPrimitive.boolean)?.name
                if (got == wanted) null else "$name: expected $wanted, got $got"
            }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun everyItemHasAPicture() {
        for (type in ListType.entries) {
            for (aisle in AisleCategory.entries) assertNotNull(library.drawing("Zzqx", aisle, type), "${type.raw} ${aisle.raw}")
        }
        assertEquals(
            library.drawing("Milk", AisleCategory.DAIRY, ListType.GROCERY),
            library.drawing("Buy some milk", AisleCategory.OTHER, ListType.GENERAL),
        )
    }
}
