package party.biatch.shiyi.data

object KeywordSearch {
    data class Tokens(val bigrams: List<String>, val singles: List<String>) {
        val candidates: List<String> get() = (bigrams + singles).distinct()
    }

    fun tokens(query: String): Tokens {
        val runs = query.lowercase(java.util.Locale.ROOT).codePoints().toArray()
        val singles = linkedSetOf<String>()
        val bigrams = linkedSetOf<String>()
        var previous: String? = null
        for (point in runs) {
            if (!Character.isLetterOrDigit(point)) {
                previous = null
                continue
            }
            val current = String(Character.toChars(point))
            singles += current
            previous?.let { bigrams += it + current }
            previous = current
        }
        return Tokens(bigrams.toList(), singles.toList())
    }

    fun score(content: String, tokens: Tokens): Int {
        val text = content.lowercase(java.util.Locale.ROOT)
        return tokens.bigrams.count { it in text }
    }

    internal fun singleScore(content: String, tokens: Tokens): Int {
        val text = content.lowercase(java.util.Locale.ROOT)
        return tokens.singles.count { it in text }
    }

    internal fun likePattern(token: String) = "%" + token.replace("\\", "\\\\")
        .replace("%", "\\%").replace("_", "\\_") + "%"
}
