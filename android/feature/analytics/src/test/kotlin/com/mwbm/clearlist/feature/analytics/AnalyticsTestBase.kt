package com.mwbm.clearlist.feature.analytics

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAnalyticsStore
import com.mwbm.clearlist.core.database.RoomNutritionCacheStore
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.network.OffSearchResult
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.TimeZone

/**
 * The Analytics and Receipts view models over the real Room stores and nutrition cache, everything on the test
 * scheduler, in London and British English (Monday weeks) unless a test changes the device's zone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class AnalyticsTestBase {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val zone = TimeZone.getDefault()
    private val locale = Locale.getDefault()
    protected val settings: InMemoryAppSettings = InMemoryAppSettings()
    protected lateinit var db: ClearlistDatabase

    @Before
    fun london() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        Locale.setDefault(Locale.UK)
    }

    @After
    fun tearDown() {
        viewModels.clear()
        Dispatchers.resetMain()
        opened.forEach { it.close() }
        TimeZone.setDefault(zone)
        Locale.setDefault(locale)
    }

    /** A database on the test scheduler, with [receipts] stored (each line once, as Room keeps them). */
    protected suspend fun TestScope.database(receipts: List<Receipt> = AnalyticsSamples.receipts): ClearlistDatabase {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        for (receipt in receipts) save(receipt)
        return db
    }

    protected suspend fun save(receipt: Receipt) {
        val stored = receipt.copy(items = receipt.uniqueItems)
        db.receiptDao().save(stored.toEntity(), stored.itemEntities())
    }

    protected val store: RoomAnalyticsStore get() = RoomAnalyticsStore(db)

    /** The nutrition cache on Room, offline, past its one-off purge (as an install that has opened before). */
    protected fun nutrition(clock: Clock): NutritionRepository {
        val prefs =
            InMemoryPreferenceStore().apply {
                putString(
                    NutritionRepository.CACHE_VERSION_KEY,
                    "${NutritionRepository.CACHE_VERSION}",
                )
            }
        return NutritionRepository({ OffSearchResult.Failed }, RoomNutritionCacheStore(db), prefs, clock::instant)
    }

    /** The UI-test seed's three cache rows, stored. */
    protected suspend fun cacheNutrition() {
        val cache = RoomNutritionCacheStore(db)
        for ((name, row) in AnalyticsSamples.nutrition) cache.replace(name, row)
    }

    protected fun clock(at: Instant = AnalyticsSamples.now): Clock = Clock.fixed(at, ZoneOffset.UTC)

    /** The screens' view models live here, each under its own key, and are cleared as a screen's are when it goes. */
    private val viewModels = ViewModelStore()
    private var made = 0

    protected inline fun <reified T : ViewModel> TestScope.viewModel(crossinline create: () -> T): T =
        ViewModelProvider
            .create(viewModelStore(), viewModelFactory { initializer { create() } })["vm-${nextKey()}", T::class]
            .also { runCurrent() }

    @PublishedApi
    internal fun viewModelStore(): ViewModelStore = viewModels

    @PublishedApi
    internal fun nextKey(): Int = made++

    /** The tab's view model at [at], its first figures worked out. */
    protected fun TestScope.analytics(at: Instant = AnalyticsSamples.now): AnalyticsViewModel {
        val clock = clock(at)
        return viewModel { AnalyticsViewModel(store, nutrition(clock), settings, clock) }
    }
}
