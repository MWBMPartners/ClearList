package com.mwbm.clearlist

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.datastore.DataStoreAppSettings
import com.mwbm.clearlist.core.datastore.DataStoreFiles
import com.mwbm.clearlist.core.datastore.DataStorePreferenceStore
import com.mwbm.clearlist.core.datastore.EncryptedSecretStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.Properties

/**
 * What Auto Backup and device transfer carry: exactly the database and the
 * backed-up settings, by the file names the code uses, on every Android
 * version the app runs on, read by the platform's own backup parser.
 */
@Config(application = android.app.Application::class)
@RunWith(AndroidJUnit4::class)
class BackupRulesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private data class Rule(
        val section: String,
        val tag: String,
        val domain: String,
        val path: String,
    )

    private fun rules(resource: Int): List<Rule> {
        val parser: XmlResourceParser = context.resources.getXml(resource)
        val rules = mutableListOf<Rule>()
        var section = ""
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "include", "exclude" ->
                    rules += Rule(section, parser.name, parser.getAttributeValue(null, "domain"), parser.getAttributeValue(null, "path"))
                else -> section = parser.name
            }
        }
        return rules
    }

    /** What may leave the device: the lists and receipts, and the settings people chose. */
    private val carried =
        listOf(
            "database" to ClearlistDatabase.FILE_NAME,
            "file" to "${DataStoreFiles.DIRECTORY}/${DataStoreFiles.BACKED_UP_SETTINGS}",
        )

    @Test
    fun `backups and transfers include only the database and the backed-up settings, on every Android version`() {
        val modern = rules(R.xml.data_extraction_rules)
        for (section in listOf("cloud-backup", "device-transfer")) {
            val included = carried.map { (domain, path) -> Rule(section, "include", domain, path) }
            assertEquals(section, included, modern.filter { it.section == section })
        }
        assertEquals(setOf("cloud-backup", "device-transfer"), modern.map { it.section }.toSet())
        assertEquals(
            carried.map { (domain, path) -> Rule("full-backup-content", "include", domain, path) },
            rules(R.xml.backup_rules),
        )
        assertEquals("clearlist.db", ClearlistDatabase.FILE_NAME)
        assertEquals("datastore/clearlist.settings.preferences_pb", carried[1].second)
        assertEquals(DataStoreAppSettings.FILE_NAME + DataStoreFiles.SUFFIX, DataStoreFiles.BACKED_UP_SETTINGS)
    }

    @Test
    fun `the manifest points backups at those rules`() {
        // The merged manifest the APK gets (AGP names it for Robolectric in test_config.properties).
        val config = Properties()
        javaClass.classLoader!!.getResourceAsStream("com/android/tools/test_config.properties").use(config::load)
        val manifest = File(config.getProperty("android_merged_manifest")).readText()
        val application = Regex("<application\\b[^>]*>").find(manifest)?.value.orEmpty()
        assertTrue(application, "android:allowBackup=\"true\"" in application)
        assertTrue(application, "android:dataExtractionRules=\"@xml/data_extraction_rules\"" in application)
        assertTrue(application, "android:fullBackupContent=\"@xml/backup_rules\"" in application)
        assertTrue(context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP != 0)
    }

    @Test
    fun `Android 12 and later carry the database with its log files and the settings, and nothing else`() {
        // What the device's package manager reads from the manifest (Robolectric leaves this newer field out).
        setRules(dataExtractionRules = R.xml.data_extraction_rules, fullBackupContent = R.xml.backup_rules)
        for (destination in listOf(CLOUD, DEVICE_TRANSFER)) {
            val scheme = scheme(destination)
            assertEquals("destination $destination", expectedIncludes(scheme), includes(scheme))
        }
    }

    @Test
    fun `Android 8 to 11 carry the same`() {
        setRules(dataExtractionRules = 0, fullBackupContent = R.xml.backup_rules)
        val scheme = scheme(CLOUD)
        assertEquals(expectedIncludes(scheme), includes(scheme))
    }

    @Test
    fun `sync state, device-only settings, secrets and the install marker never leave the device`() {
        setRules(dataExtractionRules = R.xml.data_extraction_rules, fullBackupContent = R.xml.backup_rules)
        val carried = listOf(CLOUD, DEVICE_TRANSFER).flatMap { includes(scheme(it)) }
        val dataStore = DataStoreFiles.directory(context)
        val stays =
            listOf(
                File(dataStore, DataStorePreferenceStore.DEVICE_FILE + DataStoreFiles.SUFFIX),
                File(dataStore, DataStorePreferenceStore.fileName("clearlist.coopQueue.user-a.x") + DataStoreFiles.SUFFIX),
                File(dataStore, DataStoreAppSettings.DEVICE_FILE_NAME + DataStoreFiles.SUFFIX),
                EncryptedSecretStore.defaultFile(context),
                File(context.noBackupFilesDir, RestoredInstall.MARKER_FILE),
            ).map { it.name }
        assertEquals(emptyList<String>(), stays.filter { name -> carried.any { File(it).name == name } })
    }

    private fun setRules(
        dataExtractionRules: Int,
        fullBackupContent: Int,
    ) {
        val info = context.applicationInfo
        ApplicationInfo::class.java.getField("dataExtractionRulesRes").setInt(info, dataExtractionRules)
        ApplicationInfo::class.java.getField("fullBackupContent").setInt(info, fullBackupContent)
    }

    /** `FullBackup.getBackupScheme(context, destination)`: the framework's own reading of the rules, as the backup service makes it. */
    private fun scheme(destination: Int): Any =
        Class
            .forName("android.app.backup.FullBackup")
            .getDeclaredMethod("getBackupScheme", Context::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(null, context, destination)!!

    private fun includes(scheme: Any): Set<String> {
        val included =
            scheme.javaClass
                .getDeclaredMethod("maybeParseAndGetCanonicalIncludePaths")
                .apply { isAccessible = true }
                .invoke(scheme) as Map<*, *>
        return included.values.flatMapTo(HashSet()) { paths ->
            (paths as Set<*>).map { path ->
                val getPath = path!!.javaClass.getDeclaredMethod("getPath").apply { isAccessible = true }
                getPath.invoke(path) as String
            }
        }
    }

    /** The database with the log files Android adds for it, and the settings file, in the scheme's own directories. */
    private fun expectedIncludes(scheme: Any): Set<String> {
        fun dir(name: String) =
            scheme.javaClass
                .getDeclaredField(name)
                .apply { isAccessible = true }
                .get(scheme) as File
        val database = File(dir("DATABASE_DIR"), ClearlistDatabase.FILE_NAME).canonicalPath
        return setOf(
            database,
            "$database-journal",
            "$database-wal",
            File(dir("FILES_DIR"), "${DataStoreFiles.DIRECTORY}/${DataStoreFiles.BACKED_UP_SETTINGS}").canonicalPath,
        )
    }

    private companion object {
        // android.app.backup.BackupAnnotations.BackupDestination
        const val CLOUD = 0
        const val DEVICE_TRANSFER = 1
    }
}
