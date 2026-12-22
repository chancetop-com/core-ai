package ai.core.server.file;

import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileShortIdTest {
    private static final String FORMAT = "f_[0-9a-hjkmnp-tv-z]{10}";

    @Test
    void generatedIdsAreShortLowercaseAndUnambiguous() {
        var ids = new HashSet<String>();
        for (int i = 0; i < 1000; i++) {
            var id = FileShortId.next();
            assertTrue(id.matches(FORMAT), id);
            assertEquals(FileShortId.PREFIX.length() + FileShortId.RANDOM_LENGTH, id.length());
            ids.add(id);
        }
        assertEquals(1000, ids.size());
    }

    @Test
    void onlyThePrefixDistinguishesShortIdsFromRecordIds() {
        assertTrue(FileShortId.isShortId(FileShortId.next()));
        assertFalse(FileShortId.isShortId("ac741630-592b-467f-ae02-6826b34b3352"));
        assertFalse(FileShortId.isShortId(""));
        assertFalse(FileShortId.isShortId(null));
    }
}
