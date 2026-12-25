package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.data.PhoneCalendar
import com.mwbm.clearlist.core.data.ReceiptStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.InboxAccountLifecycle
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxCalendarAdditions
import com.mwbm.clearlist.core.data.inbox.InboxCaptureKeyManager
import com.mwbm.clearlist.core.data.inbox.InboxDeviceId
import com.mwbm.clearlist.core.data.inbox.InboxMarkers
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxReadsBlocks
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.InboxUploadTrigger
import com.mwbm.clearlist.core.data.inbox.InboxUploader
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomInboxMarkers
import com.mwbm.clearlist.core.database.RoomRecipeStore
import com.mwbm.clearlist.core.datastore.EncryptedInboxCaptureKeyStore
import com.mwbm.clearlist.core.datastore.EncryptedSecretStore
import com.mwbm.clearlist.core.designsystem.component.ItemIcons
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.network.AskClients
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKeyStore
import com.mwbm.clearlist.core.network.inbox.InboxExportApi
import com.mwbm.clearlist.core.network.inbox.InboxExportOriginals
import com.mwbm.clearlist.core.network.inbox.InboxHttp
import com.mwbm.clearlist.core.network.inbox.InboxNotifyApi
import com.mwbm.clearlist.core.network.inbox.InboxOriginalFetcher
import com.mwbm.clearlist.core.network.inbox.InboxOriginalLinks
import com.mwbm.clearlist.core.network.inbox.InboxRulesApi
import com.mwbm.clearlist.core.network.inbox.InboxSettingsApi
import com.mwbm.clearlist.core.network.inbox.InboxTransport
import com.mwbm.clearlist.core.network.inbox.OkHttpInboxDownload
import com.mwbm.clearlist.core.network.inbox.OkHttpInboxHttp
import com.mwbm.clearlist.core.network.inbox.SupabaseInboxTransport
import com.mwbm.clearlist.core.platform.InboxUploadScheduler
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.feature.inbox.InboxOriginals
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/**
 * The Smart Inbox's device side (A-01): the outbox in the app's no-backup storage (a capture waits there until the server
 * confirms it, and is never restored onto another phone), the capture key in the Keystore-sealed secrets, and the uploader
 * `InboxUploadWorker` runs (installed in `ClearlistApp`).
 */
@Module
@InstallIn(SingletonComponent::class)
object InboxModule {
    @Provides
    @Singleton
    fun inboxOutbox(
        @ApplicationContext context: Context,
    ): InboxOutbox = InboxOutbox(File(context.noBackupFilesDir, InboxOutbox.FOLDER_NAME))

    @Provides
    @Singleton
    fun inboxCaptureKeys(secrets: EncryptedSecretStore): InboxCaptureKeyStore = EncryptedInboxCaptureKeyStore(secrets)

    @Provides
    @Singleton
    fun inboxUploader(
        outbox: InboxOutbox,
        keys: InboxCaptureKeyStore,
        http: InboxHttp,
        prefs: PreferenceStore,
        lifecycle: Provider<InboxAccountLifecycle>,
    ): InboxUploader = InboxUploader(outbox, keys, http, prefs, onKeyRejected = { rejected -> lifecycle.get().keyRejected(rejected) })

    /** The device RPCs (CONTRACT section 11) and capture-key registration, as the signed-in session. */
    @Provides
    @Singleton
    fun inboxApi(rest: SupabaseRest): InboxApi = InboxApi(SupabaseInboxTransport(rest))

    /** Asks WorkManager to send the outbox as soon as there is a network (the share target and the app's captures). */
    @Provides
    @Singleton
    fun inboxUploadTrigger(
        @ApplicationContext context: Context,
    ): InboxUploadTrigger = InboxUploadTrigger { InboxUploadScheduler.enqueue(context) }

    @Provides
    @Singleton
    fun inboxCaptureKeyManager(
        api: InboxApi,
        keys: InboxCaptureKeyStore,
        prefs: PreferenceStore,
        uploader: Provider<InboxUploader>,
        settings: AppSettings,
        outbox: InboxOutbox,
    ): InboxCaptureKeyManager =
        InboxCaptureKeyManager(api, keys, prefs, { scope -> uploader.get().drain(scope) }) { scope ->
            // P1-L5: a key only once smart filing is on, or while a capture waits to be sent.
            InboxSmartFiling.isEnabled(settings) || outbox.items(scope).isNotEmpty()
        }

