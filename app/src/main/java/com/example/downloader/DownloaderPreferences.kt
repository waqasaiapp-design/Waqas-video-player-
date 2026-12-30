package com.example.downloader

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.downloaderDataStore by preferencesDataStore(name = "waqas_downloader_prefs")

class DownloaderPreferences(private val context: Context) {
    private object Keys {
        val WIFI_ONLY = booleanPreferencesKey("dl_wifi_only")
        val NOTIFICATIONS = booleanPreferencesKey("dl_notifications")
        val AUTO_REFRESH = booleanPreferencesKey("dl_auto_refresh")
        val MAX_CONCURRENT = intPreferencesKey("dl_max_concurrent")
    }

    val settingsFlow: Flow<DownloaderSettings> = context.downloaderDataStore.data.map { prefs ->
        DownloaderSettings(
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS] ?: true,
            autoRefreshGallery = prefs[Keys.AUTO_REFRESH] ?: true,
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT] ?: 2).coerceIn(1, 3)
        )
    }

    suspend fun current(): DownloaderSettings = settingsFlow.first()

    suspend fun setWifiOnly(enabled: Boolean) {
        context.downloaderDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.downloaderDataStore.edit { it[Keys.NOTIFICATIONS] = enabled }
    }

    suspend fun setAutoRefreshGallery(enabled: Boolean) {
        context.downloaderDataStore.edit { it[Keys.AUTO_REFRESH] = enabled }
    }

    suspend fun setMaxConcurrent(count: Int) {
        context.downloaderDataStore.edit { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 3) }
    }
}
