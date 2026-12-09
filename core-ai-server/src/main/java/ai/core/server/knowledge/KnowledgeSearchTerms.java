package ai.core.server.knowledge;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Splits a search query into at most {@link #MAX_TERMS} clean terms without stopword tables or CJK n-gram splitting.
 * Quoted phrases stay intact, identifiers such as {@code refund-assistant} or {@code ERR_409} stay intact, and outer
 * punctuation is trimmed so the caller (an LLM agent or user) gets predictable, ripgrep-like matching.
 *
 * @author xander
 */
public final class KnowledgeSearchTerms {
    public static final int MAX_TERMS = 8;

    public static List<Term> parse(String query) {
        if (query == null || query.isBlank()) return List.of();
        var normalized = Normalizer.normalize(query, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var seen = new LinkedHashSet<Term>();
        int i = 0;
        int len = normalized.length();
        while (i < len && seen.size() < MAX_TERMS) {
            while (i < len && Character.isWhitespace(normalized.charAt(i))) i++;
            if (i >= len) break;
            if (normalized.charAt(i) == '"') {
                int end = normalized.indexOf('"', i + 1);
                var raw = end > i ? normalized.substring(i + 1, end) : normalized.substring(i + 1);
                addTerm(seen, raw, true);
                i = end > i ? end + 1 : len;
            } else {
                int start = i;
                while (i < len && !Character.isWhitespace(normalized.charAt(i)) && normalized.charAt(i) != '"') i++;
                addTerm(seen, normalized.substring(start, i), false);
            }
        }
        return new ArrayList<>(seen);
    }

    public static List<String> texts(List<Term> terms) {
        var texts = new ArrayList<String>(terms.size());
        for (var term : terms) texts.add(term.text());
        return texts;
    }

    public static boolean isAsciiWord(String text) {
        if (text == null || text.length() < 2) return false;
        boolean hasLetter = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 'a' && c <= 'z') {
                hasLetter = true;
            } else if (c < '0' || c > '9') {
                return false;
            }
        }
        return hasLetter;
    }

    private static void addTerm(Set<Term> seen, String raw, boolean quoted) {
        var cleaned = quoted ? raw.strip() : trimPunctuation(raw);
        if (cleaned.isEmpty()) return;
        seen.add(new Term(cleaned, quoted, isAsciiWord(cleaned)));
    }

    private static String trimPunctuation(String token) {
        int start = 0;
        int end = token.length();
        while (start < end && isEdgePunctuation(token.charAt(start))) start++;
        while (end > start && isEdgePunctuation(token.charAt(end - 1))) end--;
        return token.substring(start, end);
    }

    private static boolean isEdgePunctuation(char c) {
        return c == ',' || c == ';' || c == ':' || c == '!' || c == '?' || c == '(' || c == ')'
            || c == '[' || c == ']' || c == '{' || c == '}' || c == '\'' || c == '`'
            || c == '，' || c == '。' || c == '；' || c == '：' || c == '！' || c == '？'
            || c == '（' || c == '）' || c == '【' || c == '】' || c == '“' || c == '”';
    }

    private KnowledgeSearchTerms() {
    }

    public record Term(String text, boolean phrase, boolean asciiWord) {
    }
}