    /** Registers the capture key on sign-in and after a 401, and forgets an account's outbox and key when it leaves (`follow` is called by `ClearlistApp`). */
    @Provides
    @Singleton
    fun inboxAccountLifecycle(
        auth: AuthClient,
        keys: InboxCaptureKeyManager,
        outbox: InboxOutbox,
        @ApplicationScope scope: CoroutineScope,
        store: Provider<InboxStore>,
        originals: Provider<InboxOriginals>,
        uploader: Provider<InboxUploader>,
    ): InboxAccountLifecycle =
        InboxAccountLifecycle(
            auth.account,
            keys,
            outbox,
            scope,
            state = { store.get() },
            removeOriginals = { originals.get().removeAll() },
            cancelUploads = { account -> uploader.get().cancelAll(account) },
        )

    // A-03: the state store, the exactly-once applier and what they keep.

    /** The markers of what this device applied (`applied_inbox_operations`, under `inbox:<account>`), so an Undo survives a relaunch. */
    @Provides
    @Singleton
    fun inboxMarkers(db: ClearlistDatabase): InboxMarkers = RoomInboxMarkers(db)

    /** Recipes on the device, the inbox's with no list. */
    @Provides
    @Singleton
    fun recipeStore(db: ClearlistDatabase): RecipeStore = RoomRecipeStore(db)

    @Provides
    @Singleton
    fun inboxApplier(
        api: InboxApi,
        auth: AuthClient,
        prefs: PreferenceStore,
        lists: ListStore,
        repository: ListRepository,
        receipts: ReceiptStore,
        recipes: RecipeStore,
        markers: InboxMarkers,
        bills: PersonalBillStore,
        engine: SharedListSyncEngine,
    ): InboxApplier =
        InboxApplier(
            api,
            { auth.accountScope },
            { InboxDeviceId.current(prefs) },
            lists,
            repository,
            receipts,
            recipes,
            markers,
            prefs,
            bills,
            canAdd = { list ->
                !list.isSharedViewer && (!list.isSharedRemotely || ItemRules.canAdd(engine.itemActor(list), list.rules))
            },
        )

    /** The inbox's rows and count; its cache is in the app's cache folder (a relaunch resumes from it, the system may clear it). */
    @Provides
    @Singleton
    fun inboxStore(
        @ApplicationContext context: Context,
        api: InboxApi,
        auth: AuthClient,
        applier: InboxApplier,
        outbox: InboxOutbox,
        prefs: PreferenceStore,
        keys: InboxCaptureKeyManager,
        trigger: InboxUploadTrigger,
        settings: AppSettings,
        uploader: Provider<InboxUploader>,
        v2: V2Switch,
        calendar: InboxCalendarAdditions,
    ): InboxStore =
        InboxStore(
            api,
            { auth.accountScope },
            applier,
            { outbox },
            File(context.cacheDir, "inbox"),
            prefs,
            keys,
            drain = { trigger.kick() },
            // P1-M2: every sign-out, forced sign-out, account switch and deletion turns the device's switch off.
            clearSmartFiling = {
                InboxSmartFiling.setEnabled(settings, false)
                InboxReadsBlocks.set(settings, false)
            },
            // P1-L3: forgetting an account and deleting its inbox data stop its sends in flight.
            cancelUploads = { account -> uploader.get().cancelAll(account) },
            // Choosing where an item is saved (API_CONTRACT §15) is V2's.
            destinations = { v2.isOn },
            noteUniversal = { on -> runCatching { InboxReadsBlocks.set(settings, on) } },
            calendar = calendar,
            kinds = { ItemIcons.kinds(context) },
        )

    /** Adding to the phone's calendar (A9): what is there, what was added, and Undo. */
    @Provides
    @Singleton
    fun inboxCalendarAdditions(
        calendar: PhoneCalendar,
        prefs: PreferenceStore,
    ): InboxCalendarAdditions = InboxCalendarAdditions(calendar, prefs)

