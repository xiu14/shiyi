package party.biatch.shiyi.data

import org.junit.Assert.*
import org.junit.Test

class KeywordSearchTest {
    @Test fun chineseBigramsRankContiguousMatchesFirst() {
        val tokens = KeywordSearch.tokens("喜欢咖啡")
        assertEquals(listOf("喜欢", "欢咖", "咖啡"), tokens.bigrams)
        assertEquals(listOf("喜", "欢", "咖", "啡"), tokens.singles)
        assertEquals(3, KeywordSearch.score("我喜欢咖啡", tokens))
        assertEquals(2, KeywordSearch.score("喜欢喝咖啡", tokens))
        assertEquals(0, KeywordSearch.score("咖和啡", tokens))
    }

    @Test fun punctuationSeparatesRunsAndDuplicatesCountOnce() {
        assertEquals(listOf("咖啡", "北京"), KeywordSearch.tokens("咖啡，北京").bigrams)
        val tokens = KeywordSearch.tokens("哈哈哈")
        assertEquals(listOf("哈哈"), tokens.bigrams)
        assertEquals(1, KeywordSearch.score("哈哈哈哈", tokens))
        assertEquals(1, KeywordSearch.singleScore("茶", KeywordSearch.tokens("茶")))
        assertTrue(KeywordSearch.tokens(" % _ \n").candidates.isEmpty())
    }

    @Test fun handlesCaseAndUnicodeCodePoints() {
        assertEquals(1, KeywordSearch.score("AB", KeywordSearch.tokens("ab")))
        assertEquals(listOf("𠮷野"), KeywordSearch.tokens("𠮷野").bigrams)
        assertEquals("%a\\%\\_\\\\%", KeywordSearch.likePattern("a%_\\"))
    }
}
