package party.biatch.shiyi.engine

import party.biatch.shiyi.domain.Citation
import party.biatch.shiyi.domain.Memory

data class ValidatedAnswer(
    val content: String,
    val citations: List<Citation>,
    val noRecord: Boolean,
)

object CitationValidator {
    private val marker = Regex("\\[\\s*([+-]?[0-9]+(?:\\s*[,，]\\s*[+-]?[0-9]+)*)\\s*]")
    private val noRecordPattern = Regex("没有[^。！？\\n]*记录")

    /** 有效引用按首次出现的顺序重新编号为 1..k（正文同步替换），界面上的引用胶囊才是连续的 ①②③。 */
    fun validate(answer: String, memories: List<Memory>): ValidatedAnswer {
        val citations = linkedMapOf<Int, Citation>()  // 原编号 → 重排后的引用
        val content = marker.replace(answer) { match ->
            match.groupValues[1].split(',', '，').mapNotNull { part ->
                val index = part.trim().toIntOrNull() ?: return@mapNotNull null
                if (index < 1) return@mapNotNull null
                val memory = memories.getOrNull(index - 1) ?: return@mapNotNull null
                val citation = citations.getOrPut(index) {
                    Citation(citations.size + 1, memory.id, memory.content.take(16), memory.createdAt)
                }
                "[${citation.index}]"
            }.joinToString("")
        }
        return ValidatedAnswer(
            content, citations.values.toList(), citations.isEmpty() && noRecordPattern.containsMatchIn(content),
        )
    }
}
