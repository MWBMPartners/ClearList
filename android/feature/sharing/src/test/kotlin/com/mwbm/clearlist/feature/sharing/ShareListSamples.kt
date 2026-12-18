package com.mwbm.clearlist.feature.sharing

import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembersStateMember
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.TripAiConsent
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiState
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The share sheet's states as the iOS references show them (tools/ios_gallery_sharing.patch's `ShareGallery`): the
 * gallery's "Things to do with the LOML" (8 items, #FF2D55), owned by Sam with Alex (editor, online) and Jo (viewer),
 * an editor link made here and a view-only one made elsewhere, both expiring in seven days less ten seconds, and three
 * lines of activity 2 minutes, an hour and a day old.
 */
internal object ShareListSamples {
    val now: Instant = Instant.parse("2026-10-28T09:41:00Z")
    val zone: ZoneId = ZoneId.of("Europe/London")

    const val OWNER = "00000000-0000-4000-8000-0000000000aa"
    const val ALEX = "00000000-0000-4000-8000-0000000000bb"
    const val JO = "00000000-0000-4000-8000-0000000000cc"

    val loml: ClearList =
        ClearList(
            id = UUID.fromString("00000000-0000-4000-8000-000000000001"),
            name = "Things to do with the LOML",
            emoji = "❤️",
            listType = ListType.TODO,
            accentColorHex = "#FF2D55",
        )
    val owned: ClearList = loml.copy(isSharedRemotely = true, sharedAccountScope = OWNER, shareRole = ShareRole.OWNER, shareOwnerId = OWNER)
    val joined: ClearList =
        loml.copy(
            isSharedRemotely = true,
            sharedAccountScope = ALEX,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = OWNER,
        )

    val members: List<ListShareMember> =
        listOf(
            ListShareMember("m-a", "gallery", OWNER, "owner", "Sam"),
            ListShareMember("m-b", "gallery", ALEX, "editor", "Alex"),
            ListShareMember("m-c", "gallery", JO, "viewer", "Jo"),
        )

    private val expiry = now.plusSeconds(7 * 86_400L - 10)
    val invites: List<InviteRow> =
        listOf(
            InviteRow(
                ShareInvite("gallery-a", "gallery", "editor", expiry.toString()),
                "https://clearl1st.mwbm.io/join?token=0123456789abcdef0123456789abcdef",
                expiry,
            ),
            InviteRow(ShareInvite("gallery-b", "gallery", "viewer", expiry.toString()), null, expiry),
        )

    val activity: List<ActivityEntry> =
        listOf(
            ActivityEntry("Alex", ActivityEntry.Kind.AddedItem("🥛", "Milk"), now.minusSeconds(120)),
            ActivityEntry("Jo", ActivityEntry.Kind.CheckedItem("🍞", "Bread"), now.minusSeconds(3_600)),
            ActivityEntry("Alex", ActivityEntry.Kind.Joined, now.minusSeconds(86_400)),
        )

    fun signedOut(): ShareListState = ShareListState.LOADING.copy(loaded = true, list = loml, itemCount = 8)

    fun notShared(): ShareListState = signedOut().copy(isSignedIn = true, myUserId = OWNER)

    fun owner(): ShareListState =
        notShared().copy(list = owned, invites = invites, members = members, onlineUserIds = setOf(ALEX), recentActivity = activity)

    fun member(): ShareListState = owner().copy(list = joined, myUserId = ALEX, invites = emptyList())

    /** A trip's root, as its Share opens the sheet: 12 plans across its stops. */
    val lisbon: ClearList =
        loml.copy(id = UUID.fromString("00000000-0000-4000-8000-000000000002"), name = "Lisbon", layout = TripLayout.ITINERARY)

    fun tripNotShared(): ShareListState = notShared().copy(list = lisbon, itemCount = 12)

    fun tripOwner(): ShareListState =
        owner().copy(
            list = lisbon.copy(isSharedRemotely = true, sharedAccountScope = OWNER, shareRole = ShareRole.OWNER, shareOwnerId = OWNER),
        )

    fun tripMember(): ShareListState =
        member().copy(
            list = lisbon.copy(isSharedRemotely = true, sharedAccountScope = ALEX, shareRole = ShareRole.EDITOR, shareOwnerId = OWNER),
        )

    // Trip admins (AI trips A3): the trip's AI planning as its sheet reads it, over [members] (Sam owns it, Alex is an admin, Jo views).

    private fun id(raw: String): UUID = UUID.fromString(raw)

    fun aiState(
        admins: List<UUID> = listOf(id(ALEX)),
        always: Boolean = false,
        available: Boolean = true,
        canManage: Boolean = true,
        isOwner: Boolean = true,
    ): TripAiState =
        TripAiState(
            tripId = lisbon.id,
            mode = TripAiMode.SHARED,
            available = available,
            isOwner = isOwner,
            canManage = canManage,
            ownerId = id(OWNER),
            adminIds = admins,
            memberCount = 3,
            consent = TripAiConsent(always, if (always) now else null),
            serverTime = now,
        )

    /** The owner's People: Sam "Owner · Admin", Alex "Admin", Jo a viewer; "AI Planning Privacy" with Revoke while Sam always allows. */
    fun tripAdmins(): ShareListState = tripOwner().copy(ai = TripAiShareUi(true, aiState(always = true)), invites = emptyList())

