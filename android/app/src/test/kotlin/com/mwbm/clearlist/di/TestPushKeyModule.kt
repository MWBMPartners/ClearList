package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.sync.InMemoryPushKeyVault
import com.mwbm.clearlist.core.sync.PushKeyVault
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/** Robolectric has no Android Keystore: Hilt tests keep the push keys in memory. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [PushKeyModule::class])
object TestPushKeyModule {
    @Provides
    @Singleton
    fun pushKeyVault(): PushKeyVault = InMemoryPushKeyVault()
}
