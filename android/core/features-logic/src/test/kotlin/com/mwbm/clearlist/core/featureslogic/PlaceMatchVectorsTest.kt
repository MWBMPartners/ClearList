package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test

/** ios/ClearlistTests/PlaceMatchVectors.json through [PlaceMatch]; UniversalAnswers.swift answers the same way. */
class PlaceMatchVectorsTest {
    @Test
    fun `every vector`() {
        UniversalVectors.check("PlaceMatchVectors.json", 40, ::answer)
    }

    internal fun answer(o: JsonObject): JsonObject =
        UniversalVectors
            .encode(
                PlaceMatch.match(Json.decodeFromJsonElement(o.getValue("sign")), Json.decodeFromJsonElement(o.getValue("results"))),
            ).jsonObject
}
