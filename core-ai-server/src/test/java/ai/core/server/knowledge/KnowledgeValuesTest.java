package ai.core.server.knowledge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * @author xander
 */
class KnowledgeValuesTest {
    @Test
    void normalizesPathToCanonicalMarkdownPath() {
        assertEquals("/brand/rules.md", KnowledgeValues.normalizePath("brand//rules.md"));
        assertEquals("/processes/order/fulfil.md", KnowledgeValues.normalizePath(" \\processes\\order\\fulfil "));
        assertEquals("/guides/README.MD", KnowledgeValues.normalizePath("/guides/README.MD"));
    }

    @Test
    void rejectsTraversalAndControlCharacters() {
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.normalizePath("/a/../b.md"));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.normalizePath("/a/./b.md"));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.normalizePath("/a/b\u0007.md"));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.normalizePath("  "));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.normalizePath("/" + "a".repeat(600)));
    }

    @Test
    void normalizesPrefixAndEnumerations() {
        assertNull(KnowledgeValues.normalizePrefix(" "));
        assertEquals("/site/", KnowledgeValues.normalizePrefix("site/"));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.normalizePrefix("/a/.."));
        assertEquals("Process", KnowledgeValues.docType("process"));
        assertEquals("Note", KnowledgeValues.docType(null));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.docType("WebPage"));
        assertEquals("PUBLIC", KnowledgeValues.visibility("public"));
        assertEquals("PRIVATE", KnowledgeValues.visibility(null));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.visibility("ORG"));
        assertEquals("DRAFT", KnowledgeValues.editableStatus("draft"));
        assertThrows(IllegalArgumentException.class, () -> KnowledgeValues.editableStatus("ARCHIVED"));
        assertEquals("rules", KnowledgeValues.titleFromPath("/brand/rules.md"));
    }
}
