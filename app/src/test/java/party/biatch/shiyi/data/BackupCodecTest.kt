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

    @Test fun version2KeepsLunarYearlyFieldsAndVersion1StillImports() {
        val lunar = data.copy(events = listOf(BackupEvent(11, 8, "妈妈生日", null, 999, "Asia/Shanghai", true,
            emptyList(), EventStatus.UPCOMING, EventRepeat.LUNAR_YEARLY, 8, 15, false, "09:30", remindMuted = true)))
        val encoded = codec.encode(lunar)
        assertEquals(3, Json.parseToJsonElement(encoded).jsonObject.getValue("version").jsonPrimitive.int)
        assertEquals(lunar, codec.decode(encoded))
        // 0.2.0 导出的版本 1 备份：事件没有新字段，按默认值读入
        val v1 = """{"format":"shiyi-backup","version":1,"exportedAt":1,"memories":[{"id":8,"content":"喝茶","category":"PREFERENCE",
            "createdAt":1,"updatedAt":1,"pinned":false,"active":true,"supersededBy":null,"sourceMessageId":null}],
            "events":[{"id":11,"memoryId":8,"title":"喝茶会","location":null,"startAt":999,"zoneId":"Asia/Taipei","allDay":false,
            "remindAt":[],"status":"UPCOMING"}],"messages":[]}"""
        val event = codec.decode(v1).events.single()
        assertEquals(EventRepeat.NONE, event.repeat)
        assertNull(event.lunarMonth)
        assertNull(event.remindDayBeforeAt)
        assertFalse(event.remindMuted)
    }
}
