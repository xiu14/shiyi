package party.biatch.shiyi.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.Retrieval
import party.biatch.shiyi.domain.ThemeMode
import party.biatch.shiyi.domain.SettingsRepository

private val Context.shiyiSettings by preferencesDataStore(name = "settings")

class DataStoreSettingsRepository(
    private val store: DataStore<Preferences>,
    private val cipher: Cipher = SecretBox(),
) : SettingsRepository {
    constructor(context: Context, cipher: Cipher = SecretBox()) :
        this(context.applicationContext.shiyiSettings, cipher)

    private val preferences = store.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }
    override val settings = preferences.map(::readSettings)
    override suspend fun current() = settings.first()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            val value = transform(readSettings(prefs))
            prefs[CHAT_BASE_URL] = value.chatBaseUrl
            prefs[CHAT_MODEL] = value.chatModel
            prefs[CHAT_MODELS] = value.chatModels.joinToString("\n")
            prefs[RETRIEVAL] = value.retrieval.name
            prefs[SILICON_BASE_URL] = value.siliconBaseUrl
            prefs[EMBED_MODEL] = value.embedModel
            prefs[RERANK_MODEL] = value.rerankModel
            prefs[RELEVANCE] = value.relevanceThreshold
            prefs[REJECT] = value.rejectThreshold
            prefs[LOCAL_RELEVANCE] = value.localRelevanceThreshold
            prefs[LOCAL_REJECT] = value.localRejectThreshold
            prefs[DAY_BEFORE_AT] = value.remindDayBeforeAt
            prefs[HOUR_BEFORE] = value.remindHourBefore
            prefs[DAY_BEFORE] = value.remindDayBefore
            prefs[THEME] = value.theme.name
        }
    }

    private suspend fun readKey(key: Preferences.Key<String>): String? {
        val value = preferences.first()[key] ?: return null
        return try { cipher.decrypt(value).takeIf { it.isNotBlank() } } catch (_: Exception) { null }
    }

    private suspend fun writeKey(key: Preferences.Key<String>, value: String) {
        if (value.isBlank()) store.edit { it.remove(key) }
        else {
            val encrypted = cipher.encrypt(value)
            store.edit { it[key] = encrypted }
        }
    }

    override suspend fun chatKey() = readKey(CHAT_KEY)
    override suspend fun siliconKey() = readKey(SILICON_KEY)
    override suspend fun setChatKey(key: String) = writeKey(CHAT_KEY, key)
    override suspend fun setSiliconKey(key: String) = writeKey(SILICON_KEY, key)

    private fun readSettings(prefs: Preferences): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            chatBaseUrl = prefs[CHAT_BASE_URL] ?: defaults.chatBaseUrl,
            chatModel = prefs[CHAT_MODEL] ?: defaults.chatModel,
            chatModels = prefs[CHAT_MODELS]?.split('\n')?.filter { it.isNotEmpty() } ?: defaults.chatModels,
            retrieval = prefs[RETRIEVAL]?.let { name -> Retrieval.entries.firstOrNull { it.name == name } } ?: defaults.retrieval,
            siliconBaseUrl = prefs[SILICON_BASE_URL] ?: defaults.siliconBaseUrl,
            embedModel = prefs[EMBED_MODEL] ?: defaults.embedModel,
            rerankModel = prefs[RERANK_MODEL] ?: defaults.rerankModel,
            relevanceThreshold = prefs[RELEVANCE] ?: defaults.relevanceThreshold,
            rejectThreshold = prefs[REJECT] ?: defaults.rejectThreshold,
            localRelevanceThreshold = prefs[LOCAL_RELEVANCE] ?: defaults.localRelevanceThreshold,
            localRejectThreshold = prefs[LOCAL_REJECT] ?: defaults.localRejectThreshold,
            remindDayBeforeAt = prefs[DAY_BEFORE_AT] ?: defaults.remindDayBeforeAt,
            remindHourBefore = prefs[HOUR_BEFORE] ?: defaults.remindHourBefore,
            remindDayBefore = prefs[DAY_BEFORE] ?: defaults.remindDayBefore,
            theme = prefs[THEME]?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: defaults.theme,
        )
    }

    private companion object {
        val CHAT_BASE_URL = stringPreferencesKey("chatBaseUrl")
        val CHAT_MODEL = stringPreferencesKey("chatModel")
        val CHAT_MODELS = stringPreferencesKey("chatModels")
        val RETRIEVAL = stringPreferencesKey("retrieval")
        val SILICON_BASE_URL = stringPreferencesKey("siliconBaseUrl")
        val EMBED_MODEL = stringPreferencesKey("embedModel")
        val RERANK_MODEL = stringPreferencesKey("rerankModel")
        val RELEVANCE = doublePreferencesKey("relevanceThreshold")
        val REJECT = doublePreferencesKey("rejectThreshold")
        val LOCAL_RELEVANCE = doublePreferencesKey("localRelevanceThreshold")
        val LOCAL_REJECT = doublePreferencesKey("localRejectThreshold")
        val DAY_BEFORE_AT = stringPreferencesKey("remindDayBeforeAt")
        val HOUR_BEFORE = booleanPreferencesKey("remindHourBefore")
        val DAY_BEFORE = booleanPreferencesKey("remindDayBefore")
        val THEME = stringPreferencesKey("theme")
        val CHAT_KEY = stringPreferencesKey("chatKey")
        val SILICON_KEY = stringPreferencesKey("siliconKey")
    }
}
