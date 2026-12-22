package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.DeviceExport
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PantryStore
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.FilingMemory
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.inbox.InboxDataModel
import com.mwbm.clearlist.core.network.inbox.InboxExportApi
import com.mwbm.clearlist.core.network.inbox.InboxExportOriginals
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.feature.analytics.ExportFileProvider
import com.mwbm.clearlist.feature.analytics.ExportedFile
import com.mwbm.clearlist.feature.analytics.shareIntent
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

// Settings ▸ Account ▸ Download My Data (iOS `AccountDownloadRows`, ViewsAccountDownloadRows.swift; GDPR E-01; owner decision 12-18).
// One zip: the account export, the Smart Inbox export (with its retained originals) and a README, shared through Android's share
// sheet. Shown to every signed-in person, beside Delete Account; "Delete Smart Inbox Data" stays in Settings ▸ Smart Inbox.

/** Account ▸ Download My Data (iOS `account-download-my-data`). */
public const val ACCOUNT_DOWNLOAD_TAG: String = "account-download-my-data"

/** Its note under the row (iOS `account-download-my-data-note`). */
public const val ACCOUNT_DOWNLOAD_NOTE_TAG: String = "account-download-my-data-note"

/** What the Download My Data row shows and does. */
@Immutable
internal class AccountDownload(
    /** The export is being built. */
    val busy: Boolean = false,
    /** A plain sentence for the last failure or result, or null. */
    val message: String? = null,
    val failure: Boolean = false,
    val export: () -> Unit = {},
)

internal data class AccountDownloadState(
    val busy: Boolean = false,
    val message: String? = null,
    val failure: Boolean = false,
    /** The export's zip, ready for the share sheet. */
    val share: ExportedFile? = null,
)

/** The row's view model over the export (iOS `InboxDataModel`, used for the export only). */
@HiltViewModel
internal class AccountDownloadViewModel
    @Inject
    constructor(
        exportApi: InboxExportApi,
        originals: InboxExportOriginals,
        lists: SharedListStore,
        store: ListStore,
        private val v2: V2Switch,
        private val auth: AuthClient,
        prefs: PreferenceStore,
        @ApplicationContext private val context: Context,
    ) : ViewModel() {
        private val data = InboxDataModel(exportApi, originals, File(context.cacheDir, ExportFileProvider.DIRECTORY), {})
        private val device = DeviceExport(lists, { PantryStore(prefs, it).entries() }, { FilingMemory(prefs, it).about }, store::recipes)
        private val mutable = MutableStateFlow(AccountDownloadState())
        val state: StateFlow<AccountDownloadState> = mutable.asStateFlow()

        private var working = false

        private fun publish(share: ExportedFile?) {
            mutable.value = AccountDownloadState(working || data.isBusy, data.message, data.isFailure, share)
        }

        /** Builds the export and offers it; `share` is set while the zip waits for the share sheet. */
        fun export() {
            if (working) return
            working = true
            publish(null)
            val scope = auth.account.value.lease.scope
            data.deviceData = if (v2.isOn) ({ device.json(scope) }) else null
            viewModelScope.launch {
                var share: ExportedFile? = null
                try {
                    withContext(Dispatchers.IO) { data.export() }
                    share =
                        data.shareFiles?.let { files -> ExportedFile(ExportFileProvider.uriFor(context, files.zip), ZIP, files.zip.name) }
                } finally {
                    working = false
                    publish(share)
                }
            }
        }

        /** The share sheet has been started: Android gives no signal that the app picked has read the file, so it stays until Settings closes. */
        fun shareStarted() = publish(null)

        /** The temporary export goes: when Settings is left or closed, and before the next export. */
        fun exportFinished() {
            data.exportFinished()
            publish(null)
        }

        override fun onCleared() {
            data.exportFinished()
        }

        private companion object {
            const val ZIP = "application/zip"
        }
    }

/** The Download My Data row's state and action for a signed-in person; the share sheet starts when an export is ready. */
@Composable
internal fun rememberAccountDownload(signedIn: Boolean): AccountDownload? {
    if (!signedIn) return null
    val viewModel = hiltViewModel<AccountDownloadViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) { onDispose { viewModel.exportFinished() } }
    val shareSheet = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    LaunchedEffect(state.share) {
        state.share?.let { file ->
            viewModel.shareStarted()
            shareSheet.launch(shareIntent(file))
        }
    }
    return AccountDownload(state.busy, state.message, state.failure, viewModel::export)
}
