package com.mwbm.clearlist.feature.sharing

import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.network.GroupAdminText
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.MembershipError
import com.mwbm.clearlist.core.network.MembershipText
import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.testing.iossources.AndroidStrings
import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The membership words and identifiers against the Swift they come from (ServicesMembership.swift, ViewsShareListSheet.swift,
 * UtilitiesTripAIText.swift, ViewsComponentsCollaborationUI.swift, ViewsDeleteAccountView.swift), so a change on iOS fails here
 * until Android follows: the Leave, Transfer and Delete confirmations, the refusals, the feed, the badges, the account-deletion
 * note, and the testTags, which are iOS's accessibility identifiers.
 */
class MembershipSourcesTest {
    private val membership: String by lazy { IosSources.swift("ServicesMembership.swift") }
    private val sheet: String by lazy { IosSources.swift("ViewsShareListSheet.swift") }
    private val aiText: String by lazy { IosSources.swift("UtilitiesTripAIText.swift") }
    private val feed: String by lazy { IosSources.swift("ViewsComponentsCollaborationUI.swift") }
    private val deleteAccount: String by lazy { IosSources.swift("ViewsDeleteAccountView.swift") }
    private val strings: Map<String, String> by lazy { AndroidStrings.read() }
    private val settingsStrings: Map<String, String> by lazy { AndroidStrings.read("../settings/src/main/res/values/strings.xml") }
    private val code: String by lazy { File("src/main/kotlin/com/mwbm/clearlist/feature/sharing/ShareListSheet.kt").readText() }

