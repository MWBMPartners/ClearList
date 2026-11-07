package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.BuildConfig
import com.mwbm.clearlist.core.data.NoPushMessaging
import com.mwbm.clearlist.core.data.PushMessaging
import com.mwbm.clearlist.core.data.PushRegistration
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.push.FirebasePushMessaging
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** This device's push service: FCM in a build given a `google-services.json` (D3), else none. */
@Module
@InstallIn(SingletonComponent::class)
object PushMessagingModule {
    @Provides
    @Singleton
    fun pushMessaging(
        @ApplicationContext context: Context,
    ): PushMessaging = if (BuildConfig.PUSH_CONFIGURED) FirebasePushMessaging(context) else NoPushMessaging
}

/** Registering this device for the account's shared-list alerts, while the app may post them. */
@Module
@InstallIn(SingletonComponent::class)
object PushModule {
    @Provides
    @Singleton
    fun pushRegistration(
        @ApplicationContext context: Context,
        messaging: PushMessaging,
        alerts: ListAlerts,
    ): PushRegistration = PushRegistration(messaging, alerts) { ClearlistNotifications.canPost(context) }
}
