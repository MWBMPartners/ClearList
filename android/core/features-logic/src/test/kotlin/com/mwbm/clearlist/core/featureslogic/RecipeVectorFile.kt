package com.mwbm.clearlist.core.featureslogic

import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** A vector file read with [RecipeJson] itself, for the tests of the recipe document and the week's shopping. */
internal class RecipeVectorFile(
    text: String,
) {
    private val root = assertNotNull(RecipeJson.parse(text, 4_000_000))

    /** A vector dropped from the file fails here, not silently. */
    fun cases(
        group: String,
        count: Int,
    ): List<RecipeJson> {
        val cases = root.items(group)
        assertEquals(count, cases.size, group)
        return cases
    }
}

internal operator fun RecipeJson.get(key: String): RecipeJson? = (this as? RecipeJson.Obj)?.get(key)

internal fun RecipeJson.text(key: String): String? = get(key)?.stringValue

internal fun RecipeJson.flag(key: String): Boolean? = get(key)?.boolValue

internal fun RecipeJson.number(key: String): Int? = get(key)?.longValue?.toInt()

internal fun RecipeJson.items(key: String): List<RecipeJson> = get(key)?.arrayValue.orEmpty()

internal fun RecipeJson.strings(key: String): List<String> = items(key).mapNotNull { it.stringValue }

/** A string as it is; anything else written out. */
internal fun RecipeJson.asSource(): String = stringValue ?: text

internal fun RecipeJson.source(key: String): String = get(key)?.asSource().orEmpty()

internal fun document(value: RecipeJson?): RecipeDocument = assertNotNull(RecipeDocument.decode(assertNotNull(value).asSource()))

internal fun written(document: RecipeDocument?): RecipeJson =
    document?.encoded()?.let { RecipeJson.parse(it, RecipeDocument.MAX_BYTES) } ?: RecipeJson.Null

/** Compared as canonical text; a missing expectation is null. */
internal fun assertSame(
    expected: RecipeJson?,
    actual: RecipeJson,
    message: String?,
) = assertEquals((expected ?: RecipeJson.Null).text, actual.text, message)
