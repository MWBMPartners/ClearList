package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.feature.analytics.ExportFiles
import com.mwbm.clearlist.feature.analytics.ExportedFile
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Calendar export, the app's side (holiday plan M9b T10, docs/plans/designs/M9b-bookings-ics-offline.md §2.5; iOS
 * `TripCalendarExport`, ServicesTripCalendarExport.swift): the trip's value snapshot for [TripCalendar.ics], and the `.ics` file
 * written through [ExportFiles] (`cacheDir/exports`, shared by `ExportFileProvider`; iOS writes `<tmp>/Calendar/<name>`). Nothing
 * to export writes no file. No network.
 */
internal object TripCalendarShare {
    /** `text/calendar`, whatever the platform's MIME table says (`ExportFileProvider` types `.ics` the same). */
    const val MIME_TYPE: String = "text/calendar"

    /** What an export came to. */
    sealed interface Outcome {
        /** Nothing would be exported: the "Nothing to Export" alert, and no file. */
        data object Nothing : Outcome

        data class File(
            val file: ExportedFile,
        ) : Outcome

        /** The file couldn't be written: the "Couldn't Export" alert. */
        data object Failed : Outcome
    }

    /**
     * The snapshot of the tree under [root]: every live node with its resolved zone, days and bounded place, and every live plan of
     * those nodes. Crossed-out and Ideas plans do reach it (the writer leaves them out), so the scope rules stay in one pure place,
     * [TripCalendar.ics]. Plans are read as the trip screens read them ([TripPlanEdits.plans]): each id once, so two copies of one
     * plan could never become two events with one UID (iOS 3462c187; Room's primary key makes a repeat impossible here, so this
     * is belt and braces).
     */
    fun snapshot(
        root: ClearList,
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        deviceZone: ZoneId,
        now: Instant,
    ): TripCalendar.Snapshot {
        val tree = TripTree.tree(root.id, lists)
        val nodes =
            tree.map { node ->
                val days = TripTree.days(node, lists, deviceZone)
                TripCalendar.Node(
                    id = node.id,
                    parent = if (node.id == root.id) null else node.parentListId,
                    name = node.name,
                    zoneId = TripTree.zone(node, lists, deviceZone).id,
                    firstDay = days.firstOrNull(),
                    lastDay = days.lastOrNull(),
                    place = with(ServerBounds) { place(node.place) },
                    order = node.sortOrderInParent ?: 0,
                )
            }
        val plans =
            tree.flatMap { node ->
                TripPlanEdits.plans(items[node.id].orEmpty()).map { item ->
                    TripCalendar.Plan(
                        id = item.id,
                        node = node.id,
                        name = item.name,
                        dayDate = item.dayDate,
                        startAt = item.startAt,
                        endAt = item.endAt,
                        durationMinutes = item.durationMinutes,
                        place = with(ServerBounds) { place(item.place) },
                        bookingRef = item.bookingRef,
                        costMinor = item.costMinor,
                        currency = item.currency,
                        notes = item.notes,
                        link = item.link,
                        crossedOut = item.isCrossedOut,
                        sortOrder = item.sortOrder,
                    )
                }
            }
        return TripCalendar.Snapshot(root.name, now, nodes, plans)
    }

    /** The file's name for [scope]: `"<name>.ics"` for the trip, `"<name> - Day <n>.ics"` for a day. */
    fun fileName(
        snapshot: TripCalendar.Snapshot,
        scope: TripCalendar.Scope,
    ): String =
        when (scope) {
            TripCalendar.Scope.Trip -> TripCalendar.fileName(snapshot.title, null)
            is TripCalendar.Scope.Day -> TripCalendar.fileName(snapshot.title, TripCalendar.dayNumber(scope.day, snapshot.nodes))
        }

    /** Builds, and writes, one export: UTF-8 with no byte-order mark, the text's bytes as they are (CRLF). `Nothing` writes no file. */
    suspend fun export(
        snapshot: TripCalendar.Snapshot,
        scope: TripCalendar.Scope,
        files: ExportFiles,
    ): Outcome {
        val ics = TripCalendar.ics(snapshot, scope) ?: return Outcome.Nothing
        return try {
            Outcome.File(files.write(fileName(snapshot, scope), ics.toByteArray(Charsets.UTF_8), MIME_TYPE))
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            Outcome.Failed
        }
    }
}
