package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.network.TripAiOption
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.feature.sharing.TripAiViewModel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class TripAiUi(
    val state: TripAiState = TripAiState(),
    val model: TripAiViewModel? = null,
    val trip: TripState? = null,
)

internal val LocalTripAi = compositionLocalOf { TripAiUi() }

internal fun TripAiSuggestion.fields() =
    buildJsonObject {
        put("suggestionId", id)
        put("revision", revision)
    }

@Composable
internal fun TripAiButton() {
    val ai = LocalTripAi.current
    var open by remember { mutableStateOf(false) }
    if (ai.state.canManage && ai.state.available) {
        TextButton(onClick = { open = true }, modifier = Modifier.testTag("trip-ai-generate")) { Text("✦") }
    }
    if (open) TripAiSheet { open = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TripAiSheet(dismiss: () -> Unit) {
    val ai = LocalTripAi.current
    val model = ai.model ?: return
    val busy by model.busy.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    var preferences by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var interests by remember { mutableStateOf(setOf("culture", "food")) }
    var transport by remember { mutableStateOf(setOf("walk")) }
    var avoid by remember { mutableStateOf(emptySet<String>()) }
    var pace by remember { mutableStateOf("balanced") }
    var budget by remember { mutableStateOf("medium") }
    var start by remember { mutableIntStateOf(9) }
    var end by remember { mutableIntStateOf(20) }
    var walk by remember { mutableIntStateOf(60) }
    var selectedDays by remember { mutableStateOf(emptySet<String>()) }
    val days =
        ai.trip
            ?.lists
            .orEmpty()
            .flatMap { ai.trip?.days(it).orEmpty() }
            .distinct()
            .sorted()
    val active = ai.state.run?.status == "generating"
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.trip_ai_title), style = MaterialTheme.typography.titleLarge)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (busy || active) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.trip_ai_preparing))
            }
            if (!preferences) {
                Text(stringResource(R.string.trip_ai_consent_question))
                Text(stringResource(R.string.trip_ai_data_shared))
                TextButton(onClick = { preview = !preview }) { Text(stringResource(R.string.trip_ai_view_data)) }
                if (preview) {
                    ai.trip?.lists?.forEach { node ->
                        Text("${node.name} · ${ai.trip.days(node).joinToString()}")
                        node.place?.let { Text(it.name) }
                        ai.trip.items(node.id).forEach { item ->
                            val line = listOf(item.name, item.dayDate, item.place?.name).filterNotNull().joinToString(" · ")
                            Text(line)
                        }
                    }
                }
                for ((mode, title) in listOf("once" to "Allow once", "always" to "Always allow for this trip")) {
                    Button(enabled = !busy, onClick = {
                        model.call(ai.state.tripId, "consent", buildJsonObject { put("mode", mode) }) { result ->
                            model.call(
                                result.tripId,
                                "questions",
                                buildJsonObject {
                                    put("runId", result.run?.id)
                                    put(
                                        "scope",
                                        buildJsonObject {
                                            put("listIds", JsonArray(emptyList()))
                                            put("days", JsonArray(emptyList()))
                                        },
                                    )
                                },
                            ) {
                                preferences = true
                            }
                        }
                    }, modifier = Modifier.testTag("trip-ai-consent-$mode")) { Text(title) }
                }
                if (ai.state.alwaysAllow) {
                    TextButton(onClick = {
                        model.call(ai.state.tripId, "consent", buildJsonObject { put("mode", "revoke") })
                    }) { Text(stringResource(R.string.trip_ai_revoke)) }
                }
            } else {
                Text(stringResource(R.string.trip_ai_selected_days))
                days.forEach { day -> Choice(day, day in selectedDays) { selectedDays = selectedDays.toggle(day) } }
                Text(stringResource(R.string.trip_ai_interests))
                val choices =
                    ai.state.questions
                        .firstOrNull { it.id == "interests" }
                        ?.options
                        ?: listOf("food", "culture", "history", "nature", "shopping", "nightlife", "relaxation").map {
                            TripAiOption(it, it.replaceFirstChar(Char::uppercase))
                        }
                choices.forEach { Choice(it.label, it.id in interests) { interests = interests.toggle(it.id) } }
                Text(stringResource(R.string.trip_ai_getting_around))
                listOf("walk" to "Walking", "car" to "Own/rental car", "taxi" to "Taxis", "transit" to "Public transport").forEach {
                    Choice(it.second, it.first in transport) { transport = transport.toggle(it.first) }
                }
                Text(stringResource(R.string.trip_ai_pace))
                listOf("relaxed", "balanced", "busy").forEach { Choice(it, pace == it) { pace = it } }
                Text(stringResource(R.string.trip_ai_budget))
                listOf("low", "medium", "high").forEach { Choice(it, budget == it) { budget = it } }
                Text(stringResource(R.string.trip_ai_avoid))
                listOf("crowds", "nightlife", "strenuous", "expensive", "long_walks").forEach {
                    Choice(it.replace('_', ' '), it in avoid) {
                        avoid =
                            avoid.toggle(it)
                    }
                }
                Stepper("Start hour", start, 0..22) {
                    start = it
                    if (end <= start) end = start + 1
                }
                Stepper("End hour", end, (start + 1)..24) { end = it }
                Stepper("Maximum walking minutes", walk, 0..180, 15) { walk = it }
                Button(
                    enabled = !busy && transport.isNotEmpty() && interests.isNotEmpty(),
                    modifier =
                        Modifier.testTag(
                            "trip-ai-submit",
                        ),
                    onClick = {
                        model.call(
                            ai.state.tripId,
                            "questions",
                            buildJsonObject {
                                put("runId", ai.state.run?.id)
                                put(
                                    "scope",
                                    buildJsonObject {
                                        put("listIds", JsonArray(emptyList()))
                                        put("days", JsonArray(selectedDays.map(::JsonPrimitive)))
                                    },
                                )
                            },
                        ) { result ->
                            model.call(
                                result.tripId,
                                "generate",
                                buildJsonObject {
                                    put("runId", result.run?.id)
                                    put(
                                        "preferences",
                                        buildJsonObject {
                                            put("interests", JsonArray(interests.map(::JsonPrimitive)))
                                            put("transport", JsonArray(transport.map(::JsonPrimitive)))
                                            put("avoid", JsonArray(avoid.map(::JsonPrimitive)))
                                            put("pace", pace)
                                            put("budget", budget)
                                            put("startHour", start)
                                            put("endHour", end)
                                            put("maxWalkMinutes", walk)
                                        },
                                    )
                                },
                            ) { dismiss() }
                        }
                    },
                ) { Text(stringResource(R.string.trip_ai_generate)) }
            }
            TextButton(onClick = {
                ai.state.run?.let { model.call(ai.state.tripId, "cancel", buildJsonObject { put("runId", it.id) }) }
                dismiss()
            }) { Text(stringResource(R.string.trip_ai_cancel)) }
            Spacer(Modifier.height(20.dp))
        }
    }
}

