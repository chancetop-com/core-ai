package ai.core.server.knowledge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class KnowledgeSectionSplitterTest {
    @Test
    void splitsByHeadingsWithExactLineRanges() {
        var content = """
                intro line
                # Brand
                tone of voice
                ## Banned words
                never say free
                ### Austin
                no commercial jobs
                ## Contacts
                call us""";
        var sections = KnowledgeSectionSplitter.split("Acme", content);

        assertEquals(5, sections.size());
        assertNull(sections.get(0).headingPath());
        assertEquals(1, sections.get(0).startLine());
        assertEquals(1, sections.get(0).endLine());
        assertEquals("Brand", sections.get(1).headingPath());
        assertEquals(2, sections.get(1).startLine());
        assertEquals(3, sections.get(1).endLine());
        assertEquals("Brand > Banned words > Austin", sections.get(3).headingPath());
        assertEquals(6, sections.get(3).startLine());
        assertEquals(7, sections.get(3).endLine());
        assertEquals("Brand > Contacts", sections.get(4).headingPath());
        assertEquals(9, sections.get(4).endLine());
        assertTrue(sections.get(2).searchText().contains("never say free"));
        assertTrue(sections.get(2).searchText().startsWith("acme\n"));
    }

    @Test
    void ignoresHeadingsInsideFencedCode() {
        var content = """
                # Setup
                ```bash
                # not a heading
                echo hi
                ```
                #hashtag is not a heading
                """;
        var sections = KnowledgeSectionSplitter.split("t", content);

        assertEquals(1, sections.size());
        assertEquals("Setup", sections.get(0).headingPath());
        assertTrue(sections.get(0).content().contains("# not a heading"));
    }

    @Test
    void keepsOneSectionForEmptyContent() {
        var sections = KnowledgeSectionSplitter.split("Empty", "");

        assertEquals(1, sections.size());
        assertEquals(1, sections.get(0).startLine());
    }
}
