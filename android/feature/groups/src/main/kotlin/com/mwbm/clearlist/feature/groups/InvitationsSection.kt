package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppLinkRouter
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.AttentionInvites
import com.mwbm.clearlist.core.network.AuthClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

/** A row of the Groups tab's Invitations; [name] and [emoji] are the list's, none for the opened invitation. */
@Immutable
internal data class InvitationRow(
    val kind: AttentionInvites.Kind,
    val inviteId: String? = null,
    val listId: UUID? = null,
    val name: String? = null,
    val emoji: String? = null,
)

@Immutable
internal data class InvitationsState(
    val rows: List<InvitationRow> = emptyList(),
    val signedIn: Boolean = false,
)

/** What the Groups tab's Invitations lists ([AttentionInvites]) and does about each. */
@HiltViewModel
internal class InvitationsViewModel
    @Inject
    constructor(
        private val store: ListStore,
        private val auth: AuthClient,
        private val engine: SharedListSyncEngine,
        private val settings: AppSettings,
        private val router: AppLinkRouter,
        private val clock: Clock,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val links = MutableStateFlow<List<AttentionInvites.Link>>(emptyList())

        val state: StateFlow<InvitationsState> =
            combine(
                links,
                router.waitingInvite,
                settings.flow(AppSetting.INVITES_DISMISSED),
                store.activeLists(scope),
                auth.account,
            ) { held, opened, dismissed, lists, account ->
                val byId = lists.associateBy { it.id.toString() }
                val rows =
                    AttentionInvites
                        .rows(opened, held, ids(dismissed), clock.instant().epochSecond)
                        .mapNotNull { row ->
                            val list = row.listId?.let(byId::get)
                            if (row.kind != AttentionInvites.Kind.OPENED && list == null) return@mapNotNull null
                            InvitationRow(row.kind, row.inviteId, list?.id, list?.name, list?.emoji)
                        }
                InvitationsState(rows, auth.isAuthenticated)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, InvitationsState())

        /** Asks for the links again. Offline or signed out, nothing is said about links. */
        fun refresh() {
            viewModelScope.launch {
                val shown = store.activeLists(scope).first().filter { it.isGroup || it.groupId != null || it.isProject }
                links.value =
                    try {
                        engine.inviteLinks(shown.map { it.id })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
            }
        }

        fun openInvitation() {
            viewModelScope.launch { router.openStoredInvite() }
        }

        fun dismiss(row: InvitationRow) {
            viewModelScope.launch {
                val id = row.inviteId
                if (id == null) {
                    router.forgetStoredInvite()
                } else {
                    val dismissed = ids(settings[AppSetting.INVITES_DISMISSED]) + id
                    settings.set(AppSetting.INVITES_DISMISSED, dismissed.sorted().joinToString(","))
                }
            }
        }

        private fun ids(stored: String): Set<String> = stored.split(",").filter { it.isNotEmpty() }.toSet()
    }

/**
 * The Groups tab's "Invitations" (iOS `InvitationsSection`): joining and sharing are the screens that already do them. With
 * nothing to say it isn't there. [onShare] opens a list's sharing sheet.
 */
@Composable
internal fun InvitationsSection(
    viewModel: InvitationsViewModel,
    onShare: (UUID) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // A sheet has a window of its own, so this asks again when the sharing sheet closes: a new link may replace an old one.
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(viewModel, focused) { if (focused) viewModel.refresh() }
    InvitationsCard(
        state,
        onOpen = { row -> row.listId?.let(onShare) ?: viewModel.openInvitation() },
        onDismiss = viewModel::dismiss,
    )
}

@Composable
internal fun InvitationsCard(
    state: InvitationsState,
    onOpen: (InvitationRow) -> Unit,
    onDismiss: (InvitationRow) -> Unit,
) {
    if (state.rows.isEmpty()) return
    val colors = ClearlistTheme.colors
    // Many links must leave the groups room.
    Box(Modifier.fillMaxWidth().heightIn(max = 280.dp), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 16.dp)
                .styledCard()
                .padding(12.dp)
                .testTag("groups-invitations"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StyleSectionTitle(stringResource(R.string.groups_invites_title))
            state.rows.forEach { row ->
                val waiting = stringResource(R.string.groups_invites_waiting)
                val detail =
                    stringResource(
                        when (row.kind) {
                            AttentionInvites.Kind.OPENED ->
                                if (state.signedIn) R.string.groups_invites_opened else R.string.groups_invites_opened_signed_out
                            AttentionInvites.Kind.EXPIRING -> R.string.groups_invites_expiring
                            AttentionInvites.Kind.EXPIRED -> R.string.groups_invites_expired
                        },
                    )
                val spoken =
                    row.name?.let { stringResource(R.string.groups_invites_dismiss_for, it) }
                        ?: stringResource(R.string.groups_invites_dismiss)
                val key = row.name ?: "opened"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier
                            .weight(1f)
                            .testTag("groups-invitation-$key")
                            .clickable(role = Role.Button) { onOpen(row) }
                            .semantics(mergeDescendants = true) {}
                            .heightIn(min = 48.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    ) {
                        BasicText(
                            row.name?.let { "${row.emoji} $it" } ?: waiting,
                            style = appText(16f, colors.text, FontWeight.SemiBold),
                        )
                        BasicText(detail, style = appText(13f, colors.textSecondary))
                    }
                    Box(
                        Modifier
                            .testTag("groups-invitation-dismiss-$key")
                            .clickable(role = Role.Button) { onDismiss(row) }
                            .semantics(mergeDescendants = true) { contentDescription = spoken }
                            .size(48.dp),
                        contentAlignment = Alignment.Center,
                    ) { Symbol("xmark", 13f, colors.textTertiary) }
                }
            }
        }
    }
}
