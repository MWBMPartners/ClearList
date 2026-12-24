package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/ListTidyVectors.json through [ListTidy], the rules both phones share (D49). */
class ListTidyVectorsTest {
    @Test
    fun `every shared vector holds`() {
        var checked = 0
        val failures = mutableListOf<String>()

        fun check(
            name: String,
            got: Any?,
            want: Any?,
        ) {
            checked++
            if (got != want) failures += "$name:\n  got  $got\n  want $want"
        }
        for (case in VectorCases.read(FILE, "filters")) {
            check(
                "filters: ${case.text("name")}",
                ListTidy.filters(case.objects("lists").map(::entry)).map { it.raw },
                case.strings("expected"),
            )
        }
        for (case in VectorCases.read(FILE, "quiet")) {
            val quiet =
                ListTidy.quiet(
                    case.objects("lists"),
                    Instant.ofEpochSecond(case.seconds("now")),
                    lastUsed = { Instant.ofEpochSecond(it.seconds("lastUsed")) },
                    stays = { it.flag("pinned") || it.flag("permanent") || it.flag("dayAhead") },
                )
            check("quiet: ${case.text("name")}", quiet.map { it.text("id") }, case.strings("expected"))
        }
        for (case in VectorCases.read(FILE, "suggestions")) {
            val made =
                ListTidy.suggestion(
                    case.objects("lists").map(::entry),
                    case.objects("folders").map { ListTidy.Folder(it.text("id")!!, it.text("name")!!, it.flag("shared")) },
                    case.strings("dismissed").toSet(),
                )
            val expected =
                case.obj("expected")?.let {
                    ListTidy.Suggestion(it.text("into"), it.text("new").orEmpty(), it.strings("lists"), it.strings("keys"))
                }
            // A folder there is goes by its id in the vectors, not its name.
            check("suggestion: ${case.text("name")}", made?.let { if (it.folder != null) it.copy(name = "") else it }, expected)
        }
        assertEquals("", failures.joinToString("\n"))
        assertTrue(checked >= 33, "only $checked checks")
    }

    private fun JsonObject.flag(key: String): Boolean = getValue(key).jsonPrimitive.boolean

    private fun JsonObject.seconds(key: String): Long = getValue(key).jsonPrimitive.long

    private fun entry(list: JsonObject) =
        ListTidy.Entry(
            list.text("id")!!,
            list.text("name")!!,
            ListFilter.entries.first { it.raw == list.text("kind") },
            list.flag("shared"),
            list.flag("pinned"),
        )

    private companion object {
        const val FILE = "ListTidyVectors.json"
    }
}
