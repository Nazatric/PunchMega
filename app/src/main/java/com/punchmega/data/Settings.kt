package com.punchmega.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("settings")
@Immutable
data class Settings(val theme: String = "System", val oled: Boolean = false, val dynamic: Boolean = true, val concurrency: Int = 2, val threads: Int = 4, val debugLogging: Boolean = false, val zipDefault: Boolean = false)
class SettingsRepository(private val context: Context) {
    private val zipDefault = booleanPreferencesKey("zip_default")
    private val debug = booleanPreferencesKey("debug_logging")
    private val theme = stringPreferencesKey("theme")
    private val oled = booleanPreferencesKey("oled")
    private val dynamic = booleanPreferencesKey("dynamic")
    private val threads = intPreferencesKey("threads")
    private val concurrency = intPreferencesKey("concurrency")
    val data = context.store.data.map { Settings(it[theme] ?: "System", it[oled] ?: false, it[dynamic] ?: true, it[concurrency] ?: 2, it[threads] ?: 4, it[debug] ?: false, it[zipDefault] ?: false) }
    suspend fun setZipDefault(value: Boolean) { context.store.edit { it[zipDefault] = value } }
    suspend fun setDebug(value: Boolean) { context.store.edit { it[debug] = value } }
    suspend fun setTheme(value: String) { context.store.edit { it[theme] = value } }
    suspend fun setOled(value: Boolean) { context.store.edit { it[oled] = value } }
    suspend fun setDynamic(value: Boolean) { context.store.edit { it[dynamic] = value } }
    suspend fun setThreads(value: Int) { require(value in listOf(0, 1, 4, 6, 8)); context.store.edit { it[threads] = value } }
    suspend fun setConcurrency(value: Int) { require(value in 0..4); context.store.edit { it[concurrency] = value } }
}
