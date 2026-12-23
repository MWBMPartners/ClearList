package com.mwbm.clearlist.feature.sharing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.abbreviatedRelativeText
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.rememberSheetClose
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.featureslogic.RelativeAge
import com.mwbm.clearlist.core.model.Collaborator
import java.time.Instant
import java.time.ZoneId

/**
 * The activity feed (iOS `ActivityFeedSheet`, ViewsComponentsCollaborationUI.swift:51-130), from a shared list's
 * More ▸ "Activity": at the medium and large detents with a grabber, "Activity" and Done; the list's entries newest
 * first, each with its author's avatar, their name and what they did in iOS's words ([ActivityEntry.description]),
 * and how long ago; or "No Activity Yet". [entries] are the engine's feed (the newest 50, added to as they happen),
 * so the sheet follows it while it shows.
 */
@Composable
public fun ActivityFeedSheet(
    entries: List<ActivityEntry>,
    onDismiss: () -> Unit,
): Unit = ActivityFeedSheet(entries, onDismiss, now = null)

/** The sheet for [entries]; [now] and [zone] say how long ago each was (a clock that ticks each minute, by default). */
@Composable
internal fun ActivityFeedSheet(
    entries: List<ActivityEntry>,
    onDismiss: () -> Unit,
    now: Instant?,
    zone: ZoneId = ZoneId.systemDefault(),
    initialDetent: SheetDetent = SheetDetent.Medium,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val sheet = rememberClearlistSheetState(DETENTS, initialDetent)
    val dismissed by rememberUpdatedState(onDismiss)
    var closed by remember { mutableStateOf(false) }
    val finish = {
        if (!closed) {
            closed = true
            dismissed()
        }
    }
    val time = now ?: tickingNow()
    // iOS sorts the feed newest first as it draws it (`sorted`).
    val sorted = remember(entries) { entries.sortedByDescending { it.timestamp } }
    // The feed is a styled list on the style's canvas; the empty state has nothing behind it but the sheet's glass.
    val background = if (sorted.isEmpty()) glassColor(sheet.currentDetent, tokens.darkMode) else colors.canvas

    LocalSheetWindow.current.Show(sheet, finish, showsGrabber = true, containerColor = background) {
        val bottomInset =
            LocalSheetsInPlace.current?.bottomInset ?: WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.activity_title),
                FEED_BAR_HEIGHT,
                FEED_BAR_CENTRE,
                trailing = {
                    SheetButton(
                        stringResource(R.string.share_done),
                        appText(17f, colors.text, FontWeight.Normal),
                        onClick = rememberSheetClose(sheet::hide, finish),
                    )
                },
            )
            if (sorted.isEmpty()) {
                EmptyFeed(Modifier.weight(1f).padding(bottom = bottomInset))
            } else {
                LazyColumn(
                    Modifier.weight(1f).testTag("activity-feed"),
                    contentPadding = PaddingValues(top = FEED_TOP, bottom = bottomInset + 16.dp),
                ) {
                    itemsIndexed(sorted, key = { index, _ -> index }) { _, entry -> FeedRow(entry, time, zone) }
                }
            }
        }
    }
}

/**
 * One entry (iOS `feedList`'s row): the avatar, 28, then the name in semibold and " what they did" on one line, and
 * how long ago beneath in the tertiary colour; TalkBack reads it as one.
 */
@Composable
private fun FeedRow(
    entry: ActivityEntry,
    now: Instant,
    zone: ZoneId,
) {
    val colors = ClearlistTheme.colors
    val locale = currentLocale()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .padding(start = 16.dp, end = 16.dp, top = ROW_TOP, bottom = ROW_BOTTOM)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            Avatar(entry.collaboratorName, Collaborator.avatarColorHex(entry.collaboratorName), AVATAR_SIZE)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // Two texts side by side, as iOS's HStack(spacing: 0) sets them.
            Row {
                BasicText(entry.collaboratorName, style = appText(14f, colors.text, FontWeight.SemiBold))
                BasicText(" ${entry.description}", Modifier.weight(1f, fill = false), style = appText(14f, colors.text))
            }
            BasicText(
                abbreviatedRelativeText(RelativeAge.of(entry.timestamp, now, zone), locale),
                style = appText(12f, colors.textTertiary),
            )
        }
    }
}

/**
 * "No Activity Yet" (iOS `ContentUnavailableView`, ViewsComponentsCollaborationUI.swift `emptyState`): the clock, the
 * title and what will show, centred, as the app's other empty states draw it (Archive's "Nothing Archived").
 */
@Composable
private fun EmptyFeed(modifier: Modifier) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol("clock.arrow.circlepath", 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            stringResource(R.string.activity_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.activity_empty_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
    }
}

/** iOS 26's bar, as Share List's: content 66 below the sheet's top, the title and Done 37 down. */
private val FEED_BAR_HEIGHT = 66.dp
private val FEED_BAR_CENTRE = 37.dp

/**
 * iOS insets each row 6 pt, but its rows measure 49.9 pt apart in every style, whatever the font, with each avatar
 * 9 pt below its row's top (activity-*.png): the rows keep that height and grow only for larger text.
 */
private val ROW_HEIGHT = 49.9.dp
private val ROW_TOP = 9.dp
private val ROW_BOTTOM = 4.dp

private val AVATAR_SIZE = 28.dp

/** Where the first row starts below the bar (a plain list's top). */
private val FEED_TOP = 0.dp
