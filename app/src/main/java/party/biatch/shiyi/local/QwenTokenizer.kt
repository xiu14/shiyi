package party.biatch.shiyi.local

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer

/**
 * Qwen3 的 byte-level BPE 分词器，复刻 tokenizer.json：NFC 规范化 → 正则切分 → 字节映射 → BPE。
 * 向量模型的 post_processor 会在末尾追加 <|endoftext|>，由调用方决定是否追加（[ENDOFTEXT]）。
 * 与 Python tokenizers 的一致性由 QwenTokenizerTest 对照标准答案验证。
 */
class QwenTokenizer(private val vocab: Map<String, Int>, merges: List<String>) {
    private val ranks: Map<String, Int> = HashMap<String, Int>(merges.size * 2).apply {
        merges.forEachIndexed { index, line -> put(line, index) }
    }
    private val cache = object : LinkedHashMap<String, IntArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>) = size > 4096
    }

    fun encode(text: String): IntArray {
        val out = ArrayList<Int>(text.length)
        var start = 0
        val matcher = ADDED_PATTERN.matcher(text)
        while (matcher.find()) {
            encodeOrdinary(text.substring(start, matcher.start()), out)
            out += ADDED_TOKENS.getValue(matcher.group())
            start = matcher.end()
        }
        encodeOrdinary(text.substring(start), out)
        return out.toIntArray()
    }

    private fun encodeOrdinary(segment: String, out: MutableList<Int>) {
        if (segment.isEmpty()) return
        val matcher = SPLIT.matcher(Normalizer.normalize(segment, Normalizer.Form.NFC))
        while (matcher.find()) {
            val piece = matcher.group()
            val ids = synchronized(cache) { cache[piece] } ?: bpe(piece).also { synchronized(cache) { cache[piece] = it } }
            ids.forEach { out += it }
        }
    }

    private fun bpe(piece: String): IntArray {
        val bytes = piece.toByteArray(Charsets.UTF_8)
        val symbols = ArrayList<String>(bytes.size)
        bytes.forEach { symbols += BYTE_TO_CHAR[it.toInt() and 0xFF].toString() }
        while (symbols.size > 1) {
            var best = -1
            var bestRank = Int.MAX_VALUE
            for (i in 0 until symbols.size - 1) {
                val rank = ranks[symbols[i] + " " + symbols[i + 1]] ?: continue
                if (rank < bestRank) { bestRank = rank; best = i }
            }
            if (best < 0) break
            val first = symbols[best]
            val second = symbols[best + 1]
            // 与 HF 实现一致：一次合并该 pair 在词内的所有不重叠出现
            var i = 0
            val merged = ArrayList<String>(symbols.size)
            while (i < symbols.size) {
                if (i < symbols.size - 1 && symbols[i] == first && symbols[i + 1] == second) {
                    merged += first + second; i += 2
                } else {
                    merged += symbols[i]; i += 1
                }
            }
            symbols.clear(); symbols.addAll(merged)
        }
        return IntArray(symbols.size) { vocab[symbols[it]] ?: error("词表缺少 token：${symbols[it]}") }
    }

    companion object {
        const val ENDOFTEXT = 151643

        /** tokenizer.json 的 added_tokens（Qwen3 向量与重排共用）。 */
        private val ADDED_TOKENS: Map<String, Int> = listOf(
            "<|endoftext|>", "<|im_start|>", "<|im_end|>", "<|object_ref_start|>", "<|object_ref_end|>",
            "<|box_start|>", "<|box_end|>", "<|quad_start|>", "<|quad_end|>", "<|vision_start|>", "<|vision_end|>",
            "<|vision_pad|>", "<|image_pad|>", "<|video_pad|>", "<tool_call>", "</tool_call>", "<|fim_prefix|>",
            "<|fim_middle|>", "<|fim_suffix|>", "<|fim_pad|>", "<|repo_name|>", "<|file_sep|>", "<tool_response>",
            "</tool_response>", "<think>", "</think>",
        ).withIndex().associate { (index, token) -> token to ENDOFTEXT + index }

        private val ADDED_PATTERN = java.util.regex.Pattern.compile(
            ADDED_TOKENS.keys.sortedByDescending { it.length }.joinToString("|") { java.util.regex.Pattern.quote(it) },
        )

        // Rust regex 的 \s 是 Unicode White_Space；Android 的 ICU 与 JVM 对 \s 的默认含义不同，这里显式列出。
        private const val WS = "\\t\\n\\u000B\\f\\r \\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"

        /** tokenizer.json pre_tokenizer 的 Split 正则（behavior=Isolated）。 */
        private val SPLIT = java.util.regex.Pattern.compile(
            "'(?:[sS]|[tT]|[rR][eE]|[vV][eE]|[mM]|[lL][lL]|[dD])" +
                "|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+" +
                "|\\p{N}" +
                "| ?[^$WS\\p{L}\\p{N}]+[\\r\\n]*" +
                "|[$WS]*[\\r\\n]+" +
                "|[$WS]+(?![^$WS])" +
                "|[$WS]+",
        )

        /** GPT-2 的 bytes_to_unicode：可打印字节映射到自身，其余映射到 256 起的码位。 */
        private val BYTE_TO_CHAR: CharArray = CharArray(256).also { table ->
            val printable = (33..126) + (161..172) + (174..255)
            var next = 256
            for (b in 0..255) table[b] = if (b in printable) b.toChar() else (next++).toChar()
        }

        fun load(vocabFile: File, mergesFile: File): QwenTokenizer {
            val vocab = Json.parseToJsonElement(vocabFile.readText()).jsonObject
                .mapValuesTo(HashMap(200_000)) { it.value.jsonPrimitive.int }
            val merges = mergesFile.useLines { lines -> lines.filter { it.isNotEmpty() && !it.startsWith("#version") }.toList() }
            return QwenTokenizer(vocab, merges)
        }
    }
}
