package com.mwbm.clearlist.widget

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.mwbm.clearlist.core.data.ReviewNotices
import com.mwbm.clearlist.core.data.ReviewTexts
import com.mwbm.clearlist.core.featureslogic.WidgetNotice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

private val Context.widgetNoticeStore: DataStore<Preferences> by preferencesDataStore(name = "widget_notices")

/**
 * The failure lines the Chores widget shows (iOS `clearlist.widgetNotices`, `WidgetNotice`; docs/widgets/DESIGN.md W18), kept in the
 * widget module's DataStore (`widget_notices`) by account. A notice lives for an hour ([WidgetNotice.LIFETIME]) and a later success
 * clears it. Only the app's process writes them: a widget's Approve button runs there ([ApproveTicksAction]).
 */
public class WidgetNotices(
    private val context: Context,
    private val store: DataStore<Preferences> = context.widgetNoticeStore,
) : ReviewNotices {
    /** The notices kept for [accountScope], each now and after every change. */
    public fun flow(accountScope: String): Flow<List<WidgetNotice>> = store.data.map { decode(it[key(accountScope)]) }

    override suspend fun write(
        accountScope: String,
        text: String,
        now: Instant,
    ) {
        val notice = WidgetNotice(WidgetNotice.CHORES, text, now.plus(WidgetNotice.LIFETIME))
        store.edit { prefs ->
            prefs[key(accountScope)] = encode(decode(prefs[key(accountScope)]).filter { it.kind != notice.kind } + notice)
        }
        planExpiry(notice.until.epochSecond - now.epochSecond)
    }

    override suspend fun clear(accountScope: String) {
        store.edit { prefs ->
            val kept = decode(prefs[key(accountScope)]).filter { it.kind != WidgetNotice.CHORES }
            if (kept.isEmpty()) prefs.remove(key(accountScope)) else prefs[key(accountScope)] = encode(kept)
        }
    }

    /** Every notice for [accountScope] as it is now. */
    public suspend fun current(accountScope: String): List<WidgetNotice> = flow(accountScope).first()

    /** A redraw when the newest notice runs out, so it goes without the app (iOS adds a timeline entry at `until`). */
    private fun planExpiry(seconds: Long) {
        runCatching {
            val request =
                OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
                    .setInitialDelay(
                        Duration.ofSeconds(seconds + 1).toMillis(),
                        TimeUnit.MILLISECONDS,
                    ).build()
            WorkManager.getInstance(context).enqueueUniqueWork(EXPIRY_WORK, ExistingWorkPolicy.REPLACE, request)
        }
    }

    public companion object {
        internal const val EXPIRY_WORK: String = "clearlist.widget.noticeExpiry"

        private const val FIELD = '\u001F'

        private fun key(accountScope: String) = stringPreferencesKey("notices.$accountScope")

        internal fun encode(notices: List<WidgetNotice>): String =
            notices.joinToString("\n") {
                "${it.kind}$FIELD${it.until.toEpochMilli()}$FIELD${it.text.replace('\n', ' ')}"
            }

        internal fun decode(value: String?): List<WidgetNotice> =
            value
                .orEmpty()
                .lineSequence()
                .mapNotNull { line ->
                    val parts = line.split(FIELD, limit = 3)
                    val until = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
                    if (parts.size < 3) null else WidgetNotice(parts[0], parts[2], Instant.ofEpochMilli(until))
                }.toList()
    }
}

/** The failure lines in the widget's own words (W18; OWNER REVIEW, none of them a promise). */
public class ResourceReviewTexts(
    private val context: Context,
) : ReviewTexts {
    override fun notAdmin(list: String?): String =
        context.getString(R.string.widget_notice_not_admin, list ?: context.getString(R.string.widget_this_list))

    override val signIn: String get() = context.getString(R.string.widget_notice_sign_in)
    override val failed: String get() = context.getString(R.string.widget_notice_failed)
}
