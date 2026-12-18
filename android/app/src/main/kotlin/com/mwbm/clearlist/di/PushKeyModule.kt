package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.datastore.KeystorePushKeyVault
import com.mwbm.clearlist.core.sync.PushKeyVault
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Where the end-to-end push keys are kept (docs/gdpr/PUSH_E2E.md section 5.2): each wrapped by an Android Keystore key, in
 * a file in the no-backup directory, so neither Auto Backup nor device transfer carries them. Robolectric has no Keystore,
 * so tests replace this module.
 */
@Module
@InstallIn(SingletonComponent::class)
object PushKeyModule {
    @Provides
    @Singleton
    fun pushKeyVault(
        @ApplicationContext context: Context,
    ): PushKeyVault = KeystorePushKeyVault(KeystorePushKeyVault.defaultFile(context))
}
