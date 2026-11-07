package com.mwbm.clearlist.di

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.RestoredInstall
import com.mwbm.clearlist.core.data.AiSettings
import com.mwbm.clearlist.core.data.AppLinkRouter
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ItemDeleteUndoFactory
import com.mwbm.clearlist.core.data.LinkedItemImports
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListLinkImports
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NutritionCacheStore
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.SharedListAccountTransitions
import com.mwbm.clearlist.core.data.SharedListBackend
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SupabaseSharedListBackend
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomNutritionCacheStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ReceiptDao
import com.mwbm.clearlist.core.datastore.DataStoreAppSettings
import com.mwbm.clearlist.core.datastore.DataStorePreferenceStore
import com.mwbm.clearlist.core.datastore.EncryptedAnthropicKeyStore
import com.mwbm.clearlist.core.datastore.EncryptedInviteTokenStore
import com.mwbm.clearlist.core.datastore.EncryptedSessionStore
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.InviteTokenStore
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.abs

/** A second way into the graph, as a worker or widget would reach it. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface Graph {
    fun engine(): SharedListSyncEngine

    fun database(): ClearlistDatabase

    fun prefs(): PreferenceStore

    fun auth(): AuthClient
}

/** The app's Hilt graph, built as the app builds it (only the Keystore key is replaced: Robolectric has none). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class AppGraphTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var engine: SharedListSyncEngine

    @Inject lateinit var engines: Provider<SharedListSyncEngine>

    @Inject lateinit var auth: AuthClient

    @Inject lateinit var transitions: SharedListAccountTransitions

    @Inject lateinit var backend: SharedListBackend

    @Inject lateinit var alerts: ListAlerts

    @Inject lateinit var rest: SupabaseRest

    @Inject lateinit var rpc: SupabaseRpc

    @Inject lateinit var realtime: RealtimeClient

    @Inject lateinit var config: SupabaseConfig

    @Inject lateinit var database: ClearlistDatabase

    @Inject lateinit var clearListDao: ClearListDao

    @Inject lateinit var receiptDao: ReceiptDao

    @Inject lateinit var sharedListStore: SharedListStore

    @Inject lateinit var nutritionCacheStore: NutritionCacheStore

    @Inject lateinit var nutrition: NutritionRepository

    @Inject lateinit var prefs: PreferenceStore

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var settingsAgain: Provider<AppSettings>

    @Inject lateinit var ai: AiSettings

    @Inject lateinit var sessions: SessionStore

    @Inject lateinit var inviteTokens: InviteTokenStore

    @Inject lateinit var anthropicKey: AnthropicKeyStore

    @Inject lateinit var pendingItemDelete: PendingItemDelete

    @Inject lateinit var listStore: ListStore

    @Inject lateinit var repository: ListRepository

    @Inject lateinit var repositoryAgain: Provider<ListRepository>

    @Inject lateinit var listDeleters: ListDeleterFactory

    @Inject lateinit var itemDeleteUndos: ItemDeleteUndoFactory

    @Inject lateinit var router: AppLinkRouter

    @Inject lateinit var linkedItemImports: LinkedItemImports

    @Inject lateinit var restoredInstall: RestoredInstall

    @Inject lateinit var clock: Clock

    @Inject @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject @StorageScope
    lateinit var storageScope: CoroutineScope

    @Inject @ApplicationContext
    lateinit var context: Context

    @Before
    fun inject() {
        hilt.inject()
    }

    @Test
    fun `the graph builds, and the engine resolves over the Room and DataStore stores`() {
        assertSame(engine, engines.get())
        assertTrue(sharedListStore is RoomSharedListStore)
        assertTrue(nutritionCacheStore is RoomNutritionCacheStore)
        assertTrue(backend is SupabaseSharedListBackend)
        assertTrue(prefs is DataStorePreferenceStore)
        assertTrue(settings is DataStoreAppSettings)
        assertTrue(sessions is EncryptedSessionStore)
        assertTrue(inviteTokens is EncryptedInviteTokenStore)
        assertTrue(anthropicKey is EncryptedAnthropicKeyStore)
        // Signed out on a new install: nothing to sync, nothing unsent.
        assertFalse(auth.isAuthenticated)
        assertEquals("guest", auth.accountScope)
        assertFalse(engine.hasUnsentItems(UUID.randomUUID()))
        assertFalse(realtime.isConnected)
    }

    @Test
    fun `the screens write lists and items through one repository over Room, links included`() {
        assertTrue(listStore is RoomListStore)
        assertSame(repository, repositoryAgain.get())
        assertTrue(linkedItemImports is ListLinkImports)
        assertNotNull(listDeleters)
        assertNotNull(itemDeleteUndos)
        assertNotNull(router)
    }

    @Test
    fun `one of each per process`() {
        // DataStore refuses two instances over one file, so a second store would fail here.
        assertSame(settings, settingsAgain.get())
        val other = EntryPointAccessors.fromApplication(context, Graph::class.java)
        assertSame(engine, other.engine())
        assertSame(database, other.database())
        assertSame(prefs, other.prefs())
        assertSame(auth, other.auth())
    }

    @Test
    fun `the engine, auth and alerts share the main-thread scope, and storage works off it`() {
        assertSame(Dispatchers.Main.immediate, applicationScope.coroutineContext[ContinuationInterceptor])
        assertSame(Dispatchers.IO, storageScope.coroutineContext[ContinuationInterceptor])
        assertTrue(abs(Clock.systemUTC().millis() - clock.millis()) < 5_000)
    }

    @Test
    fun `the backend is the production project with its public anon key, never a service-role key`() {
        assertEquals("https://awflqeelefizohkgcopn.supabase.co", config.url)
        val claims =
            Json
                .parseToJsonElement(String(Base64.getUrlDecoder().decode(config.anonKey.split('.')[1])))
                .jsonObject
        assertEquals("anon", claims.getValue("role").jsonPrimitive.content)
        assertEquals("awflqeelefizohkgcopn", claims.getValue("ref").jsonPrimitive.content)
        assertEquals("wss://awflqeelefizohkgcopn.supabase.co", realtime.socketUrl.substringBefore("/realtime"))
        assertTrue("apikey=${config.anonKey}" in realtime.socketUrl)
    }

    @Test
    fun `the stores work through the graph`() =
        runBlocking {
            settings.set(AppSetting.APP_STYLE, AppStyle.LEDGER)
            assertEquals(AppStyle.LEDGER, settings[AppSetting.APP_STYLE])
            assertFalse(ai.isEnabled)
            settings.set(AiSettings.MASTER, true)
            assertTrue(ai.canAddItems)

            prefs.putString("clearlist.pendingItemDelete", "ID")
            prefs.flush()
            pendingItemDelete.clear()
            assertNull(prefs.getString("clearlist.pendingItemDelete"))

            anthropicKey.save(" sk-ant-test ")
            assertEquals("sk-ant-test", anthropicKey.apiKey)
            assertEquals(PersistedAuthState.SIGNED_OUT, sessions.loadState())
            assertTrue(File(context.noBackupFilesDir, "clearlist_secrets.pb").exists())

            // A new install: nothing restored, the install already marked, and the database opens empty.
            assertFalse(restoredInstall.wasRestored)
            assertTrue(File(context.noBackupFilesDir, RestoredInstall.MARKER_FILE).exists())
            assertEquals(emptyList<Any>(), clearListDao.allLists())
            assertNull(receiptDao.receipt(UUID.randomUUID()))
            assertTrue(context.getDatabasePath(ClearlistDatabase.FILE_NAME).exists())
        }
}
