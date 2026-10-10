package party.biatch.shiyi.engine

import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.domain.MemoryCategory

class AnalysisParserTest {
    private val valid = """{"intent":"both","search_query":"用户能否喝酒","operations":[{"op":"add","content":"用户对青霉素过敏。","category":"HEALTH"}],"reply":"已记下"}"""

    @Test fun parsesCodeFenceAndSurroundingProse() {
        for (raw in listOf(valid, "```json\n$valid\n```", "分析如下：\n$valid\n以上为结果。")) {
            val result = AnalysisParser.parse(raw, "原文")
            assertEquals(Intent.BOTH, result.intent)
            assertEquals("用户能否喝酒", result.searchQuery)
            assertEquals(MemoryCategory.HEALTH, result.operations.single().category)
            assertEquals("用户对青霉素过敏。", result.operations.single().content)
        }
    }

    @Test fun malformedJsonAndUnknownIntentCannotWrite() {
        for (raw in listOf("这不是 JSON", "{坏 JSON", "{\"intent\":\"ask\",}", "[]", "{}",
            """{"intent":"unknown","operations":[{"op":"add","content":"用户的秘密"}]}""")) {
            val result = AnalysisParser.parse(raw, "用户原文")
            assertEquals(Intent.ASK, result.intent)
            assertEquals("用户原文", result.searchQuery)
            assertTrue(result.operations.isEmpty())
        }
    }

    @Test fun skipsUnknownOperationsAndHandlesOptionalFields() {
        val result = AnalysisParser.parse("""{"intent":"remember","search_query":" ","operations":[null,{"op":"unknown"},{"op":"add","content":" "},{"op":"delete","target_id":12},{"op":"add","content":"用户下周看牙医。","category":"unknown","event":{"title":"牙医","start":"2026-10-17T15:00","all_day":false,"weekday":"周六"}}]}""", "原文")
        assertEquals("原文", result.searchQuery)
        assertEquals(2, result.operations.size)
        assertEquals(12L, result.operations[0].targetId)
        assertEquals(MemoryCategory.OTHER, result.operations[1].category)
        assertEquals("周六", result.operations[1].event?.weekday)
    }
}
