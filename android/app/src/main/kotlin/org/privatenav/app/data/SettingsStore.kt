package org.privatenav.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.privatenav.core.server.ServerInfo
import org.privatenav.core.server.ServerJson
import org.privatenav.core.settings.Settings
import org.privatenav.core.settings.defaultUnits
import java.util.Locale

/**
 * Settings and the last server info for each saved server, in app-private DataStore. Never backed up.
 * Server info is cached so the app still knows a server's name and area when it can't reach it.
 */
class SettingsStore(context: Context, name: String = "settings") {
    private val store: DataStore<Preferences> = storeFor(context.applicationContext, name)
    private val key = stringPreferencesKey("settings")
    private val defaults = Settings(units = defaultUnits(Locale.getDefault().country))

    val settings: Flow<Settings> = store.data.map { prefs -> decode(prefs[key]) }

    val defaultSettings: Settings get() = defaults

    suspend fun current(): Settings = settings.first()

    suspend fun update(transform: (Settings) -> Settings) {
        store.edit { prefs ->
            prefs[key] = ServerJson.encodeToString(Settings.serializer(), transform(decode(prefs[key])))
        }
    }

    suspend fun cachedInfo(address: String): ServerInfo? = store.data.first()[infoKey(address)]?.let {
        try { ServerJson.decodeFromString(ServerInfo.serializer(), it) } catch (_: Exception) { null }
    }

    suspend fun cacheInfo(address: String, info: ServerInfo) {
        store.edit { it[infoKey(address)] = ServerJson.encodeToString(ServerInfo.serializer(), info) }
    }

    suspend fun forgetInfo(address: String) {
        store.edit { it.remove(infoKey(address)) }
    }

    private fun infoKey(address: String) = stringPreferencesKey("info:$address")

    private fun decode(s: String?): Settings = s?.let {
        try { ServerJson.decodeFromString(Settings.serializer(), it) } catch (_: Exception) { null }
    } ?: defaults

    companion object {
        private val stores = HashMap<String, DataStore<Preferences>>()

        @Synchronized private fun storeFor(context: Context, name: String): DataStore<Preferences> =
            stores.getOrPut(name) { PreferenceDataStoreFactory.create { context.preferencesDataStoreFile(name) } }
    }
}
