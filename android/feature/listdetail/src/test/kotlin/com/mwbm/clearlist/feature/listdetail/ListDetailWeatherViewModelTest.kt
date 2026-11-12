package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.catalog.SuggestionBank
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TemperatureUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M4's view model side (iOS `WeatherStrip`, `PlaceSearchView`, `ListEventSheet.save()` and ListDetailView's
 * `weatherChipOverride`): the strip's inputs from the weather store, Temperature following Settings, the packing
 * list's chips and More sheet following the forecast, Find a Place through `places`, and Done writing the range and
 * the place with their text in one write. Over Room and the engine's scripted server, with the seeds' canned weather.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailWeatherViewModelTest : ViewModelTestBase() {
    private val trip = SeededWeather.trip(now).copy(id = id(7))

    /** The list's screen over a store holding it. */
    private suspend fun TestScope.open(
        list: ClearList,
        weather: WeatherStore? = null,
        places: PlaceSearch? = null,
    ): Screen = screen(list, weather = weather, places = places, seed = { it.insertList(list, listOf(milk)) })

    @Test
    fun `the strip loads a trip's forecast and Apple's mark, and a packing list's chips follow it`() =
        runTest {
            val screen = open(trip, SeededWeather.store(now = now))
            val before = checkNotNull(screen.vm.state.value.weather)
            assertEquals("London", before.placeName)
            assertNull("Nothing is shown before the load", before.forecast)
            assertFalse(
                screen.vm.addPanel.value.moreSections
                    .any { it.subcategory == SuggestionBank.WEATHER_SUBCATEGORY },
            )

            screen.vm.loadWeather(before.request, dark = false)
            runCurrent()
            val loaded = checkNotNull(screen.vm.state.value.weather)
            assertEquals(16, loaded.forecast?.days?.size)
            assertNotNull(loaded.mark(dark = false))
            assertNull("The dark mark loads when the appearance does", loaded.mark(dark = true))
            screen.vm.loadWeather(before.request, dark = true)
            runCurrent()
            assertNotNull(
                screen.vm.state.value.weather
                    ?.mark(dark = true),
            )

            // Rain at 60% somewhere in the forecast: the umbrella joins the For the Weather group in place of the month's.
            val sections = screen.vm.addPanel.value.moreSections
            val weather = sections.single { it.subcategory == SuggestionBank.WEATHER_SUBCATEGORY }
            assertTrue(weather.items.any { it.name == "Umbrella" })
            assertFalse(sections.any { it.subcategory == "Seasonal" })
            assertTrue(
                screen.vm.addPanel.value.chips
                    .any { it.isSeasonal },
            )
        }

    @Test
    fun `a packing list's forecast chips wait for Apple's mark, as the strip does`() =
        runTest {
            val screen = open(trip, SeededWeather.store(now = now, withMark = false))
            val request = checkNotNull(screen.vm.state.value.weather).request
            screen.vm.loadWeather(request, dark = false)
            runCurrent()
            val loaded = checkNotNull(screen.vm.state.value.weather)
            assertEquals(16, loaded.forecast?.days?.size)
            assertNull(loaded.mark(dark = false))
            assertFalse(
                screen.vm.addPanel.value.moreSections
                    .any { it.subcategory == SuggestionBank.WEATHER_SUBCATEGORY },
            )
            assertFalse(
                screen.vm.addPanel.value.chips
                    .any { it.isSeasonal && it.name == "Umbrella" },
            )
        }

    @Test
    fun `an unconfigured service shows nothing and a list that isn't packing keeps its seasonal items`() =
        runTest {
            val screen = open(trip, SeededWeather.store(unconfigured = true, now = now))
            val request = checkNotNull(screen.vm.state.value.weather).request
            screen.vm.loadWeather(request, dark = false)
            runCurrent()
            assertNull(
                screen.vm.state.value.weather
                    ?.forecast,
            )

            val general =
                open(SeededWeather.trip(now).copy(id = id(8), listType = ListType.GENERAL), SeededWeather.store(now = now))
            val generalRequest = checkNotNull(general.vm.state.value.weather).request
            general.vm.loadWeather(generalRequest, dark = false)
            runCurrent()
            assertEquals(
                16,
                general.vm.state.value.weather
                    ?.forecast
                    ?.days
                    ?.size,
            )
            assertFalse(
                general.vm.addPanel.value.moreSections
                    .any { it.subcategory == SuggestionBank.WEATHER_SUBCATEGORY },
            )
        }

    @Test
    fun `a list without a place or an event has no strip, and the day sheet's hours come from the store`() =
        runTest {
            assertNull(
                open(groceries, SeededWeather.store(now = now))
                    .vm.state.value.weather,
            )
            val screen = open(trip, SeededWeather.store(now = now))
            val request = checkNotNull(screen.vm.state.value.weather).request
            val hours = checkNotNull(screen.vm.weatherHours(request, request.from))
            assertEquals(17, hours.size)
            assertTrue(hours.last().night)
        }

    @Test
    fun `Temperature follows Settings`() =
        runTest {
            val screen = open(trip, SeededWeather.store(now = now))
            // Automatic follows the region: Fahrenheit where the device's format locale is American.
            val us =
                java.util.Locale
                    .getDefault(java.util.Locale.Category.FORMAT)
                    .country == "US"
            assertEquals(us, checkNotNull(screen.vm.state.value.weather).fahrenheit)
            settings.set(AppSetting.TEMPERATURE_UNIT, TemperatureUnit.FAHRENHEIT)
            runCurrent()
            assertTrue(checkNotNull(screen.vm.state.value.weather).fahrenheit)
            settings.set(AppSetting.TEMPERATURE_UNIT, TemperatureUnit.CELSIUS)
            runCurrent()
            assertFalse(checkNotNull(screen.vm.state.value.weather).fahrenheit)
        }

    @Test
    fun `Find a Place searches after the pause, resolves a tap and says when there is no place`() =
        runTest {
            val places = SeededWeather.places(CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined))
            val screen = open(groceries, places = places)
            assertTrue(screen.vm.state.value.canFindPlace)
            screen.vm.placeQuery("sagr")
            runCurrent()
            assertTrue(screen.vm.state.value.placeSearch.isSearching)
            Thread.sleep(600)
            advanceTimeBy(1_000)
            runCurrent()
            val found = screen.vm.state.value.placeSearch
            assertEquals(listOf("Sagrada Família", "Sagrada Família Metro"), found.suggestions.map { it.title })
            assertEquals(listOf(0, 1), found.suggestions.map { it.id })
            assertEquals(
                SeededWeather.sagrada.copy(appleMapsId = null),
                screen.vm.resolvePlace(found.suggestions[0])?.copy(appleMapsId = null),
            )
        }

    @Test
    fun `Done saves the range and the place with their text in one write`() =
        runTest {
            val screen = open(groceries)
            val form =
                com.mwbm.clearlist.core.featureslogic.EventForm
                    .of(screen.content.list, now)
                    .copy(hasDate = true, hasEnd = true, picked = SeededWeather.sagrada, place = SeededWeather.sagrada.name)
            screen.vm.saveEvent(form)
            runCurrent()
            val list = screen.content.list
            assertEquals(form.date, list.eventDate)
            assertEquals(form.end, list.eventEndDate)
            assertEquals(SeededWeather.sagrada.name, list.eventPlace)
            assertEquals(SeededWeather.sagrada, list.place)
            // Remove Place: the text and the structured place go together.
            screen.vm.saveEvent(
                com.mwbm.clearlist.core.featureslogic.EventForm
                    .of(list, now)
                    .withoutPlace(),
            )
            runCurrent()
            assertNull(screen.content.list.place)
            assertNull(screen.content.list.eventPlace)
            assertEquals(form.end, screen.content.list.eventEndDate)
        }
}
