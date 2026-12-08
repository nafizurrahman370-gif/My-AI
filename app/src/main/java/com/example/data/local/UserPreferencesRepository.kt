package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.DEFAULT_GEMINI_MODEL_ID
import com.example.model.ThemePreference
import com.example.model.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.userPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "my_ai_user_prefs"
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME = stringPreferencesKey("theme_preference")
        val DEFAULT_MODEL_ID = stringPreferencesKey("default_model_id")
        val OFFLINE_ONLY_MODE = booleanPreferencesKey("offline_only_mode")
        val CUSTOM_BACKEND_URL = stringPreferencesKey("custom_backend_url")
        val BACKEND_AUTH_HEADER = stringPreferencesKey("backend_auth_header")
        val BACKEND_CLIENT_ALIAS = stringPreferencesKey("backend_client_alias")
        val CUSTOM_ONNX_PATH = stringPreferencesKey("custom_onnx_path")
        val CUSTOM_ONNX_NAME = stringPreferencesKey("custom_onnx_name")
        val LAST_MODEL_SYNC_AT = longPreferencesKey("last_model_sync_at")
        val LAST_MODEL_SYNC_SOURCE = stringPreferencesKey("last_model_sync_source")
    }

    val preferencesFlow: Flow<UserPreferences> = context.userPrefsDataStore.data.map { prefs ->
        val themeName = prefs[Keys.THEME] ?: ThemePreference.SYSTEM.name
        val theme = ThemePreference.entries.firstOrNull { it.name == themeName }
            ?: ThemePreference.SYSTEM
        UserPreferences(
            themePreference = theme,
            defaultModelId = prefs[Keys.DEFAULT_MODEL_ID] ?: DEFAULT_GEMINI_MODEL_ID,
            offlineOnlyMode = prefs[Keys.OFFLINE_ONLY_MODE] ?: false,
            customBackendUrl = prefs[Keys.CUSTOM_BACKEND_URL].orEmpty(),
            backendAuthHeaderName = prefs[Keys.BACKEND_AUTH_HEADER] ?: "X-App-Client",
            backendClientAlias = prefs[Keys.BACKEND_CLIENT_ALIAS].orEmpty(),
            customOnnxPath = prefs[Keys.CUSTOM_ONNX_PATH].orEmpty(),
            customOnnxName = prefs[Keys.CUSTOM_ONNX_NAME].orEmpty(),
            lastModelSyncAt = prefs[Keys.LAST_MODEL_SYNC_AT] ?: 0L,
            lastModelSyncSource = prefs[Keys.LAST_MODEL_SYNC_SOURCE] ?: "Verified Gemini Catalog"
        )
    }

    suspend fun setThemePreference(theme: ThemePreference) {
        context.userPrefsDataStore.edit { it[Keys.THEME] = theme.name }
    }

    suspend fun setDefaultModelId(modelId: String) {
        context.userPrefsDataStore.edit { it[Keys.DEFAULT_MODEL_ID] = modelId }
    }

    suspend fun setOfflineOnlyMode(enabled: Boolean) {
        context.userPrefsDataStore.edit { it[Keys.OFFLINE_ONLY_MODE] = enabled }
    }

    suspend fun setCustomBackendConfig(url: String, headerName: String, clientAlias: String) {
        context.userPrefsDataStore.edit {
            it[Keys.CUSTOM_BACKEND_URL] = url.trim().trimEnd('/')
            it[Keys.BACKEND_AUTH_HEADER] = headerName.trim().ifEmpty { "X-App-Client" }
            it[Keys.BACKEND_CLIENT_ALIAS] = clientAlias.trim()
        }
    }

    suspend fun setCustomOnnxModel(path: String, displayName: String) {
        context.userPrefsDataStore.edit {
            it[Keys.CUSTOM_ONNX_PATH] = path
            it[Keys.CUSTOM_ONNX_NAME] = displayName
        }
    }

    suspend fun clearCustomOnnxModel() {
        context.userPrefsDataStore.edit {
            it[Keys.CUSTOM_ONNX_PATH] = ""
            it[Keys.CUSTOM_ONNX_NAME] = ""
        }
    }

    suspend fun recordModelSync(timestamp: Long, source: String) {
        context.userPrefsDataStore.edit {
            it[Keys.LAST_MODEL_SYNC_AT] = timestamp
            it[Keys.LAST_MODEL_SYNC_SOURCE] = source
        }
    }
}