    /** A Swift string literal, interpolations (`\(name)`) kept as written. */
    private val literal = Regex(""""((?:[^"\\]|\\\([^)]*\)|\\.)*)"""")

    /** The Swift text of `static func <name>(` or `static let <name>` up to the next 4-space-indented declaration. */
    private fun declaration(
        source: String,
        name: String,
    ): String {
        val start = Regex("""static (?:func|let) $name\b""").find(source)?.range?.first ?: error("no static $name")
        val next = Regex("\n    (static|// MARK|/// )").find(source, start + 10)?.range?.first ?: source.length
        return source.substring(start, next)
    }

    /** The string literals of a declaration, with `\(isTrip ? "trip" : "list")` read as `\(noun)`. */
    private fun literals(
        source: String,
        name: String,
    ): List<String> =
        literal
            .findAll(
                declaration(source, name)
                    .replace("""let noun = isTrip ? "trip" : "list"""", "")
                    .replace("""\(isTrip ? "trip" : "list")""", "\\(noun)"),
            ).map { it.groupValues[1] }
            .toList()

    private fun fill(
        text: String,
        vararg values: Pair<String, String>,
    ): String = values.fold(text) { acc, (key, value) -> acc.replace("\\($key)", value) }

    private fun noun(trip: Boolean) = if (trip) "trip" else "list"

    private fun one(
        source: String,
        name: String,
    ): String = literals(source, name).also { assertEquals("$name should hold one literal: $it", 1, it.size) }.single()

    // The words

    @Test
    fun `the constant words are the ones iOS shows`() {
        assertEquals(one(membership, "transferOwnership"), MembershipText.TRANSFER_BUTTON)
        assertEquals(one(membership, "transferMenu"), MembershipText.TRANSFER_OWNERSHIP)
        assertEquals(one(membership, "couldntTransfer"), MembershipText.TRANSFER_ERROR)
        assertEquals(one(membership, "ownerBadge"), MembershipText.OWNER)
        assertEquals(one(membership, "ownerBadge"), strings["share_role_owner"])
        assertEquals(one(membership, "adminBadge"), strings["ai_admin_badge"])
        assertEquals(one(membership, "adminBadge"), TripAiText.ADMIN)
        assertEquals(one(membership, "ownerAdminBadge"), strings["ai_admin_owner_badge"])
        assertEquals(one(membership, "ownerAdminBadge"), TripAiText.OWNER_ADMIN)
        assertEquals(one(aiText, "ownerAdmin"), TripAiText.OWNER_ADMIN)
    }

    @Test
    fun `the Transfer confirmation is iOS's`() {
        assertEquals(one(membership, "transferTitle").let { fill(it, "name" to "Ada") }, MembershipText.transferTitle("Ada"))
        val (trip, list) = literals(membership, "transferMessage")
        val args = arrayOf("name" to "Ada", "list" to "Italy")
        assertEquals(fill(trip, *args), MembershipText.transferMessage("Ada", "Italy", trip = true))
        assertEquals(fill(list, *args), MembershipText.transferMessage("Ada", "Italy", trip = false))
        assertTrue("iOS says Transfer Ownership… in its menu and the sheet's fallback name is Member", "?? \"Member\"" in sheet)
        assertEquals("Member", strings["share_member"])
    }

    @Test
    fun `the Leave confirmations are iOS's`() {
        assertEquals(listOf("Leave Trip", "Leave List"), literals(membership, "leaveButton"))
        assertEquals("Leave Trip", MembershipText.leaveButton(true))
        assertEquals("Leave List", MembershipText.leaveButton(false))
        assertEquals("Leave Trip", strings["share_leave_trip"])
        assertEquals("Leave List", strings["share_leave"])
        assertEquals(fill(one(membership, "leaveTitle"), "list" to "Italy"), MembershipText.ownerLeaveTitle("Italy"))
        assertEquals(one(membership, "leaveTitle").replace("\\(list)", "%1\$s"), strings["share_leave_title"])
        assertEquals(listOf("Couldn't Leave Trip", "Couldn't Leave List"), literals(membership, "couldntLeave"))
        assertEquals("Couldn't Leave Trip", strings["share_error_leave_trip"])
        assertEquals("Couldn't Leave List", strings["share_error_leave"])
        // A member's message.
        val (memberTrip, memberList) = literals(membership, "memberLeaveMessage")
        assertEquals(memberTrip, strings["share_leave_message_trip"])
        assertEquals(memberList, strings["share_leave_message"])
        // The owner's names who takes over.
        val owner = one(membership, "ownerLeaveMessage")
        for (trip in listOf(true, false)) {
            assertEquals(fill(owner, "successor" to "Ada", "noun" to noun(trip)), MembershipText.ownerLeaveMessage("Ada", trip))
        }
        assertTrue("""?? "Someone"""" in sheet)
        assertEquals("Someone", MembershipText.SOMEONE)
    }

    @Test
    fun `the Delete confirmation of the last person is iOS's`() {
        assertEquals(fill(one(membership, "deleteTitle"), "list" to "Italy"), MembershipText.deleteTitle("Italy"))
        for (trip in listOf(true, false)) {
            assertEquals(fill(one(membership, "deleteMessage"), "noun" to noun(trip)), MembershipText.deleteMessage(trip))
        }
        assertEquals(listOf("Delete Trip", "Delete List"), literals(membership, "deleteButton"))
        assertEquals("Delete Trip", MembershipText.deleteButton(true))
        assertEquals("Delete List", MembershipText.deleteButton(false))
        assertEquals(listOf("Couldn't Delete Trip", "Couldn't Delete List"), literals(membership, "couldntDelete"))
        assertEquals("Couldn't Delete Trip", MembershipText.deleteError(true))
        assertEquals("Couldn't Delete List", MembershipText.deleteError(false))
        // The sheet's Cancel, and the delete path the confirmation takes.
        assertTrue("""Button("Cancel", role: .cancel) {}""" in sheet)
        assertTrue("try await engine.deleteList(list)" in sheet)
    }

    @Test
    fun `the refusals read as iOS's do`() {
        val body = membership.substringAfter("static func message(for refusal:").substringBefore("\n    }\n")

        fun swift(case: String) =
            Regex("""case \.$case(?![A-Za-z])[^:\n]*: return (.*)""").find(body)?.groupValues?.get(1) ?: error("no case $case")

        fun refusal(
            reason: MembershipError.Reason,
            name: String? = null,
            trip: Boolean = false,
        ) = MembershipError(reason, 400, null, null).text(name, trip)

        assertEquals("\"${refusal(MembershipError.Reason.NOT_ADMIN)}\"", swift("notAdmin"))
        assertEquals("\"${refusal(MembershipError.Reason.OWNER_ONLY)}\"", swift("ownerOnly"))
        assertEquals("\"${refusal(MembershipError.Reason.INVALID_REQUEST)}\"", swift("invalidRequest"))
        assertEquals("\"${refusal(MembershipError.Reason.SELF)}\"", swift("invalidRequest"))
        assertEquals("\"${refusal(MembershipError.Reason.OWNER)}\"", swift("owner"))
        for (trip in listOf(true, false)) {
            val noun = noun(trip)
            assertEquals(
                "name.map { \"\\($0) isn't on this \\(noun) any more.\" } ?? \"They aren't on this \\(noun) any more.\"",
                swift("notMember"),
            )
            assertEquals("Ada isn't on this $noun any more.", refusal(MembershipError.Reason.NOT_MEMBER, "Ada", trip))
            assertEquals("They aren't on this $noun any more.", refusal(MembershipError.Reason.NOT_MEMBER, null, trip))
            assertEquals(fill(swift("soleMember").trim('"'), "noun" to noun), refusal(MembershipError.Reason.SOLE_MEMBER, null, trip))
        }
        // No words for these on either platform.
        assertTrue(swift("forbidden").endsWith("nil"))
        for (reason in listOf(
            MembershipError.Reason.FORBIDDEN,
            MembershipError.Reason.DELETED,
            MembershipError.Reason.ACCOUNT_UNAVAILABLE,
        )) {
            assertEquals(null, refusal(reason))
        }
        assertTrue("let noun = isTrip ? \"trip\" : \"list\"" in body)
    }

    @Test
    fun `the feed says what iOS says`() {
        val made = one(aiText, "madeOwnerPhrase")
        assertEquals(fill(made, "member" to "Ada"), MembershipText.madeOwnerPhrase("Ada"))
        assertEquals(fill(one(membership, "ownerChangedPhrase"), "member" to "Ada"), MembershipText.madeOwnerPhrase("Ada"))
        assertEquals(one(aiText, "becameOwnerPhrase"), MembershipText.BECAME_OWNER_PHRASE)
        assertEquals(one(membership, "becameOwnerPhrase"), MembershipText.BECAME_OWNER_PHRASE)
        assertTrue("case .ownerChanged(let target):           return TripAIText.madeOwnerPhrase(target)" in feed)
        assertTrue("case .becameOwner:                        return TripAIText.becameOwnerPhrase" in feed)
        // The target's default is the same, and the entries read through the feed's own code.
        assertTrue(
            """case "owner_changed": kind = .ownerChanged(target: row.targetName ?? "someone")""" in
                IosSources.swift("ServicesSharedListSyncEngine.swift"),
        )

        fun row(
            action: String,
            target: String?,
        ) = ListActivityRow("a", "00000000-0000-0000-0000-000000000001", "Sam", action, null, null, "2026-12-17T10:00:00Z", target)
        assertEquals("made someone the owner", ActivityEntry.from(row("owner_changed", null))?.description)
        assertEquals("made Ada the owner", ActivityEntry.from(row("owner_changed", "Ada"))?.description)
        assertEquals("is now the owner", ActivityEntry.from(row("became_owner", null))?.description)
    }

    @Test
    fun `the account deletion note is iOS's`() {
        val note = one(membership, "deleteAccountNote")
        assertTrue(note in deleteAccount)
        val body = settingsStrings.getValue("delete_account_body_google")
        assertTrue("Android's account deletion text has iOS's note: $body", note in body)
        // The sentences around it, up to the last one (iOS's mentions iCloud, which Android has not).
        val sentences = deleteAccount.substringAfter("and lists only you use. ").substringBefore(" Personal lists")
        assertTrue(sentences in body)
        assertTrue(deleteAccount.contains("Personal lists, receipts, and history stored on this device and in iCloud will remain."))
        assertTrue(body.endsWith("Personal lists, receipts, and history stored on this device will remain."))
    }

    // The member row's menu

    @Test
    fun `the menu titles are iOS's`() {
        val titles = declaration(membership, "title")
        assertTrue("""isTrip ? "Can add & edit plans" : "Can add & check items"""" in titles)
        assertTrue("""return "View only"""" in titles)
        assertTrue("""isTrip ? "Remove from Trip" : "Remove from List"""" in titles)
        assertEquals("Can add & edit plans", strings["share_invite_role_editor_trip"])
        assertEquals("Can add & check items", strings["share_invite_role_editor"])
        assertEquals("View only", strings["share_invite_role_viewer"])
        assertEquals("Remove from Trip", strings["share_remove_from_trip"])
        assertEquals("Remove from List", strings["share_remove_from_list"])
        assertTrue("case .transfer: return MembershipText.transferMenu" in titles)
        assertTrue("case .makeAdmin: return isTrip ? TripAIText.makeTripAdmin : GroupText.makeAdmin" in titles)
        assertEquals(GroupAdminText.MAKE_ADMIN, strings["share_make_admin"])
        assertEquals(TripAiText.MAKE_TRIP_ADMIN, strings["ai_admin_make"])
        assertEquals(TripAiText.REMOVE_ADMIN, strings["ai_admin_remove"])
        assertEquals(TripAiText.STEP_DOWN_AS_ADMIN, strings["ai_admin_step_down"])
    }

    // The identifiers

    @Test
    fun `the testTags are iOS's accessibility identifiers`() {
        val menu = membership.substringAfter("static func identifier(").substringBefore("\n    }\n")
        val menuIds = Regex("""return "([^"]+)"""").findAll(menu).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf(
                "member-role-editor",
                "member-role-viewer",
                "trip-admin-make",
                "trip-admin-remove",
                "trip-admin-stepDown",
                "member-transfer-ownership",
                "member-remove",
            ),
            menuIds,
        )
        val sheetIds =
            listOf(
                "transfer-ownership-confirm",
                "share-leave",
                "share-leave-confirm",
                "share-leave-delete-confirm",
                "share-stop-sharing",
            )
        for (id in sheetIds) assertTrue("iOS's sheet names $id", ".accessibilityIdentifier(\"$id\")" in sheet)
        for (id in menuIds + sheetIds) assertTrue("$id is a testTag", "\"$id\"" in code)
        // Every membership tag Android's sheet sets is one iOS has (the admin confirmation has none on iOS and is not a membership tag).
        val tags = Regex("""(?:tag = |testTag\()"([^"]+)"""").findAll(code).map { it.groupValues[1] }.toSet()
        for (tag in tags.filter { it.startsWith("member-") || it.startsWith("share-leave") || it.startsWith("transfer-") }) {
            assertTrue("iOS has no identifier $tag", tag in menuIds || tag in sheetIds)
        }
        assertFalse("the old disabled-leave note is gone", "share-leave-unavailable" in sheet || "share-leave-unavailable" in code)
    }
}
