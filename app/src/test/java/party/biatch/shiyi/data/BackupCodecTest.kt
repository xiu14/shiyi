package party.biatch.shiyi.data

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.data.backup.*
import party.biatch.shiyi.domain.*

class BackupCodecTest {
    private val codec = BackupCodec()
    private val data = BackupData(1234,
        memories = listOf(BackupMemory(7, "喝咖啡", MemoryCategory.PREFERENCE, 100, 200,
            true, false, 8, 9), BackupMemory(8, "喝茶", MemoryCategory.PREFERENCE, 200, 200,
            false, true, null, null)),
        events = listOf(BackupEvent(11, 8, "喝茶会", "台北", 999, "Asia/Taipei", false,
            listOf(60, 1440), EventStatus.UPCOMING)),
        messages = listOf(BackupMessage(9, Role.USER, "记住我喝茶", 150,
            MessageMeta(citations = listOf(Citation(1, 8, "喝茶", 200)), model = "model"))),
    )

    @Test fun roundTripPreservesIdsHistoryAndMetadataWithoutKeysOrVectors() {
        val value = codec.encode(data)
        assertEquals(data, codec.decode(value))
        val root = Json.parseToJsonElement(value).jsonObject
        assertEquals(setOf("format", "version", "exportedAt", "memories", "events", "messages"), root.keys)
        assertEquals("shiyi-backup", root.getValue("format").jsonPrimitive.content)
        assertFalse(value.contains("vector"))
        assertFalse(value.contains("chatKey"))
        assertFalse(value.contains("siliconKey"))
        assertEquals(BackupData(1), codec.decode(codec.encode(BackupData(1))))
    }

    @Test fun unknownVersionHasChineseExplanationBeforeParsingRecords() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            codec.decode("""{"format":"shiyi-backup","version":99,"memories":"future-format"}""")
        }
        assertTrue(error.message!!.contains("不支持的备份版本"))
        assertTrue(error.message!!.contains("99"))
    }

    @Test fun rejectsInvalidFormatDuplicateIdsAndOrphanEvents() {
        assertThrows(IllegalArgumentException::class.java) { codec.decode("{}") }
        assertThrows(IllegalArgumentException::class.java) { codec.decode("broken") }
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(data.copy(memories = listOf(data.memories.first(), data.memories.first())))
        }
        assertThrows(IllegalArgumentException::class.java) { codec.encode(data.copy(memories = emptyList())) }
        assertThrows(IllegalArgumentException::class.java) {
            codec.encode(data.copy(messages = listOf(data.messages.first().copy(id = 0))))
        }
    }

    @Test fun ignoresFutureOptionalFields() {
        val value = codec.encode(data).dropLast(1) + ",\"extra\":true}"
        assertEquals(data, codec.decode(value))
    }
}
