package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.BookingBackend
import com.mwbm.clearlist.core.data.BookingInboxStore
import com.mwbm.clearlist.core.data.BookingWriter
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.feature.trip.BookingFiles
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Singleton

/**
 * Import Booking (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.8, §1.12): the `parse-receipt` call, places
 * and PDF reading behind the importer; the writer that applies a reviewed import through the trip edits; and the share target's
 * inbox in `filesDir/booking-inbox` (never backed up: it holds what the person shared until it is added or discarded).
 */
@Module
@InstallIn(SingletonComponent::class)
object BookingModule {
    @Provides
    @Singleton
    fun bookingBackend(
        auth: AuthClient,
        rpc: SupabaseRpc,
        allowance: ScanAllowance,
        places: PlaceSearch,
        files: BookingFiles,
        clock: Clock,
    ): BookingBackend =
        BookingBackend.live(
            auth,
            rpc,
            allowance,
            places,
            files::pdfPages,
            files::firstPageJpeg,
            clock::instant,
            redactable = files::redactable,
            pdfText = files::pdfText,
        )

    @Provides
    @Singleton
    fun bookingInbox(
        @ApplicationContext context: Context,
        clock: Clock,
    ): BookingInboxStore = BookingInboxStore(context.filesDir.resolve("booking-inbox"), clock::instant)

    @Provides
    @Singleton
    fun bookingWriter(
        repository: ListRepository,
        trips: TripRepository,
        store: ListStore,
        clock: Clock,
        deviceZone: DeviceZone,
    ): BookingWriter = BookingWriter(repository, trips, store, deviceZone::current, clock::instant)
}
