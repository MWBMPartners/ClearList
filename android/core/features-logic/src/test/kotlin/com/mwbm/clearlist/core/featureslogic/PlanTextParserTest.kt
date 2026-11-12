package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import java.util.Locale
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Ports of iOS PlanTextParserTests (ClearlistTests/PlanTextParserTests.swift), under the same names, against the same
 * table (docs/plans/designs/M5-trips.md §6.6), pinned for en_GB and en_US. They run on ART through `:compat:device` too,
 * where digits and case folding are ICU's.
 */
class PlanTextParserTest {
    private val locales = listOf("en-GB", "en-US").map(Locale::forLanguageTag)

    /** iOS `theAddBarTableParsesTheSameInEnglishLocales`. */
    @Test
    fun `the add bar table parses the same in english locales`() {
        val rows = TripVectorFile.rows("parser")
        assertEquals(true, rows.size >= 37)
        for (locale in locales) {
            for (row in rows) {
                val input = row.string("input")
                val draft = row.getValue("draft")
                val expected =
                    if (draft is JsonNull) {
                        null
                    } else {
                        draft.jsonObject.let {
                            PlanDraft(it.string("name"), it.intOrNull("start"), it.intOrNull("duration"), it.stringOrNull("place"))
                        }
                    }
                assertEquals(expected, PlanTextParser.parse(input, locale), "${locale.toLanguageTag()}: $input")
            }
        }
    }

    /** iOS `digitsOfAnyScriptAreReadAsDigits`. */
    @Test
    fun `digits of any script are read as digits`() {
        assertEquals(630, PlanTextParser.parse("١٠:٣٠ المتحف", Locale.forLanguageTag("ar"))?.startMinute)
        assertEquals(null, PlanTextParser.parse("１０：３０ x", Locale.forLanguageTag("en-GB"))?.startMinute)
        assertEquals(630, PlanTextParser.parse("１０.３０ Tokyo", Locale.forLanguageTag("ja-JP"))?.startMinute)
    }

    /** iOS `caseDoesNotMatter`. */
    @Test
    fun `case does not matter`() {
        assertEquals(1140, PlanTextParser.parse("7PM Dinner", Locale.forLanguageTag("en-US"))?.startMinute)
        assertEquals(600, PlanTextParser.parse("10 UHR Frühstück", Locale.forLanguageTag("de-DE"))?.startMinute)
        assertEquals(630, PlanTextParser.parse("10H30 Orsay", Locale.forLanguageTag("fr-FR"))?.startMinute)
    }

    /** iOS `aiInterpretationIsOff`. */
    @Test
    fun `ai interpretation is off`() {
        assertEquals(false, PlanParsing.AI_ENABLED)
        val interpreter = OnDevicePlanInterpreter(Locale.forLanguageTag("en-GB"))
        var draft: Result<PlanDraft?>? = null
        // The on-device interpreter never suspends, so the coroutine has finished when startCoroutine returns.
        suspend { interpreter.interpret("10:30 British Museum @ Great Russell St", PlanContext("2026-06-02", "Europe/London")) }
            .startCoroutine(Continuation(EmptyCoroutineContext) { draft = it })
        assertEquals(PlanDraft("British Museum", 630, null, "Great Russell St"), draft?.getOrNull())
    }
}
