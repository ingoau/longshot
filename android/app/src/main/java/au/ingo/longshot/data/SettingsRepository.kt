package au.ingo.longshot.data

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json

private val Context.dataStore by preferencesDataStore(name = "longshot")
private val KEY = stringPreferencesKey("settings_json")

/** All settings as one JSON document in a Preferences DataStore. */
class SettingsRepository(private val context: Context, scope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun decode(raw: String?): AppSettings = raw?.let {
        runCatching { json.decodeFromString(AppSettings.serializer(), it) }
            .onFailure { e -> Log.w("Longshot", "bad settings, using defaults", e) }
            .getOrNull()
    } ?: AppSettings()

    private val initial: AppSettings = runBlocking { decode(context.dataStore.data.first()[KEY]) }

    val settings: StateFlow<AppSettings> = context.dataStore.data
        .map { decode(it[KEY]) }
        .stateIn(scope, SharingStarted.Eagerly, initial)

    val current: AppSettings get() = settings.value

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { prefs ->
            val updated = transform(decode(prefs[KEY]))
            prefs[KEY] = json.encodeToString(AppSettings.serializer(), updated)
        }
    }

    suspend fun updateProfile(id: String, transform: (CameraProfile) -> CameraProfile) = update { s ->
        s.copy(profiles = s.profiles.map { if (it.id == id) transform(it) else it })
    }
}
