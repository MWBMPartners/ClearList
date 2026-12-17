package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.inbox.InboxAccountLifecycle
import com.mwbm.clearlist.core.data.inbox.InboxCaptureKeyManager
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxUploadTrigger
import com.mwbm.clearlist.core.data.inbox.InboxUploader
import com.mwbm.clearlist.core.datastore.EncryptedInboxCaptureKeyStore
import com.mwbm.clearlist.core.datastore.EncryptedSecretStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKeyStore
import com.mwbm.clearlist.core.network.inbox.InboxHttp
import com.mwbm.clearlist.core.network.inbox.OkHttpInboxHttp
import com.mwbm.clearlist.core.network.inbox.SupabaseInboxTransport
import com.mwbm.clearlist.core.platform.InboxUploadScheduler
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Provider
import javax.inject.Singleton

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
    ): InboxCaptureKeyManager = InboxCaptureKeyManager(api, keys, prefs) { scope -> uploader.get().drain(scope) }

    /** Registers the capture key on sign-in and after a 401, and forgets an account's outbox and key when it leaves (`follow` is called by `ClearlistApp`). */
    @Provides
    @Singleton
    fun inboxAccountLifecycle(
        auth: AuthClient,
        keys: InboxCaptureKeyManager,
        outbox: InboxOutbox,
        @ApplicationScope scope: CoroutineScope,
    ): InboxAccountLifecycle = InboxAccountLifecycle(auth.account, keys, outbox, scope)
}

/** How the uploader reaches `inbox-ingest`: its own module, so tests never reach the server. */
@Module
@InstallIn(SingletonComponent::class)
object InboxHttpModule {
    @Provides
    @Singleton
    fun inboxHttp(client: OkHttpClient): InboxHttp = OkHttpInboxHttp(client)
}
