package com.mwbm.clearlist.wear

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.InMemoryBlobStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/**
 * The launcher icon follows the phone's style (docs/widgets/DESIGN.md W41, S61; port of the phone app's `LauncherIcon`): the manifest's
 * five aliases, applying a style (new alias on first, a repeat a no-op), the received style applied when the activity stops, and the
 * copied resources byte for byte the phone app's.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w227dp-h227dp-round-watch-xhdpi")
class WatchLauncherIconTest {
    private val app = ApplicationProvider.getApplicationContext<ClearlistWatchApp>()
    private val packages = app.packageManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun fresh() = WatchLauncherIcon.forget()

    @After
    fun forget() = WatchLauncherIcon.forget()

    private fun alias(style: AppStyle) = ComponentName(app.packageName, WatchLauncherIcon.alias(style))

    private fun setting(style: AppStyle) = packages.getComponentEnabledSetting(alias(style))

    private fun enabledStyles() =
        AppStyle.entries.filter {
            val state = setting(it)
            state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                (
                    state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
                        packages.getActivityInfo(alias(it), PackageManager.MATCH_DISABLED_COMPONENTS).enabled
                )
        }

    @Test
    fun `the manifest has the five aliases, only Native enabled, each with an icon that resolves`() {
        val activities =
            packages
                .getPackageInfo(
                    app.packageName,
                    PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS,
                ).activities
                .orEmpty()
        for (style in AppStyle.entries) {
            val info = activities.firstOrNull { it.name == WatchLauncherIcon.alias(style) }
            assertNotNull("no alias for ${style.raw}", info)
            assertEquals("only Native starts enabled", style == AppStyle.NATIVE, info!!.enabled)
            val resource = if (style == AppStyle.NATIVE) "ic_launcher" else "ic_launcher_${style.raw}"
            assertEquals(resource, app.resources.getResourceEntryName(info.icon))
            assertNotNull(app.resources.getDrawable(info.icon, app.theme))
            // The launcher entry points at the one activity.
            assertEquals(
                "${app.packageName.removeSuffix(".")}.wear.WatchActivity".substringAfterLast('.'),
                info.targetActivity.substringAfterLast('.'),
            )
        }
        assertEquals(listOf(AppStyle.NATIVE), enabledStyles())
        // WatchActivity itself no longer carries the launcher filter.
        assertFalse(
            activities.first { it.name == WatchActivity::class.java.name }.let { activity ->
                packages
                    .queryIntentActivities(
                        android.content
                            .Intent(
                                android.content.Intent.ACTION_MAIN,
                            ).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                            .setPackage(app.packageName),
                        PackageManager.MATCH_DISABLED_COMPONENTS,
                    ).any { it.activityInfo.name == activity.name }
            },
        )
    }

    @Test
    fun `applying Ledger enables its alias and disables the other four, and a repeat is a no-op`() {
        assertTrue(WatchLauncherIcon.apply(app, AppStyle.LEDGER))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, setting(AppStyle.LEDGER))
        for (other in AppStyle.entries - AppStyle.LEDGER) assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, setting(other))
        assertFalse(WatchLauncherIcon.apply(app, AppStyle.LEDGER))
        // And back: Native on, Ledger off.
        assertTrue(WatchLauncherIcon.apply(app, AppStyle.NATIVE))
        assertEquals(listOf(AppStyle.NATIVE), enabledStyles())
    }

    @Test
    fun `a data item with a style then ON_STOP gives that style's alias`() {
        val graph = WatchGraph(InMemoryBlobStore(), InMemoryBlobStore(), FakeWatchPhone(last = null), scope)
        app.graph = graph
        runBlocking {
            graph.started()
            graph.listsChanged(WatchGalleryV2.context(AppStyle.LEDGER).toMap())
        }
        ActivityScenario.launch(WatchActivity::class.java).use { scenario ->
            assertEquals("nothing is switched while the app is showing", listOf(AppStyle.NATIVE), enabledStyles())
            scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(listOf(AppStyle.LEDGER), enabledStyles())
        }
    }

    /** The copied resources are the phone app's, byte for byte, read through the test's inputs (wear/build.gradle.kts). */
    @Test
    fun `the copied resources are the phone app's byte for byte`() {
        val appRes = File("../app/src/main/res")
        val wearRes = File("src/main/res")
        val densities = listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
        for (style in listOf("ledger", "tint", "soft", "compact")) {
            val files =
                listOf(
                    "mipmap-anydpi/ic_launcher_$style.xml",
                    "drawable/ic_launcher_${style}_background.xml",
                    "drawable-nodpi/ic_launcher_${style}_monochrome.png",
                ) +
                    densities.map { "mipmap-$it/ic_launcher_${style}_foreground.webp" }
            for (path in files) {
                assertTrue("$path is missing from the phone app", File(appRes, path).isFile)
                assertEquals("$path differs", sha256(File(appRes, path)), sha256(File(wearRes, path)))
            }
        }
    }

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
