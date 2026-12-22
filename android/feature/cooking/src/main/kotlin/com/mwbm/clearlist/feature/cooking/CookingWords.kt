package com.mwbm.clearlist.feature.cooking

import android.content.res.Resources
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.mwbm.clearlist.core.data.cooking.CookingNotice
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookRefusal
import com.mwbm.clearlist.core.featureslogic.CookSessionState
import com.mwbm.clearlist.core.featureslogic.CookingTimes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Everything cooking says from a number or a state (iOS `CookingText`). Time passing never says anything about the food. */
internal class CookingWords(
    private val resources: Resources,
    private val use24Hour: Boolean,
) {
    fun text(
        id: Int,
        vararg args: Any,
    ): String = resources.getString(id, *args)

    private fun count(
        id: Int,
        n: Long,
    ): String = resources.getQuantityString(id, n.toInt(), n.toInt())

    /** "1 hour 5 minutes", rounded up to a minute. */
    fun duration(seconds: Long): String {
        val (h, m) = CookingTimes.hoursAndMinutes(seconds)
        return listOfNotNull(
            count(R.plurals.cooking_hours, h).takeIf { h > 0 },
            count(R.plurals.cooking_minutes, m).takeIf { m > 0 || h == 0L },
        ).joinToString(" ")
    }

    /** For TalkBack: whole minutes, so a focused timer isn't read every second. */
    fun spoken(seconds: Long): String =
        if (seconds < 60) {
            text(R.string.cooking_under_a_minute)
        } else {
            text(R.string.cooking_about_left, duration((seconds + 59) / 60 * 60))
        }

    fun servings(n: Int): String = count(R.plurals.cooking_servings, n.toLong())

    fun dueNow(n: Int): String = count(R.plurals.cooking_due_now, n.toLong())

    fun status(status: CookPlan.Status): String =
        text(
            when (status) {
                CookPlan.Status.BLOCKED -> R.string.cooking_status_blocked
                CookPlan.Status.READY -> R.string.cooking_status_ready
                CookPlan.Status.RUNNING -> R.string.cooking_status_running
                CookPlan.Status.PAUSED -> R.string.cooking_paused
                CookPlan.Status.DONE -> R.string.cooking_status_done
            },
        )

    /** The name to show for a cook or for who tapped. */
    fun name(
        state: CookSessionState,
        id: String?,
    ): String =
        when {
            id.isNullOrEmpty() -> text(R.string.cooking_someone)
            id == state.me -> text(R.string.cooking_you)
            else -> state.names[id] ?: text(R.string.cooking_someone)
        }

    fun notice(notice: CookingNotice): String =
        text(
            when (notice) {
                CookingNotice.REMOVED -> R.string.cooking_removed
                CookingNotice.VIEWER_NOW -> R.string.cooking_viewer_now
                CookingNotice.ENDED -> R.string.cooking_ended
                CookingNotice.TAPS_LOST -> R.string.cooking_taps_lost
                CookingNotice.CANT_END -> R.string.cooking_cant_end
            },
        )

    fun refusal(refusal: CookRefusal): String =
        text(
            when (refusal) {
                CookRefusal.FORBIDDEN -> R.string.cooking_removed
                CookRefusal.READ_ONLY -> R.string.cooking_viewer_now
                CookRefusal.UNAVAILABLE -> R.string.cooking_refused_unavailable
                CookRefusal.NOT_A_PROJECT -> R.string.cooking_refused_not_a_project
                CookRefusal.NOT_A_COOK -> R.string.cooking_refused_not_a_cook
                CookRefusal.TOO_MANY -> R.string.cooking_refused_too_many
                CookRefusal.INVALID -> R.string.cooking_refused_invalid
                CookRefusal.OFFLINE -> R.string.cooking_refused_offline
            },
        )

    fun problem(failure: CookPlan.Failure): String =
        when (failure) {
            is CookPlan.Failure.ImpossibleEquipment -> text(R.string.cooking_problem_equipment, failure.equipment)
            CookPlan.Failure.TooManySteps -> text(R.string.cooking_problem_steps, CookPlan.MAX_STEPS)
            is CookPlan.Failure.Cycle -> text(R.string.cooking_problem_cycle)
            else -> text(R.string.cooking_problem_other)
        }

    fun sharing(
        name: String,
        uses: Int,
        have: Int,
    ): String =
        if (have == 1) {
            text(R.string.cooking_sharing_one, uses, name)
        } else {
            text(R.string.cooking_sharing_many, uses, name, have)
        }

    fun listed(names: List<String>): String = names.reduce { all, next -> text(R.string.cooking_and, all, next) }

    private fun formatted(
        seconds: Long,
        skeleton: String,
    ): String {
        val locale = resources.configuration.locales[0]
        val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
        return DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault()))
    }

    /** "18:30". */
    fun time(seconds: Long): String = formatted(seconds, if (use24Hour) "Hm" else "hm")

    /** A time today; with its weekday otherwise. */
    fun day(
        seconds: Long,
        now: Long,
    ): String {
        val zone = ZoneId.systemDefault()

        fun date(at: Long) = Instant.ofEpochSecond(at).atZone(zone).toLocalDate()
        if (date(seconds) == date(now)) return time(seconds)
        return formatted(seconds, if (use24Hour) "EEEHm" else "EEEhm")
    }
}

@Composable
internal fun cookingWords(): CookingWords = CookingWords(LocalResources.current, DateFormat.is24HourFormat(LocalContext.current))