    /** "Learn What My Lists Are For" (API_CONTRACT §17.9): V2's, and only where the server reads any kind of capture. */
    @Provides
    @Singleton
    fun listAboutReader(
        store: InboxStore,
        clients: AskClients,
        auth: AuthClient,
        settings: AppSettings,
        v2: V2Switch,
        @ApplicationScope scope: CoroutineScope,
    ): ListAboutReader =
        ListAboutReader(
            store,
            clients::current,
            { auth.accountScope },
            isAllowed = { v2.isOn && store.state.value.universal && InboxSmartFiling.isEnabled(settings) },
            locale = {
                val locale = Locale.getDefault()
                val language = locale.language.ifEmpty { "en" }
                if (locale.country.isEmpty()) language else "$language-${locale.country}"
            },
            background = scope,
        )

    // A-04: Settings ▸ Smart Inbox, Learned Rules, Export and Delete.

    /** The device RPCs as the signed-in session; the settings, notification, rules and export clients share it. */
    @Provides
    @Singleton
    fun inboxTransport(rest: SupabaseRest): InboxTransport = SupabaseInboxTransport(rest)

    @Provides
    @Singleton
    fun inboxSettingsApi(transport: InboxTransport): InboxSettingsApi = InboxSettingsApi(transport)

    @Provides
    @Singleton
    fun inboxNotifyApi(transport: InboxTransport): InboxNotifyApi = InboxNotifyApi(transport)

    @Provides
    @Singleton
    fun inboxRulesApi(transport: InboxTransport): InboxRulesApi = InboxRulesApi(transport)

    /** `inbox-api` `op: export` pages and `inbox_delete_my_data`; a page of 25 imports with signed links can take a while to build. */
    @Provides
    @Singleton
    fun inboxExportApi(
        transport: InboxTransport,
        rpc: SupabaseRpc,
    ): InboxExportApi = InboxExportApi(transport) { name, body -> rpc.edgeFunction(name, body, 60.seconds) }

    /**
     * How the export reaches the originals: only the project's own storage host (the same check as the preview's), each into a scratch
     * file in the app's cache that the export deletes as it goes.
     */
    @Provides
    @Singleton
    fun inboxExportOriginals(
        @ApplicationContext context: Context,
        client: OkHttpClient,
        config: SupabaseConfig,
    ): InboxExportOriginals {
        val folder = File(context.cacheDir, "inbox-export-download")
        val download = OkHttpInboxDownload(client, folder)
        val host =
            java.net
                .URI(config.url)
                .host
                .orEmpty()
        val checker =
            InboxOriginalFetcher(host, download = { throw UnsupportedOperationException("only isAllowed is used") }, directory = folder)
        return InboxExportOriginals(checker::isAllowed) { url -> withContext(Dispatchers.IO) { download.download(url) } }
    }

    /** An import's original: its signed link, fetched from the project's own storage host into a private cache file. */
    @Provides
    @Singleton
    fun inboxOriginals(
        @ApplicationContext context: Context,
        rpc: SupabaseRpc,
        client: OkHttpClient,
        config: SupabaseConfig,
    ): InboxOriginals {
        val folder = File(context.cacheDir, "inbox-original")
        val download = OkHttpInboxDownload(client, folder)
        val fetcher =
            InboxOriginalFetcher(
                java.net
                    .URI(config.url)
                    .host
                    .orEmpty(),
                download = { url ->
                    download.download(url)
                },
                directory = folder,
            )
        return InboxOriginals(InboxOriginalLinks { name, body -> rpc.edgeFunction(name, body, SupabaseRpc.NOTIFY_TIMEOUT) }, fetcher)
    }
}

/** How the uploader reaches `inbox-ingest`: its own module, so tests never reach the server. */
@Module
@InstallIn(SingletonComponent::class)
object InboxHttpModule {
    @Provides
    @Singleton
    fun inboxHttp(client: OkHttpClient): InboxHttp = OkHttpInboxHttp(client)
}
