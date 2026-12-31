package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AppJson
import com.example.model.Look
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vignette_wall_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

enum class ExportFormat {
    AUTO,
    JPEG_95,
    PNG
}

data class AppSettings(
    val defaultLook: Look = Look.NEUTRAL,
    val defaultLookName: String = "None",
    val autoLookOnImport: Boolean = true,
    val smartCrop: Boolean = true,
    val exportFormat: ExportFormat = ExportFormat.AUTO,
    val haptics: Boolean = true
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val DEFAULT_LOOK_JSON = stringPreferencesKey("default_look_json")
        val DEFAULT_LOOK_NAME = stringPreferencesKey("default_look_name")
        val AUTO_LOOK = booleanPreferencesKey("auto_look_on_import")
        val SMART_CROP = booleanPreferencesKey("smart_crop")
        val EXPORT_FORMAT = stringPreferencesKey("export_format")
        val HAPTICS = booleanPreferencesKey("haptics")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val lookJson = prefs[Keys.DEFAULT_LOOK_JSON]
        val parsedLook = if (lookJson != null) {
            runCatching { AppJson.decodeFromString(Look.serializer(), lookJson) }
                .getOrDefault(Look.NEUTRAL)
        } else {
            Look.NEUTRAL
        }
        val formatName = prefs[Keys.EXPORT_FORMAT]
        val format = ExportFormat.entries.firstOrNull { it.name == formatName } ?: ExportFormat.AUTO
        AppSettings(
            defaultLook = parsedLook,
            defaultLookName = prefs[Keys.DEFAULT_LOOK_NAME] ?: "None",
            autoLookOnImport = prefs[Keys.AUTO_LOOK] ?: true,
            smartCrop = prefs[Keys.SMART_CROP] ?: true,
            exportFormat = format,
            haptics = prefs[Keys.HAPTICS] ?: true
        )
    }

    suspend fun currentSettings(): AppSettings = settingsFlow.first()

    suspend fun setDefaultLook(name: String, look: Look) {
        val json = AppJson.encodeToString(Look.serializer(), look)
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_LOOK_JSON] = json
            prefs[Keys.DEFAULT_LOOK_NAME] = name
        }
    }

    suspend fun resetDefaultLookToNone() {
        setDefaultLook("None", Look.NEUTRAL)
    }

    suspend fun setAutoLookOnImport(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_LOOK] = enabled }
    }

    suspend fun setSmartCrop(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SMART_CROP] = enabled }
    }

    suspend fun setExportFormat(format: ExportFormat) {
        context.settingsDataStore.edit { it[Keys.EXPORT_FORMAT] = format.name }
    }

    suspend fun setHaptics(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.HAPTICS] = enabled }
    }
}
