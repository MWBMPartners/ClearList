package com.mwbm.clearlist.feature.sharing

import com.mwbm.clearlist.core.data.ActivityEntry

/**
 * The activity feed as the iOS references show it (tools/ios_gallery_members.patch's `MembersGallery.activity`): one
 * entry of each kind on the LOML list, newest first, 2 minutes to a week old at the samples' time.
 */
internal object ActivityFeedSamples {
    private fun ago(minutes: Long) = ShareListSamples.now.minusSeconds(minutes * 60)

    val feed: List<ActivityEntry> =
        listOf(
            ActivityEntry("Aleesha", ActivityEntry.Kind.AddedItem("🍷", "Wine tasting"), ago(2)),
            ActivityEntry("Sam", ActivityEntry.Kind.CheckedItem("🎭", "The play that goes wrong"), ago(15)),
            ActivityEntry("Aleesha", ActivityEntry.Kind.ClaimedItem("🧺", "Picnic in the park"), ago(40)),
            ActivityEntry("Sam", ActivityEntry.Kind.AssignedItem("🍿", "Cinema night", "Aleesha"), ago(65)),
            ActivityEntry("Jo", ActivityEntry.Kind.UncheckedItem("🚢", "Titanique"), ago(180)),
            ActivityEntry("Jo", ActivityEntry.Kind.DeletedItem("🏝️", "Thailand"), ago(300)),
            ActivityEntry("Sam", ActivityEntry.Kind.UnassignedItem("🍽️", "South African restaurant"), ago(1_500)),
            ActivityEntry("Jo", ActivityEntry.Kind.Joined, ago(2_900)),
            ActivityEntry("Kim", ActivityEntry.Kind.Left, ago(10_100)),
        )
}
