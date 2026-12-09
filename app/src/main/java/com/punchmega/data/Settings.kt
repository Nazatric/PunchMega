package com.punchmega.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("settings")
@Immutable
data class Settings(val theme: String = "System", val oled: Boolean = false, val dynamic: Boolean = true, val concurrency: Int = 2)
class SettingsRepository(private val context: Context) {
    private val theme = stringPreferencesKey("theme")
    private val oled = booleanPreferencesKey("oled")
    private val dynamic = booleanPreferencesKey("dynamic")
    private val concurrency = intPreferencesKey("concurrency")
    val data = context.store.data.map { Settings(it[theme] ?: "System", it[oled] ?: false, it[dynamic] ?: true, it[concurrency] ?: 2) }
    suspend fun setTheme(value: String) { context.store.edit { it[theme] = value } }
    suspend fun setOled(value: Boolean) { context.store.edit { it[oled] = value } }
    suspend fun setDynamic(value: Boolean) { context.store.edit { it[dynamic] = value } }
    suspend fun setConcurrency(value: Int) { require(value in 1..3); context.store.edit { it[concurrency] = value } }
}
