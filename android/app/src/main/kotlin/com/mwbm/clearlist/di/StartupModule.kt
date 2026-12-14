package com.mwbm.clearlist.di

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.mwbm.clearlist.core.data.AppLinkRouter
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.AppStartup
import com.mwbm.clearlist.core.data.DirectionsLink
import com.mwbm.clearlist.core.data.DisplayNamePrompter
import com.mwbm.clearlist.core.data.InviteRedemption
import com.mwbm.clearlist.core.data.LinkedItemImports
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShortcutLinks
import com.mwbm.clearlist.core.data.StoreWidgetLinks
import com.mwbm.clearlist.core.data.VisibleListNames
import com.mwbm.clearlist.core.data.WidgetLinks
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomStartupMaintenance
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.startup.AppStartupSteps
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.time.Clock
import javax.inject.Qualifier
import javax.inject.Singleton

/** The process's lifecycle (iOS `scenePhase`): started while any screen of the app shows. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ProcessLifecycle

/**
 * The app shell's services: the start-up pipeline and its steps, invites (with the name prompt before a join) and links
 * that open the app. One of each
 * per process, on the main-thread [ApplicationScope] the engine is confined to.
 */
@Module
@InstallIn(SingletonComponent::class)
object StartupModule {
    @Provides
    @Singleton
    fun roomStartupMaintenance(
        db: ClearlistDatabase,
        store: SharedListStore,
        settings: AppSettings,
        prefs: PreferenceStore,
        engine: SharedListSyncEngine,
        auth: AuthClient,
        pendingItemDelete: PendingItemDelete,
        clock: Clock,
    ): RoomStartupMaintenance = RoomStartupMaintenance(db, store, settings, prefs, engine, auth, pendingItemDelete, clock::instant)

    @Provides
    @Singleton
    fun appStartup(
        steps: AppStartupSteps,
        @ApplicationScope scope: CoroutineScope,
        auth: AuthClient,
    ): AppStartup =
        AppStartup(steps, scope, onStepFailed = { Log.w("ClearlistStartup", "A start-up step failed; the others ran", it) }) {
            auth.accountLease
        }

    /** The name prompt before a join from an invite (ContentView.swift:88, :568); the shell shows it. */
    @Provides
    @Singleton
    fun joinNamePrompter(
        auth: AuthClient,
        engine: SharedListSyncEngine,
        prefs: PreferenceStore,
        @ApplicationScope scope: CoroutineScope,
    ): DisplayNamePrompter = DisplayNamePrompter(auth, engine, prefs, scope)

    @Provides
    @Singleton
    fun inviteRedemption(
        auth: AuthClient,
        settings: AppSettings,
        engine: SharedListSyncEngine,
        @ApplicationScope scope: CoroutineScope,
        namePrompter: DisplayNamePrompter,
    ): InviteRedemption = InviteRedemption(auth, settings, engine, scope, namePrompter)

    /**
     * Items from a link go into their list, and a shared recipe's ingredients into the primary list ([ListsModule]); a
     * launcher shortcut or App Action runs its intent ([ShortcutsModule]).
     */
    @Provides
    @Singleton
    fun appLinkRouter(
        settings: AppSettings,
        outgoingShare: OutgoingShare,
        invites: InviteRedemption,
        imports: LinkedItemImports,
        widgetLinks: WidgetLinks,
        shortcuts: ShortcutLinks,
        lists: ListStore,
        auth: AuthClient,
    ): AppLinkRouter =
        AppLinkRouter(
            settings,
            outgoingShare,
            invites,
            imports,
            VisibleListNames(lists, auth),
            shortcuts = shortcuts,
            widgetLinks = widgetLinks,
        )

    /** Group and directions links (docs/widgets/DESIGN.md W21): the store says what the account can open, and directions open in the maps app. */
    @Provides
    @Singleton
    fun widgetLinks(
        store: ListStore,
        auth: AuthClient,
        @ApplicationContext context: Context,
    ): WidgetLinks = StoreWidgetLinks(store, auth) { place -> context.openDirections(place) }

    @Provides
    @ProcessLifecycle
    fun processLifecycle(): Lifecycle = ProcessLifecycleOwner.get().lifecycle
}

/** Walking directions in the maps app, else in a browser; nothing when neither opens (iOS `TravelOpener.openAppleMaps`). */
private fun Context.openDirections(place: Place) {
    for (uri in listOf(DirectionsLink.navigationUri(place), DirectionsLink.webUri(place))) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: ActivityNotFoundException) {
            // Try the next.
        }
    }
}
