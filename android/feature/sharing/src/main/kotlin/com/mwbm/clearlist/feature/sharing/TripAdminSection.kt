package com.mwbm.clearlist.feature.sharing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.network.TripAiMember
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal val LocalTripAdminModel = compositionLocalOf<TripAiViewModel?> { null }

@Composable
internal fun TripAdminSection(owner: Boolean) {
    val model = LocalTripAdminModel.current ?: return
    val state by model.state.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<Pair<TripAiMember, Boolean>?>(null) }
    if (!state.canManage) return
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(R.string.trip_admin_title))
        error?.let { Text(it) }
        state.members.forEach { member ->
            val isOwner = member.id == state.ownerId
            val admin = isOwner || member.id in state.adminIds
            Text(
                "${member.name} · ${if (isOwner) {
                    "Owner · Admin"
                } else if (admin) {
                    "Trip admin"
                } else {
                    member.role
                }}",
            )
            if (!isOwner) {
                TextButton(enabled = !busy, onClick = { pending = member to false }) {
                    Text(if (admin) "Remove admin" else "Make trip admin")
                }
                if (owner) {
                    TextButton(
                        enabled = !busy,
                        onClick = { pending = member to true },
                    ) { Text(stringResource(R.string.trip_admin_transfer)) }
                }
            }
        }
        if (state.alwaysAllow) {
            TextButton(enabled = !busy, onClick = {
                model.call(state.tripId, "consent", buildJsonObject { put("mode", "revoke") })
            }) { Text(stringResource(R.string.trip_admin_revoke)) }
        }
    }
    pending?.let { (member, transfer) ->
        val enabled = member.id !in state.adminIds
        AlertDialog(onDismissRequest = { pending = null }, title = {
            Text(
                if (transfer) {
                    "Transfer ownership"
                } else if (enabled) {
                    "Make trip admin"
                } else {
                    "Remove admin"
                },
            )
        }, text = {
            Text(
                if (transfer) {
                    "${member.name} will own this trip. You will remain an admin."
                } else if (enabled) {
                    "${member.name} can generate itineraries, confirm suggestions and manage other admins. Viewers also gain editing access."
                } else {
                    "${member.name} will keep editing access but cannot manage AI suggestions."
                },
            )
        }, confirmButton = {
            TextButton(onClick = {
                model.call(
                    state.tripId,
                    if (transfer) "transfer" else "admin",
                    buildJsonObject {
                        put("memberId", member.id)
                        if (!transfer) put("enabled", enabled)
                    },
                )
                pending = null
            }) { Text(stringResource(R.string.trip_admin_confirm)) }
        }, dismissButton = { TextButton({ pending = null }) { Text(stringResource(R.string.share_cancel)) } })
    }
}