    /** Alex's People: an admin who isn't the owner. */
    fun tripAdminView(): ShareListState =
        tripMember().copy(ai = TripAiShareUi(true, aiState(isOwner = false)), invites = emptyList(), recentActivity = emptyList())

    /** Jo's People: a viewer sees the badges and no actions. */
    fun tripViewerView(): ShareListState =
        tripMember().copy(
            myUserId = JO,
            ai = TripAiShareUi(true, aiState(canManage = false, isOwner = false)),
            invites = emptyList(),
            recentActivity = emptyList(),
        )

    // Membership authority (20261217120000): the same people, with the members state the server sent beside them.

    private fun membership(
        state: ShareListState,
        successor: String?,
        admins: Set<String>,
        manage: Boolean,
        owner: Boolean,
        trip: Boolean = state.isTrip,
    ): ShareListState {
        val me = state.myUserId
        return state.copy(
            membershipPresent = true,
            membership =
                MembersState(
                    listId = state.list!!.id,
                    ownerId = id(OWNER),
                    isTrip = trip,
                    myRole = state.members.firstOrNull { it.userId == me }?.role ?: "editor",
                    canManageMembers = manage,
                    canManageAdmins = owner && trip,
                    canTransfer = owner,
                    successorId = successor?.let(::id),
                    members =
                        state.members.map {
                            MembersStateMember(it.userId, it.role, it.displayName, "2026-01-01T00:00:00Z", it.userId in admins)
                        },
                ),
        )
    }

    /** Sam's People on a shared trip, with the RPCs: Alex an admin and the successor, "Transfer Ownership…" on every other row, Leave Trip. */
    fun tripOwnerMembership(): ShareListState = membership(tripAdmins(), ALEX, setOf(ALEX), manage = true, owner = true)

    /** Alex's People: a delegated admin, who changes and removes Jo but not Sam, and steps down on their own row. */
    fun tripAdminMembership(): ShareListState = membership(tripAdminView(), ALEX, setOf(ALEX), manage = true, owner = false)

    /** Sam's plain list with the RPCs and a successor: Transfer Ownership… and Leave List beside Stop Sharing. */
    fun listOwnerMembership(): ShareListState =
        membership(owner().copy(recentActivity = emptyList()), ALEX, emptySet(), manage = true, owner = true)

    /** Sam alone on his list: nobody could take over, so Leave deletes it. */
    fun soleOwner(): ShareListState =
        membership(
            owner().copy(members = members.take(1), onlineUserIds = emptySet(), invites = emptyList(), recentActivity = emptyList()),
            successor = null,
            admins = emptySet(),
            manage = true,
            owner = true,
        )

    /** Jo, a viewer: Leave only. */
    fun viewerMembership(): ShareListState = membership(tripViewerView(), ALEX, setOf(ALEX), manage = false, owner = false)

    // List groups (docs/groups/DESIGN.md §5.3 5-6; GA-02).

    private val holiday: ClearList =
        loml.copy(
            id = UUID.fromString("00000000-0000-4000-8000-000000000003"),
            name = "Holiday",
            emoji = "🏖️",
            accentColorHex = "#FF9500",
            layout = com.mwbm.clearlist.core.model.GroupLayout.GROUP,
        )

    /** Sam's People on a shared group: the group's invite link (it names the group), its people, Leave. */
    fun groupOwner(): ShareListState {
        val group = holiday.copy(isSharedRemotely = true, sharedAccountScope = OWNER, shareRole = ShareRole.OWNER, shareOwnerId = OWNER)
        val state =
            membership(
                owner().copy(list = group, recentActivity = emptyList()),
                ALEX,
                emptySet(),
                manage = true,
                owner = true,
                trip = false,
            )
        return state.copy(membership = state.membership!!.copy(isGroup = true))
    }

    /** Sam's People on a list in the group: its own members, then "Through Holiday" with the group's, and the note to use the group. */
    fun inGroupOwner(): ShareListState {
        val inside = owned.copy(groupId = holiday.id)
        val base =
            membership(
                owner().copy(list = inside, recentActivity = emptyList(), invites = emptyList(), members = members.take(2)),
                ALEX,
                emptySet(),
                manage = true,
                owner = true,
                trip = false,
            )
        val through =
            listOf(
                MembersStateMember(ALEX, "editor", "Alex", "2026-01-01T00:00:00Z", false),
                MembersStateMember(JO, "viewer", "Jo", "2026-01-01T00:00:00Z", false),
            )
        return base.copy(
            groupName = "Holiday",
            groupId = holiday.id,
            membership =
                base.membership!!.copy(
                    canManageAdmins = false,
                    canTransfer = false,
                    groupId = holiday.id,
                    groupMembers = through,
                ),
        )
    }

    /** A list-only member of a list in a group: the group's people have no heading naming it. */
    fun inGroupListOnly(): ShareListState {
        val state = inGroupOwner()
        return state.copy(
            groupName = null,
            myUserId = ALEX,
            list = state.list!!.copy(shareRole = ShareRole.EDITOR, sharedAccountScope = ALEX),
            invites = emptyList(),
        )
    }
}
