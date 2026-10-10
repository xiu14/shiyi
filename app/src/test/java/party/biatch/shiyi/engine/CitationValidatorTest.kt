package party.biatch.shiyi.engine

import org.junit.Assert.*
import org.junit.Test

class CitationValidatorTest {
    private val store = InMemoryMemoryStore()
    private val memories = listOf(store.seed("用户喜欢咖啡。"), store.seed("用户对青霉素过敏，这是需要长期保存的健康信息。"))

    @Test fun stripsOutOfBoundsMarkersAndRenumbersInFirstAppearanceOrder() {
        val result = CitationValidator.validate("过敏[2][1][2]，越界[-1][-2147483648][0][3][999999999999999999999]。", memories)
        assertEquals("过敏[1][2][1]，越界。", result.content)
        assertEquals(listOf(1, 2), result.citations.map { it.index })
        assertEquals(memories[1].id, result.citations[0].memoryId)
        assertEquals(memories[1].content.take(16), result.citations[0].summary)
        assertEquals(memories[1].createdAt, result.citations[0].recordedAt)
    }

    @Test fun validatesCombinedMarkersIndividually() {
        val result = CitationValidator.validate("事实[2,9,1,2]与[1，2]以及[ 0, 2 ]。", memories)
        assertEquals("事实[1][2][1]与[2][1]以及[1]。", result.content)
        assertEquals(listOf(1, 2), result.citations.map { it.index })
        assertEquals(listOf(memories[1].id, memories[0].id), result.citations.map { it.memoryId })
    }

    @Test fun singleCitationOfLaterMemoryBecomesOne() {
        val result = CitationValidator.validate("护照2027年8月到期 [2]。", memories)
        assertEquals("护照2027年8月到期 [1]。", result.content)
        assertEquals(listOf(1), result.citations.map { it.index })
    }

    @Test fun noRecordOnlyWhenRefusalHasNoValidCitation() {
        assertTrue(CitationValidator.validate("没有关于奶奶的记录。[9]", memories).noRecord)
        assertFalse(CitationValidator.validate("没有奶奶的记录，但有外婆的记忆[1]。", memories).noRecord)
        assertFalse(CitationValidator.validate("用户喜欢咖啡。", memories).noRecord)
        assertTrue(CitationValidator.validate("我没有关于这个的记录。", emptyList()).noRecord)
    }
}
