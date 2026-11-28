package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.featureslogic.PackingWeather
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.featureslogic.WeatherStripContent
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.WeatherDay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId

/**
 * Ports of iOS `WeatherViewTests` (ClearlistTests/WeatherViewTests.swift) that need the app's seeds or Android's bitmap
 * decoder: the canned place search, the mark image, the canned weather through the real parser, and the packing wiring.
 * The end picker, the Maps link and the day sheet's wording are in `:core:features-logic` (`EventRangeTest`); the
 * time-zone credit in `:feature:settings` (`TemperatureSettingsTest`). No network.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class WeatherViewTest {
    @Test
    fun theCannedPlaceSearchOffersAndResolvesASeededSuggestion() =
        runTest {
            val search = SeededWeather.places(backgroundScope)
            search.setQuery("sagr")
            advanceTimeBy(1_000)
            val found = search.state.value
            assertEquals(listOf("Sagrada Família", "Sagrada Família Metro"), found.suggestions.map { it.title })
            assertEquals(listOf(0, 1), found.suggestions.map { it.id })
            val place = checkNotNull(search.resolve(found.suggestions[0]))
            assertEquals("Sagrada Família", place.name)
            assertEquals("Europe/Madrid", place.timeZoneId)
            search.setQuery("zzz")
            advanceTimeBy(1_000)
            assertTrue(
                search.state.value.suggestions
                    .isEmpty(),
            )
            assertTrue(search.state.value.showsNoResults)
            search.setQuery("s")
            assertFalse(search.state.value.showsNoResults)
        }

    @Test
    fun aMarkDecodesFromPNGBytesAndNothingElse() {
        assertNotNull(WeatherMarkImage.image(SeededWeather.markPng()))
        assertNull(WeatherMarkImage.image(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun theCannedForecastPassesTheRealParserAndTurnsTypicalAfterTenDays() =
        runTest {
            val store = SeededWeather.store()
            val trip = SeededWeather.trip().copy(listType = ListType.PACKING)
            val request =
                checkNotNull(WeatherRequest.forList(trip, com.mwbm.clearlist.feature.listdetail.Gallery.NOW, ZoneId.of(SeededWeather.ZONE)))
            store.load(request)
            val forecast = checkNotNull(store.forecast(request))
            assertEquals(16, forecast.days.size)
            assertTrue(forecast.days.take(8).all { !it.isTypical && it.hours == true })
            assertTrue(forecast.days.takeLast(8).all { it.isTypical && it.samples == 3 })
            // No mark, no strip; with it, the strip has every day.
            val today = store.today(request)
            assertNull(WeatherStripContent.days(forecast, hasMark = false, today = today))
            store.loadMark(forecast.attribution, dark = false)
            assertNotNull(store.mark(forecast.attribution, dark = false))
            assertEquals(16, WeatherStripContent.days(forecast, hasMark = true, today = today)?.size)
            val hours = checkNotNull(store.hours(request, forecast.days[0].date))
            assertEquals(17, hours.size)
            assertTrue(hours.last().night)
        }

    @Test
    fun theUnconfiguredSeedHidesTheStrip() =
        runTest {
            val store = SeededWeather.store(unconfigured = true)
            val request = WeatherRequest(51.51, -0.13, SeededWeather.ZONE, "2026-11-01", "2026-11-03")
            store.load(request)
            assertNull(store.forecast(request))
            assertFalse(store.isAvailable)
        }

    @Test
    fun aPackingListsChipsAndMoreSheetUseTheForecastOverride() {
        val days = listOf(WeatherDay("2026-11-21", condition = "Rain", highC = 31.0, lowC = 24.0, precipChance = 70))
        val override = PackingWeather.suggestions(ListType.PACKING, days)
        val chips = SuggestionBank.chips(ListType.PACKING, emptySet(), emptyList(), emptyList(), 11, 40, override)
        assertTrue(chips.any { it.name == "Umbrella" && it.isSeasonal })
        val sections = SuggestionBank.allItems(ListType.PACKING, month = 11, seasonalOverride = override)
        assertTrue(sections.any { it.subcategory == PackingWeather.SUBCATEGORY })
        assertFalse(SuggestionBank.allItems(ListType.PACKING, month = 11).any { it.subcategory == PackingWeather.SUBCATEGORY })
    }
}
