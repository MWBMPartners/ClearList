package com.mwbm.clearlist.di

import com.mwbm.clearlist.BuildConfig
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.SignInFlow
import com.mwbm.clearlist.core.data.SignInProviders
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.PkceVerifierStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Singleton

/** Signing in (M8b): one [SignInFlow] for the app, on the main scope with [AuthClient], so a sign-in outlives its screen. */
@Module
@InstallIn(SingletonComponent::class)
object SignInModule {
    @Provides
    @Singleton
    fun signInFlow(
        auth: AuthClient,
        providers: SignInProviders,
        config: SupabaseConfig,
        verifiers: PkceVerifierStore,
        settings: AppSettings,
        @ApplicationScope scope: CoroutineScope,
    ): SignInFlow = SignInFlow(auth, providers, config, verifiers, settings, scope)
}

/**
 * The providers this build signs in with (owner decision D4), from the build's configuration (app/build.gradle.kts):
 * empty unless the Google client ID and Apple Services ID are supplied. Its own module, so a test can configure them.
 */
@Module
@InstallIn(SingletonComponent::class)
object SignInProvidersModule {
    @Provides
    @Singleton
    fun signInProviders(): SignInProviders = SignInProviders(BuildConfig.GOOGLE_WEB_CLIENT_ID, BuildConfig.APPLE_SERVICES_ID)
}
