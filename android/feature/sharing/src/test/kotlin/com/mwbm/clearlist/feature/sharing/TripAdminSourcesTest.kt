package com.mwbm.clearlist.feature.sharing

import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The trip-admin rows' and AI planning privacy's words and identifiers against the Swift they come from (AI trips A3:
 * ViewsShareListSheet.swift, UtilitiesTripAIText.swift), so a change on iOS fails here until Android follows.
 */
class TripAdminSourcesTest {
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }
    private val words: String by lazy { IosSources.swift("UtilitiesTripAIText.swift") }
    private val sheet: String by lazy { IosSources.swift("ViewsShareListSheet.swift") }
    private val membership: String by lazy { IosSources.swift("ServicesMembership.swift") }
    private val code: String by lazy { File("src/main/kotlin/com/mwbm/clearlist/feature/sharing/ShareListSheet.kt").readText() }

    private val table =
        listOf(
            Triple("ai_admin_owner_badge", "ownerAdmin", TripAiText.OWNER_ADMIN),
            Triple("ai_admin_badge", "admin", TripAiText.ADMIN),
            Triple("ai_admin_make", "makeTripAdmin", TripAiText.MAKE_TRIP_ADMIN),
            Triple("ai_admin_remove", "removeAdmin", TripAiText.REMOVE_ADMIN),
            Triple("ai_admin_step_down", "stepDownAsAdmin", TripAiText.STEP_DOWN_AS_ADMIN),
            Triple("ai_admin_powers", "adminPowers", TripAiText.ADMIN_POWERS),
            Triple("ai_admin_viewer_note", "viewerBecomesEditor", TripAiText.VIEWER_BECOMES_EDITOR),
            Triple("ai_admin_privacy", "planningPrivacy", TripAiText.PLANNING_PRIVACY),
            Triple("ai_admin_privacy_detail", "planningPrivacyDetail", TripAiText.PLANNING_PRIVACY_DETAIL),
            Triple("ai_admin_revoke_title", "revokeTitle", TripAiText.REVOKE_TITLE),
            Triple("ai_admin_revoke", "revoke", TripAiText.REVOKE),
            Triple("ai_admin_revoke_note", "revokeNote", TripAiText.REVOKE_NOTE),
            Triple("ai_admin_error_change", "couldntChangeAdmin", TripAiText.COULDNT_CHANGE_ADMIN),
            Triple("ai_admin_error_revoke", "couldntRevoke", TripAiText.COULDNT_REVOKE),
            Triple("ai_admin_remove_note", "removeAdminNote", TripAiText.REMOVE_ADMIN_NOTE),
            Triple("ai_admin_step_down_title", "stepDownTitle", TripAiText.STEP_DOWN_TITLE),
            Triple("ai_admin_step_down_note", "stepDownNote", TripAiText.STEP_DOWN_NOTE),
        )

    @Test
    fun `every word of the admin rows is the one iOS shows`() {
        for ((name, swift, constant) in table) {
            val literal = Regex("""static let $swift = "((?:[^"\\])*)"""").find(words)?.groupValues?.get(1)
            assertEquals("TripAIText.$swift in the Swift", constant, literal)
            assertEquals(name, constant, strings[name])
        }
        assertEquals(table.map { it.first }.toSet(), strings.keys.filter { it.startsWith("ai_admin_") }.toSet())
    }

    @Test
    fun `every identifier of the admin rows is a test tag here`() {
        for (id in listOf("trip-admin-badge", "trip-ai-privacy", "trip-ai-revoke")) {
            assertTrue("iOS names $id", "\"$id\"" in sheet)
            assertTrue("$id is a testTag", "\"$id\"" in code)
        }
        // The menu buttons' identifiers are `MembershipRules.identifier(action)` (ServicesMembership.swift), which the sheet applies.
        assertTrue("MembershipRules.identifier(action)" in sheet)
        val identifiers = membership.substringAfter("static func identifier(_ action: Action) -> String {")
        val actions = mapOf("makeAdmin" to "trip-admin-make", "removeAdmin" to "trip-admin-remove", "stepDown" to "trip-admin-stepDown")
        for ((case, id) in actions) {
            assertTrue("iOS names $id for $case", "case .$case: return \"$id\"" in identifiers)
            assertTrue("$id is a testTag", "\"$id\"" in code)
        }
    }

    @Test
    fun `the members are read again after an admin change`() {
        assertTrue("try? await engine.refreshMembers(listID: list.id)" in sheet)
        val model = File("src/main/kotlin/com/mwbm/clearlist/feature/sharing/ShareListViewModel.kt").readText()
        assertTrue("engine.refreshMembers(list.id)" in model.substringAfter("public fun setAdmin"))
    }
}
