package ai.core.server.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class KnowledgeSearchTermsTest {
    @Test
    void keepsIdentifiersPhrasesNegationsAndCjkVerbatim() {
        var terms = KnowledgeSearchTerms.parse("\"partial refund\" refund-assistant 跨境 不要用 ERR_409, retry!");
        assertEquals(List.of("partial refund", "refund-assistant", "跨境", "不要用", "err_409", "retry"),
            KnowledgeSearchTerms.texts(terms));
        assertTrue(terms.get(0).phrase());
        assertFalse(terms.get(0).asciiWord());
        assertFalse(terms.get(1).asciiWord());
        assertFalse(terms.get(2).asciiWord());
        assertTrue(terms.get(5).asciiWord());
    }

    @Test
    void deduplicatesAndCapsAtMaxTerms() {
        var terms = KnowledgeSearchTerms.parse("a1 a2 a3 a4 a5 a6 a7 a8 a9 a10 a1");
        assertEquals(KnowledgeSearchTerms.MAX_TERMS, terms.size());
        assertEquals(List.of("a1", "a2", "a3", "a4", "a5", "a6", "a7", "a8"), KnowledgeSearchTerms.texts(terms));
    }

    @Test
    void handlesBlankAndUnclosedQuotes() {
        assertTrue(KnowledgeSearchTerms.parse("   ").isEmpty());
        var terms = KnowledgeSearchTerms.parse("\"order refund");
        assertEquals(List.of("order refund"), KnowledgeSearchTerms.texts(terms));
    }
}
