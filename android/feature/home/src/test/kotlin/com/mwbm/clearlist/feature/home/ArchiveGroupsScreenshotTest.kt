package com.mwbm.clearlist.feature.home

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.StyleGallery
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.testing.screenshot.captureRoot
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone
import java.util.UUID

/**
 * The Archive with groups (docs/groups/DESIGN.md D16, §5.3) in each style, light and dark
 * (src/test/screenshots/archive/groups-<style>-<mode>.png): an archived group "Holiday" with the two lists that sit in it beneath its
 * line, and an archived list "Old tickets" under the heading of "Family", a group that isn't archived, beside the ordinary archived
 * lists. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class ArchiveGroupsScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)

    @Test
    fun groups() {
        val seed = ArchiveGroupSamples.seed()
        compose.showArchive(style, dark, HomeSamples.state(seed = seed, allLists = seed.lists), large = true)
        compose.captureRoot("src/test/screenshots/archive/groups-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/** The gallery's lists with an archived group and a live one. */
internal object ArchiveGroupSamples {
    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(900 + n))

    fun seed(): StyleGallery.Seed {
        val seed = ArchiveSamples.several()
        val at = HomeSamples.now
        val holiday =
            ClearList(
                id = id(1),
                name = "Holiday",
                emoji = "🏖️",
                accentColorHex = "#FF9500",
                layout = GroupLayout.GROUP,
                isArchived = true,
                archiveReason = "Seasonal",
                createdAt = HomeSamples.seededAt,
                updatedAt = at.minusSeconds(86_400),
            )
        val packing = member(2, "Packing", "🧳", ListType.PACKING, holiday.id)
        val tickets = member(3, "Tickets", "🎟️", ListType.GENERAL, holiday.id)
        val family =
            ClearList(
                id = id(4),
                name = "Family",
                emoji = "🏡",
                accentColorHex = "#34C759",
                layout = GroupLayout.GROUP,
                createdAt = HomeSamples.seededAt,
                updatedAt = at,
            )
        val oldTickets =
            member(5, "Old tickets", "🎫", ListType.GENERAL, family.id).copy(
                isArchived = true,
                archiveReason = "Completed",
                updatedAt =
                    at.minusSeconds(
                        2 * 86_400,
                    ),
            )
        val added = listOf(holiday, packing, tickets, family, oldTickets)
        return seed.copy(lists = seed.lists + added, items = seed.items + added.associate { it.id to emptyList() })
    }

    private fun member(
        n: Int,
        name: String,
        emoji: String,
        type: ListType,
        groupId: UUID,
    ) = ClearList(
        id = id(n),
        name = name,
        emoji = emoji,
        listType = type,
        accentColorHex = "#007AFF",
        groupId = groupId,
        createdAt = HomeSamples.seededAt,
        updatedAt = HomeSamples.now.minusSeconds(86_400),
    )
}
