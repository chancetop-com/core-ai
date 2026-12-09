package ai.core.server.knowledge;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Splits Markdown into heading-scoped sections with 1-based line ranges; headings inside fenced code are ignored.
 *
 * @author xander
 */
public final class KnowledgeSectionSplitter {
    private static final int MAX_HEADING_LEVEL = 6;

    public static List<Section> split(String title, String content) {
        var lines = (content == null ? "" : content).split("\r?\n", -1);
        var sections = new ArrayList<Section>();
        var headings = new String[MAX_HEADING_LEVEL];
        var buffer = new StringBuilder();
        String currentHeading = null;
        int sectionStart = 1;
        boolean inFence = false;
        String fenceMarker = null;
        for (int i = 0; i < lines.length; i++) {
            var line = lines[i];
            var trimmed = line.stripLeading();
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                var marker = trimmed.substring(0, 3);
                if (!inFence) {
                    inFence = true;
                    fenceMarker = marker;
                } else if (marker.equals(fenceMarker)) {
                    inFence = false;
                    fenceMarker = null;
                }
            } else if (!inFence) {
                int level = headingLevel(trimmed);
                if (level > 0) {
                    addSection(sections, title, currentHeading, buffer, sectionStart, i);
                    headings[level - 1] = trimmed.substring(level).trim();
                    for (int j = level; j < MAX_HEADING_LEVEL; j++) headings[j] = null;
                    currentHeading = headingPath(headings);
                    sectionStart = i + 1;
                }
            }
            if (!buffer.isEmpty()) buffer.append('\n');
            buffer.append(line);
        }
        addSection(sections, title, currentHeading, buffer, sectionStart, lines.length);
        if (sections.isEmpty()) {
            sections.add(new Section(0, null, "", searchText(title, null, ""), 1, Math.max(1, lines.length)));
        }
        return sections;
    }

    static String searchText(String title, String headingPath, String content) {
        var text = (title == null ? "" : title) + "\n" + (headingPath == null ? "" : headingPath) + "\n" + (content == null ? "" : content);
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static void addSection(List<Section> sections, String title, String heading, StringBuilder buffer, int startLine, int endLine) {
        if (endLine < startLine) {
            buffer.setLength(0);
            return;
        }
        var content = buffer.toString();
        buffer.setLength(0);
        if (heading == null && content.isBlank()) return;
        sections.add(new Section(sections.size(), heading, content, searchText(title, heading, content), startLine, endLine));
    }

    private static int headingLevel(String line) {
        int level = 0;
        while (level < line.length() && line.charAt(level) == '#') level++;
        if (level == 0 || level > MAX_HEADING_LEVEL) return 0;
        if (level < line.length() && line.charAt(level) != ' ' && line.charAt(level) != '\t') return 0;
        return level;
    }

    private static String headingPath(String[] headings) {
        var parts = new ArrayList<String>();
        for (var heading : headings) {
            if (heading != null && !heading.isEmpty()) parts.add(heading);
        }
        return parts.isEmpty() ? null : String.join(" > ", parts);
    }

    private KnowledgeSectionSplitter() {
    }

    public record Section(int ordinal, String headingPath, String content, String searchText, int startLine, int endLine) {
    }
}