private fun Set<String>.toggle(value: String): Set<String> = if (value in this) this - value else this + value

@Composable
private fun Choice(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
) {
    Row {
        Checkbox(checked, { onClick() })
        TextButton(onClick) { Text(label) }
    }
}

@Composable
private fun Stepper(
    label: String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    change: (Int) -> Unit,
) {
    Row {
        TextButton({ change((value - step).coerceIn(range)) }) { Text("−") }
        Text("$label: $value")
        TextButton({ change((value + step).coerceIn(range)) }) { Text("+") }
    }
}

@Composable
internal fun TripAiCard(suggestion: TripAiSuggestion) {
    val ai = LocalTripAi.current
    val model = ai.model ?: return
    val busy by model.busy.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }

    fun perform(
        op: String,
        extra: JsonObject = JsonObject(emptyMap()),
    ) = model.call(
        ai.state.tripId,
        op,
        JsonObject(
            suggestion.fields() + extra,
        ),
    )

    fun accept() =
        perform(
            "decide",
            buildJsonObject {
                put("action", "accept")
                put("acknowledgeChecks", true)
            },
        )
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("trip-ai-suggestion-${suggestion.id}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(R.string.trip_ai_suggestion), style = MaterialTheme.typography.labelMedium)
            Text(suggestion.name, style = MaterialTheme.typography.titleMedium)
            Text(
                suggestion.startAt?.let { raw ->
                    runCatching {
                        Instant.parse(raw).atZone(ZoneId.of(suggestion.zone)).format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm"))
                    }.getOrDefault(raw)
                }
                    ?: "Ideas",
            )
            suggestion.place?.let { Text(it.name) }
            Text(suggestion.reason)
            suggestion.travelMinutes?.let { Text(stringResource(R.string.trip_ai_travel, it)) }
            if (suggestion.needsChecking) Text(stringResource(R.string.trip_ai_needs_checking))
            Text(
                stringResource(R.string.trip_ai_interested, suggestion.interested) + " · " +
                    stringResource(R.string.trip_ai_not_for_me, suggestion.notInterested),
            )
            if (suggestion.pollOpen) {
                Row {
                    TextButton(enabled = !busy, onClick = {
                        perform(
                            "vote",
                            buildJsonObject {
                                put(
                                    "value",
                                    if (suggestion.myVote ==
                                        "yes"
                                    ) {
                                        JsonNull
                                    } else {
                                        JsonPrimitive("yes")
                                    },
                                )
                            },
                        )
                    }) {
                        Text(
                            if (suggestion.myVote ==
                                "yes"
                            ) {
                                "✓ Interested"
                            } else {
                                "Interested"
                            },
                        )
                    }
                    TextButton(enabled = !busy, onClick = {
                        perform(
                            "vote",
                            buildJsonObject {
                                put(
                                    "value",
                                    if (suggestion.myVote ==
                                        "no"
                                    ) {
                                        JsonNull
                                    } else {
                                        JsonPrimitive("no")
                                    },
                                )
                            },
                        )
                    }) { Text(if (suggestion.myVote == "no") "✓ Not for me" else "Not for me") }
                }
            }
            if (ai.state.canManage) {
                Row {
                    TextButton(enabled = !busy, onClick = {
                        if (suggestion.needsChecking) confirm = true else accept()
                    }) { Text(stringResource(R.string.trip_ai_accept)) }
                    TextButton(enabled = !busy, onClick = { edit = true }) { Text(stringResource(R.string.trip_ai_edit)) }
                    TextButton(
                        enabled = !busy,
                        onClick = { perform("decide", buildJsonObject { put("action", "discard") }) },
                    ) { Text(stringResource(R.string.trip_ai_discard)) }
                }
                TextButton(enabled = !busy, onClick = {
                    perform(
                        "poll",
                        buildJsonObject {
                            put("open", !suggestion.pollOpen)
                        },
                    )
                }) { Text(if (suggestion.pollOpen) "Close voting" else "Ask group to vote") }
            }
        }
    }
    if (confirm) {
        AlertDialog(onDismissRequest = {
            confirm = false
        }, title = {
            Text(stringResource(R.string.trip_ai_accept_title))
        }, text = { Text(stringResource(R.string.trip_ai_accept_message)) }, confirmButton = {
            TextButton({
                confirm =
                    false
                ; accept()
            }) { Text(stringResource(R.string.trip_ai_accept)) }
        }, dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.trip_ai_dialog_cancel)) } })
    }
    if (edit) {
        var minutes by remember { mutableIntStateOf(0) }
        AlertDialog(onDismissRequest = { edit = false }, title = { Text(stringResource(R.string.trip_ai_edit_title)) }, text = {
            Stepper(
                "Shift by minutes",
                minutes,
                -180..180,
                15,
            ) { minutes = it }
        }, confirmButton = {
            TextButton(onClick = {
                perform(
                    "edit",
                    buildJsonObject {
                        put(
                            "changes",
                            buildJsonObject {
                                suggestion.startAt?.let { put("startAt", Instant.parse(it).plusSeconds(minutes * 60L).toString()) }
                                suggestion.endAt?.let { put("endAt", Instant.parse(it).plusSeconds(minutes * 60L).toString()) }
                            },
                        )
                    },
                )
                edit = false
            }) { Text(stringResource(R.string.trip_ai_save)) }
        }, dismissButton = { TextButton({ edit = false }) { Text(stringResource(R.string.trip_ai_edit_cancel)) } })
    }
}

