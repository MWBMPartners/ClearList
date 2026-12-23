package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.CalendarEvents
import com.mwbm.clearlist.core.data.FakeCalendarEvents
import com.mwbm.clearlist.core.data.FakePhoneCalendar
import com.mwbm.clearlist.core.data.PhoneCalendar
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/** Robolectric has no calendar provider: the graph's calendar is a [FakeCalendarEvents] a test fills. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [CalendarPlatformModule::class])
object TestCalendarModule {
    @Provides
    @Singleton
    fun fakeCalendarEvents(): FakeCalendarEvents = FakeCalendarEvents()

    @Provides
    fun calendarEvents(calendar: FakeCalendarEvents): CalendarEvents = calendar

    /** No access, so nothing about the calendar shows or is read. */
    @Provides
    @Singleton
    fun phoneCalendar(): PhoneCalendar = FakePhoneCalendar(read = false, write = false)
}
