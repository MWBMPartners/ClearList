package com.mwbm.clearlist.core.common

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * The phone's zone is the system's, read at each call (holiday plan M9b §3.3; iOS `deviceZone`, `.autoupdatingCurrent`): never the
 * injected `Clock`'s zone, which for the app's `Clock.systemUTC()` is UTC.
 */
class DeviceZoneTest {
    private fun <T> inSystemZone(
        id: String,
        body: () -> T,
    ): T {
        val saved = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(id))
            return body()
        } finally {
            TimeZone.setDefault(saved)
        }
    }

    @Test
    fun `the device zone is the system's, not the clock's`() {
        val clock = Clock.fixed(Instant.parse("2026-11-12T05:21:00Z"), ZoneOffset.UTC)
        inSystemZone("Europe/London") {
            assertEquals(ZoneId.of("Europe/London"), DeviceZone.system.current())
            assertNotEquals(clock.zone, DeviceZone.system.current(), "the app's clock is UTC: its zone says nothing about the phone")
        }
    }

    @Test
    fun `a change of the system zone is read at the next call`() {
        inSystemZone("Asia/Tokyo") { assertEquals("Asia/Tokyo", DeviceZone.system.current().id) }
        inSystemZone("America/New_York") { assertEquals("America/New_York", DeviceZone.system.current().id) }
        val zone = DeviceZone.system
        inSystemZone("Europe/Paris") { assertEquals("Europe/Paris", zone.current().id) }
        inSystemZone("Pacific/Auckland") { assertEquals("Pacific/Auckland", zone.current().id) }
    }
}