internal fun TripState.aiSnapshot(): JsonObject =
    buildJsonObject {
        fun place(p: com.mwbm.clearlist.core.model.Place?): JsonElement =
            p?.let {
                buildJsonObject {
                    put("name", it.name)
                    put("lat", it.latitude)
                    put("lng", it.longitude)
                    put("tz", it.timeZoneId ?: "UTC")
                    put("address", it.address)
                }
            } ?: JsonNull
        put(
            "nodes",
            JsonArray(
                lists.map { node ->
                    buildJsonObject {
                        put("id", node.id.toString())
                        put("parentId", node.parentListId?.toString())
                        put("name", node.name)
                        put("startDate", days(node).firstOrNull())
                        put("endDate", days(node).lastOrNull())
                        put("zone", zone(node).id)
                        put("place", place(node.place))
                    }
                },
            ),
        )
        put(
            "plans",
            JsonArray(
                items.flatMap { (listId, plans) -> plans.filter { !it.isCrossedOut }.map { listId to it } }.map { (listId, item) ->
                    buildJsonObject {
                        put("id", item.id.toString())
                        put("listId", listId.toString())
                        put("name", item.name)
                        put("dayDate", item.dayDate)
                        put("startAt", item.startAt?.toString())
                        put("endAt", item.endAt?.toString())
                        put("durationMinutes", item.durationMinutes)
                        put("place", place(item.place))
                        put(
                            "travelMode",
                            item.travelModeToNext?.takeIf { it in setOf("walk", "drive", "transit") } ?: "walk",
                        )
                    }
                },
            ),
        )
    }
