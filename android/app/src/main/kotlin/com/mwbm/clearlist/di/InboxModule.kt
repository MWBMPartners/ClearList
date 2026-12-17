package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxUploader
import com.mwbm.clearlist.core.datastore.EncryptedInboxCaptureKeyStore
import com.mwbm.clearlist.core.datastore.EncryptedSecretStore
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKeyStore
import com.mwbm.clearlist.core.network.inbox.InboxHttp
import com.mwbm.clearlist.core.network.inbox.OkHttpInboxHttp
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.io.File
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
    ): InboxUploader = InboxUploader(outbox, keys, http, prefs)
}

/** How the uploader reaches `inbox-ingest`: its own module, so tests never reach the server. */
@Module
@InstallIn(SingletonComponent::class)
object InboxHttpModule {
    @Provides
    @Singleton
    fun inboxHttp(client: OkHttpClient): InboxHttp = OkHttpInboxHttp(client)
}
