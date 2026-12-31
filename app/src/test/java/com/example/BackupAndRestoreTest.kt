package com.example

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppSettings
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.diagnostics.CrashReporter
import com.example.model.BuiltInPresets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupAndRestoreTest {

    private val expectedIncludedPaths = setOf(
        "presets.json",
        "datastore/vignette_wall_settings.preferences_pb"
    )

    private fun parseIncludesAndExcludes(resId: Int, section: String? = null): Pair<Set<Pair<String, String>>, Set<Pair<String, String>>> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val includes = mutableSetOf<Pair<String, String>>()
        val excludes = mutableSetOf<Pair<String, String>>()
        val parser = ctx.resources.getXml(resId)
        var inTargetSection = section == null
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    if (section != null && parser.name == section) {
                        inTargetSection = true
                    } else if (inTargetSection && (parser.name == "include" || parser.name == "exclude")) {
                        val domain = parser.getAttributeValue(null, "domain").orEmpty()
                        val path = parser.getAttributeValue(null, "path").orEmpty()
                        if (parser.name == "include") includes += domain to path
                        else excludes += domain to path
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (section != null && parser.name == section) {
                        inTargetSection = false
                    }
                }
            }
            parser.next()
        }
        return includes to excludes
    }

    @Test
    fun `manifest and backup rules allow-list only real presets and settings files`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val appInfo = ctx.packageManager.getApplicationInfo(ctx.packageName, 0)
        assertTrue(
            "android:allowBackup must be enabled",
            (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
        )

        val pkgInfo = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val appPerms = perms - "${ctx.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        assertFalse("No internet permission allowed", appPerms.contains(android.Manifest.permission.INTERNET))
        assertEquals(setOf(android.Manifest.permission.SET_WALLPAPER), appPerms)

        val expectedEntries = expectedIncludedPaths.map { "file" to it }.toSet()

        // API <= 30 Auto Backup rules
        val (fullIncludes, _) = parseIncludesAndExcludes(R.xml.backup_rules)
        assertEquals(expectedEntries, fullIncludes)

        // API 31+ cloud-backup and device-transfer rules
        val (cloudIncludes, _) = parseIncludesAndExcludes(R.xml.data_extraction_rules, "cloud-backup")
        val (transferIncludes, _) = parseIncludesAndExcludes(R.xml.data_extraction_rules, "device-transfer")
        assertEquals(expectedEntries, cloudIncludes)
        assertEquals(expectedEntries, transferIncludes)

        // Verify referenced paths match real app storage paths and never include projects or crash logs
        val presetsFile = File(ctx.filesDir, "presets.json")
        val settingsFile = File(ctx.filesDir, "datastore/vignette_wall_settings.preferences_pb")
        val crashRelPath = CrashReporter.crashFile(ctx).relativeTo(ctx.filesDir).path
        assertEquals("presets.json", presetsFile.relativeTo(ctx.filesDir).path)
        assertEquals("datastore/vignette_wall_settings.preferences_pb", settingsFile.relativeTo(ctx.filesDir).path)
        assertFalse(expectedIncludedPaths.any { it.startsWith("projects") })
        assertFalse(expectedIncludedPaths.any { it == crashRelPath || it.startsWith("crash") })
        assertFalse(expectedIncludedPaths.any { it.contains("cache") || it.contains("thumb") || it.contains("mask") })
    }

    @Test
    fun `missing empty partial and corrupt presets json load emptyList without crash`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(ctx)
        val presetsFile = File(ctx.filesDir, "presets.json")

        // Missing
        if (presetsFile.exists()) presetsFile.delete()
        assertEquals(emptyList<Any>(), repo.loadUserPresets())
        assertEquals(BuiltInPresets.ALL, repo.getAllPresets())

        // Empty
        presetsFile.writeText("")
        assertEquals(emptyList<Any>(), repo.loadUserPresets())

        // Partial / truncated JSON
        presetsFile.writeText("{\"schemaVersion\":1,\"presets\":[{\"id\":\"u1\",\"name\":\"CutOff")
        assertEquals(emptyList<Any>(), repo.loadUserPresets())

        // Corrupt bytes / invalid JSON
        presetsFile.writeText("{not valid json!!!")
        assertEquals(emptyList<Any>(), repo.loadUserPresets())
        assertEquals(BuiltInPresets.ALL, repo.getAllPresets())
    }

    private fun resetSettingsDataStoreSingleton() {
        val repoKtClass = Class.forName("com.example.data.SettingsRepositoryKt")
        val delegateField = repoKtClass.getDeclaredField("settingsDataStore\$delegate").apply {
            isAccessible = true
        }
        val delegate = delegateField.get(null) ?: return
        val instanceField = delegate.javaClass.getDeclaredField("INSTANCE").apply {
            isAccessible = true
        }
        instanceField.set(delegate, null)
    }

    @org.junit.Before
    fun resetDataStoreBefore() {
        resetSettingsDataStoreSingleton()
    }

    @org.junit.After
    fun resetDataStoreAfter() {
        resetSettingsDataStoreSingleton()
    }

    @Test
    fun `corrupt settings datastore falls back to default AppSettings without crash`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dsFile = File(ctx.filesDir, "datastore/vignette_wall_settings.preferences_pb")
        dsFile.parentFile?.mkdirs()
        // Write invalid protobuf bytes before SettingsRepository first opens the DataStore
        dsFile.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xFD.toByte(), 0x01, 0x02, 0x03))

        val repo = SettingsRepository(ctx)
        val recovered = repo.currentSettings()
        assertEquals(AppSettings(), recovered)

        // Verify DataStore remains writable after recovery
        repo.setHaptics(false)
        assertEquals(AppSettings(haptics = false), repo.currentSettings())
    }
}
