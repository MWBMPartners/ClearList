package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ProjectLayout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The `project_*` columns (API_CONTRACT §14.1; iOS `ProjectWireTests`). */
class ProjectColumnsTest {
    private val projectColumns = listOf("project_type", "project_budget_minor", "project_budget_currency")
    private val project = ClearList(name = "Party", layout = ProjectLayout.PROJECT, projectType = "dinner_party")

    private fun JsonObject.hasNone() = projectColumns.none { it in this }

    private fun remote(extra: String): RemoteList =
        SyncJson.decodeFromString(
            RemoteList.serializer(),
            """{"id":"0f000000-0000-0000-0000-000000000001","user_id":"u","name":"Party","emoji":"🍽️","list_type":"general",""" +
                """"accent_color_hex":"#5856D6","updated_at":"2026-12-22T10:00:00+00:00"$extra}""",
        )

    @Test
    fun `a list that is no project sends nothing new`() {
        val list = ClearList(name = "Groceries")
        for (soleWriter in listOf(false, true)) assertTrue(SupabaseRows.list(list, "u", soleWriter = soleWriter).hasNone())
        assertNull(SyncedListMetadata.from(list).project)
        assertTrue(SyncedListMetadata.from(list).changes(null).hasNone())
    }

    @Test
    fun `a project sends its type and budget pair`() {
        var row = SupabaseRows.list(project, "u")
        assertEquals(JsonPrimitive("dinner_party"), row["project_type"])
        assertFalse("project_budget_minor" in row)
        row = SupabaseRows.list(project, "u", soleWriter = true)
        assertEquals(JsonNull, row["project_budget_minor"])
        assertEquals(JsonNull, row["project_budget_currency"])
        row = SupabaseRows.list(project, "u", soleWriter = true, backup = true)
        assertFalse("project_budget_minor" in row, "a backup never nulls them")

        val before = SyncedListMetadata.from(project)
        val budgeted = project.copy(projectBudgetMinor = 5_000, projectBudgetCurrency = "GBP")
        val added = SyncedListMetadata.from(budgeted).changes(before)
        assertEquals(setOf("project_budget_minor", "project_budget_currency"), added.keys)
        assertEquals(JsonPrimitive(5_000L), added["project_budget_minor"])
        val cleared = SyncedListMetadata.from(project).changes(SyncedListMetadata.from(budgeted))
        assertEquals(JsonNull, cleared["project_budget_minor"])
        assertEquals(JsonNull, cleared["project_budget_currency"])

        // A project an older app turned into a plain list still sends what it is.
        assertEquals(JsonPrimitive("dinner_party"), SupabaseRows.list(project.copy(layout = null), "u")["project_type"])
    }

    @Test
    fun `half a budget, or one out of range, is not sent`() {
        for ((minor, currency) in listOf(5L to null, null to "GBP", 0L to "GBP", 5L to "gbp", 1_000_000_001L to "GBP")) {
            val row = SupabaseRows.list(project.copy(projectBudgetMinor = minor, projectBudgetCurrency = currency), "u")
            assertFalse("project_budget_minor" in row || "project_budget_currency" in row, "$minor $currency")
        }
    }

    @Test
    fun `a server that says nothing never clears the project`() {
        val silent = remote(""","layout":"project"""")
        assertFalse(silent.sendsProjectColumns)
        assertNull(SyncedListMetadata.from(silent).project)
        val migrated =
            remote(""","layout":"project","project_type":null,"project_budget_minor":null,"project_budget_currency":null""")
        assertTrue(migrated.sendsProjectColumns)
        assertEquals(SyncedProject(), SyncedListMetadata.from(migrated).project)

        val local = project.copy(projectBudgetMinor = 900, projectBudgetCurrency = "GBP")
        val fields = SyncedListMetadata.from(local)
        for (baseline in listOf(fields, null)) {
            val merged = SyncedListMetadata.from(silent).merging(fields, baseline)
            assertEquals(fields.project, merged.project)
            assertEquals(local.projectBudgetMinor, merged.applyTo(local).projectBudgetMinor)
        }
    }

    @Test
    fun `the type and the budget pair merge apart`() {
        val list = project.copy(projectBudgetMinor = 900, projectBudgetCurrency = "GBP")
        val baseline = SyncedListMetadata.from(list)
        val mine = SyncedListMetadata.from(list.copy(projectBudgetMinor = 1_200, projectBudgetCurrency = "EUR"))
        val theirs =
            remote(""","layout":"project","project_type":"meal_plan","project_budget_minor":900,"project_budget_currency":"GBP"""")
        val merged = SyncedListMetadata.from(theirs).merging(mine, baseline)
        assertEquals(SyncedProject("meal_plan", 1_200, "EUR"), merged.project)
    }

    @Test
    fun `a journal written before projects still decodes and then sends the project`() {
        val old =
            SyncJson.decodeFromString(SyncedListMetadata.serializer(), """{"name":"Party","emoji":"🍽️","accentColorHex":"#5856D6"}""")
        assertNull(old.project)
        assertEquals(JsonPrimitive("dinner_party"), SyncedListMetadata.from(project).changes(old)["project_type"])
    }
}
