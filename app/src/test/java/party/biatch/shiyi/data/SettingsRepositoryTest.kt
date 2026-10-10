package party.biatch.shiyi.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import party.biatch.shiyi.data.settings.Cipher
import party.biatch.shiyi.data.settings.DataStoreSettingsRepository
import party.biatch.shiyi.domain.AppSettings

class SettingsRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private class FakeCipher : Cipher {
        var fail = false
        override fun encrypt(value: String) = "encrypted:$value"
        override fun decrypt(value: String): String {
            check(!fail && value.startsWith("encrypted:"))
            return value.removePrefix("encrypted:")
        }
    }

    @Test fun defaultsUpdatesAndEncryptedKeysAreIndependent() = runTest {
        val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = backgroundScope,
            produceFile = { temporary.root.resolve("settings.preferences_pb") })
        val cipher = FakeCipher()
        val repository = DataStoreSettingsRepository(store, cipher)
        assertEquals(AppSettings(), repository.current())
        assertNull(repository.chatKey())
        repository.setChatKey("chat-secret")
        repository.setSiliconKey("silicon-secret")
        repository.update { it.copy(chatModel = "m1", chatModels = listOf("m1", "m2"),
            relevanceThreshold = .5, remindHourBefore = false) }
        assertEquals("chat-secret", repository.chatKey())
        assertEquals("silicon-secret", repository.siliconKey())
        assertEquals("encrypted:chat-secret", store.data.first()[stringPreferencesKey("chatKey")])
        assertEquals("m1\nm2", store.data.first()[stringPreferencesKey("chatModels")])
        assertEquals(listOf("m1", "m2"), repository.current().chatModels)
        assertEquals(.5, repository.current().relevanceThreshold, 0.0)
        assertFalse(repository.current().remindHourBefore)
        cipher.fail = true
        assertNull(repository.chatKey())
        assertNull(repository.siliconKey())
        cipher.fail = false
        repository.setChatKey("")
        assertNull(repository.chatKey())
        assertEquals("silicon-secret", repository.siliconKey())
        repository.update { it.copy(chatModels = emptyList()) }
        assertTrue(repository.current().chatModels.isEmpty())
    }
}
