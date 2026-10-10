package party.biatch.shiyi.ui

import party.biatch.shiyi.domain.*

interface UiDeps {
    val engine: ChatEngine
    val messages: MessageStore
    val memories: MemoryStore
    val settings: SettingsRepository
    val maintenance: DataMaintenance
    val embedding: () -> EmbeddingProvider
    val time: TimeSource
    val localModels: LocalModels
}
