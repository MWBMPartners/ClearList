package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test

/** ios/ClearlistTests/TextBlocksVectors.json through [TextBlocks]; UniversalAnswers.swift answers the same way. */
class TextBlocksVectorsTest {
    @Test
    fun `every vector`() {
        UniversalVectors.check("TextBlocksVectors.json", 26, ::answer)
    }

    internal fun answer(o: JsonObject): JsonObject {
        val pieces =
            o.getValue("pieces").jsonArray.map { piece ->
                TextPiece(piece.jsonArray[0].jsonPrimitive.content, piece.jsonArray[1].jsonArray.map { it.jsonPrimitive.double })
            }
        return JsonObject(mapOf("text" to JsonPrimitive(TextBlocks.text(pieces))))
    }
}
