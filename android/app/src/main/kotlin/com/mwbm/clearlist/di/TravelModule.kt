package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.CalendarEvents
import com.mwbm.clearlist.core.data.HomeCardsStore
import com.mwbm.clearlist.core.data.PhoneCalendar
import com.mwbm.clearlist.core.data.TravelDetectionService
import com.mwbm.clearlist.core.platform.AndroidCalendarEvents
import com.mwbm.clearlist.core.platform.AndroidPhoneCalendar
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Singleton

/** Trips found in the calendar (iOS `TravelDetectionService`), kept for Home's trip card; one per process. */
@Module
@InstallIn(SingletonComponent::class)
object TravelModule {
    @Provides
    @Singleton
    fun travelDetection(
        calendar: CalendarEvents,
        cards: HomeCardsStore,
        clock: Clock,
    ): TravelDetectionService = TravelDetectionService(calendar, cards, clock::instant)
}

/** The device's calendar through `CalendarContract`. Robolectric has no calendar provider: the app's tests replace this module. */
@Module
@InstallIn(SingletonComponent::class)
object CalendarPlatformModule {
    @Provides
    @Singleton
    fun calendarEvents(
        @ApplicationContext context: Context,
    ): CalendarEvents = AndroidCalendarEvents(context)

    @Provides
    @Singleton
    fun phoneCalendar(
        @ApplicationContext context: Context,
    ): PhoneCalendar = AndroidPhoneCalendar(context)
}
