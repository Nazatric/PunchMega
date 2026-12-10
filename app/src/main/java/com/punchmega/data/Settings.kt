package com.punchmega.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.*
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)
@Immutable
data class Settings(
    val theme: String = "System", val oled: Boolean = false, val dynamic: Boolean = true,
    val concurrency: Int = 2, val threads: Int = 4, val debugLogging: Boolean = false,
    val zipDefault: Boolean = false, val keepWakeLock: Boolean = true,
    val autoResumeNetwork: Boolean = true, val verifyIntegrity: Boolean = true,
    val smartProxyEnabled: Boolean = false, val smartProxyConfig: String = "",
    val smartProxyAlways: Boolean = false, val autoQueueLinks: Boolean = false
)
object SettingsCompatibility {
    fun theme(value: String?) = value?.takeIf { it in setOf("System", "Light", "Dark") } ?: "System"
    fun concurrency(value: Int?) = value?.takeIf { it in 0..4 } ?: 2
    fun threads(value: Int?) = value?.takeIf { it in setOf(0, 1, 4, 6, 8) } ?: 4
}
class SettingsRepository(private val context: Context) {
    private val zipDefault = booleanPreferencesKey("zip_default")
    private val keepWakeLock = booleanPreferencesKey("keep_wake_lock")
    private val debug = booleanPreferencesKey("debug_logging")
    private val theme = stringPreferencesKey("theme")
    private val oled = booleanPreferencesKey("oled")
    private val dynamic = booleanPreferencesKey("dynamic")
    private val threads = intPreferencesKey("threads")
    private val concurrency = intPreferencesKey("concurrency")
    private val autoResume = booleanPreferencesKey("auto_resume_network")
    private val verifyIntegrity = booleanPreferencesKey("verify_integrity")
    private val smartProxyEnabled = booleanPreferencesKey("smart_proxy_enabled")
    private val smartProxyConfig = stringPreferencesKey("smart_proxy_config")
    private val smartProxyAlways = booleanPreferencesKey("smart_proxy_always")
    private val autoQueue = booleanPreferencesKey("auto_queue_links")
    val data = context.store.data.map { preferences ->
        runCatching {
            Settings(SettingsCompatibility.theme(preferences[theme]), preferences[oled] ?: false, preferences[dynamic] ?: true,
                SettingsCompatibility.concurrency(preferences[concurrency]), SettingsCompatibility.threads(preferences[threads]),
                preferences[debug] ?: false, preferences[zipDefault] ?: false, preferences[keepWakeLock] ?: true,
                preferences[autoResume] ?: true, preferences[verifyIntegrity] ?: true,
                preferences[smartProxyEnabled] ?: false, preferences[smartProxyConfig] ?: "",
                preferences[smartProxyAlways] ?: false, preferences[autoQueue] ?: false)
        }.getOrElse { Settings() }
    }
    suspend fun setKeepWakeLock(value: Boolean) { context.store.edit { it[keepWakeLock] = value } }
    suspend fun setZipDefault(value: Boolean) { context.store.edit { it[zipDefault] = value } }
    suspend fun setDebug(value: Boolean) { context.store.edit { it[debug] = value } }
    suspend fun setTheme(value: String) { context.store.edit { it[theme] = value } }
    suspend fun setOled(value: Boolean) { context.store.edit { it[oled] = value } }
    suspend fun setDynamic(value: Boolean) { context.store.edit { it[dynamic] = value } }
    suspend fun setThreads(value: Int) { require(value in listOf(0, 1, 4, 6, 8)); context.store.edit { it[threads] = value } }
    suspend fun setConcurrency(value: Int) { require(value in 0..4); context.store.edit { it[concurrency] = value } }
    suspend fun setAutoResumeNetwork(value: Boolean) { context.store.edit { it[autoResume] = value } }
    suspend fun setVerifyIntegrity(value: Boolean) { context.store.edit { it[verifyIntegrity] = value } }
    suspend fun setSmartProxyEnabled(value: Boolean) { context.store.edit { it[smartProxyEnabled] = value } }
    suspend fun setSmartProxyConfig(value: String) { context.store.edit { it[smartProxyConfig] = value } }
    suspend fun setSmartProxyAlways(value: Boolean) { context.store.edit { it[smartProxyAlways] = value } }
    suspend fun setAutoQueueLinks(value: Boolean) { context.store.edit { it[autoQueue] = value } }
}
