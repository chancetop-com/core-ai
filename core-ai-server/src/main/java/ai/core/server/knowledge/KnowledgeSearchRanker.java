package ai.core.server.knowledge;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic, transparent section ranker for {@code knowledge_grep}: prioritizes sections matching the most query
 * terms (strict AND matches naturally outrank partial matches), boosts title/path and heading matches over body-only
 * matches, deduplicates per document (allowing a second strong section from the top document), and extracts a tight
 * line window around the best matching line.
 *
 * @author xander
 */
public final class KnowledgeSearchRanker {
    private static final double TITLE_WEIGHT = 3.0;
    private static final double HEADING_WEIGHT = 2.0;
    private static final double BODY_WEIGHT = 1.0;
    private static final double FULL_QUERY_BONUS = 2.0;
    private static final double SECOND_SECTION_RATIO = 0.7;
    private static final int WINDOW_BEFORE = 3;
    private static final int WINDOW_AFTER = 5;
    private static final int MAX_SNIPPET_CHARS = 700;
    private static final int MAX_LINE_CHARS = 220;

    public static Result rank(String query, List<KnowledgeSearchTerms.Term> terms, List<Candidate> candidates, boolean partialMatch, int limit) {
        if (terms.isEmpty()) return new Result(List.of(), true, 0, hint(0, 0, true, false));
        var normalizedQuery = normalize(query).strip();
        var phrase = normalizedQuery.length() >= 4 && normalizedQuery.length() <= 80 && terms.size() > 1 ? normalizedQuery : null;
        var scored = new ArrayList<Scored>(candidates.size());
        for (var candidate : candidates) {
            var item = score(candidate, terms, phrase);
            if (item.matchedTerms > 0) scored.add(item);
        }
        scored.sort(Comparator.comparingInt((Scored s) -> s.matchedTerms).reversed()
            .thenComparing(Comparator.comparingDouble((Scored s) -> s.score).reversed())
            .thenComparing(s -> Boolean.TRUE.equals(s.candidate.pinned()) ? 0 : 1)
            .thenComparing((Scored s) -> s.candidate.updatedAt(), Comparator.nullsLast(Comparator.reverseOrder())));
        var hits = dedupe(scored, limit, terms);
        double bestCoverage = scored.isEmpty() ? 0 : round((double) scored.getFirst().matchedTerms / terms.size());
        boolean weak = hits.isEmpty() || partialMatch;
        int matched = scored.isEmpty() ? 0 : scored.getFirst().matchedTerms;
        return new Result(hits, weak, bestCoverage, weak ? hint(matched, terms.size(), hits.isEmpty(), partialMatch) : null);
    }

    private static Scored score(Candidate candidate, List<KnowledgeSearchTerms.Term> terms, String phrase) {
        var title = normalize(candidate.title());
        var path = normalize(candidate.path());
        var heading = normalize(candidate.headingPath());
        var body = normalize(candidate.content());
        int matched = 0;
        double score = 0;
        for (var term : terms) {
            var text = term.text();
            boolean inTitle = title.contains(text) || path.contains(text);
            boolean inHeading = heading.contains(text);
            boolean inBody = body.contains(text);
            if (!inTitle && !inHeading && !inBody) continue;
            matched++;
            if (inTitle) score += TITLE_WEIGHT;
            if (inHeading) score += HEADING_WEIGHT;
            if (inBody) score += BODY_WEIGHT;
        }
        if (matched == 0 && candidate.rawHits() > 0) {
            matched = Math.min(terms.size(), candidate.rawHits());
            score = matched * BODY_WEIGHT;
        }
        if (phrase != null && (body.contains(phrase) || heading.contains(phrase) || title.contains(phrase))) {
            score += FULL_QUERY_BONUS;
        }
        return new Scored(candidate, matched, score);
    }

    private static List<Hit> dedupe(List<Scored> scored, int limit, List<KnowledgeSearchTerms.Term> terms) {
        var hits = new ArrayList<Hit>();
        var seenDocs = new HashSet<String>();
        String topDoc = null;
        double topScore = 0;
        boolean secondAdded = false;
        for (var item : scored) {
            if (hits.size() >= limit) break;
            var docId = item.candidate.documentId();
            if (seenDocs.add(docId)) {
                if (topDoc == null) {
                    topDoc = docId;
                    topScore = item.score;
                }
                hits.add(hit(item, terms));
            } else if (!secondAdded && docId.equals(topDoc) && item.score >= topScore * SECOND_SECTION_RATIO) {
                secondAdded = true;
                hits.add(hit(item, terms));
            }
        }
        return hits;
    }

    private static Hit hit(Scored scored, List<KnowledgeSearchTerms.Term> terms) {
        var candidate = scored.candidate;
        var lines = (candidate.content() == null ? "" : candidate.content()).split("\n", -1);
        int best = 0;
        int bestCount = -1;
        for (int i = 0; i < lines.length; i++) {
            var lower = normalize(lines[i]);
            int count = 0;
            for (var term : terms) {
                if (lower.contains(term.text())) count++;
            }
            if (count > bestCount) {
                bestCount = count;
                best = i;
            }
        }
        int from = Math.max(0, best - WINDOW_BEFORE);
        int to = Math.min(lines.length - 1, best + WINDOW_AFTER);
        var snippet = new StringBuilder();
        int lastIncluded = from;
        for (int i = from; i <= to; i++) {
            var line = lines[i].length() > MAX_LINE_CHARS ? lines[i].substring(0, MAX_LINE_CHARS) + "…" : lines[i];
            if (snippet.length() + line.length() > MAX_SNIPPET_CHARS && i > best) break;
            if (!snippet.isEmpty()) snippet.append('\n');
            snippet.append(line);
            lastIncluded = i;
        }
        int startLine = candidate.startLine() + from;
        int endLine = candidate.startLine() + lastIncluded;
        double coverage = terms.isEmpty() ? 0 : round((double) scored.matchedTerms / terms.size());
        return new Hit(candidate, snippet.toString().strip(), startLine, endLine, round(scored.score), coverage);
    }

    private static String hint(int matchedTerms, int totalTerms, boolean empty, boolean partialMatch) {
        if (totalTerms == 0) return "no searchable keywords in the query; pass 1-4 specific keywords separated by spaces";
        if (empty) {
            return "no document matched; browse the space index with knowledge_ls or retry once with synonyms, then answer NOT_FOUND";
        }
        if (partialMatch) {
            return "partial match: no section contained all " + totalTerms + " keywords (best matched " + matchedTerms
                + "); check the snippet, refine once with synonyms or knowledge_ls, and answer NOT_FOUND if not covered";
        }
        return null;
    }

    private static String normalize(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }

    private KnowledgeSearchRanker() {
    }

    public record Candidate(String sectionId, String kbId, String documentId, String path, String title, Integer version, String managedBy,
                            LocalDate staleAfter, ZonedDateTime verifiedAt, Boolean pinned, ZonedDateTime updatedAt, String headingPath,
                            String content, int startLine, int endLine, int rawHits) {
    }

    public record Hit(Candidate candidate, String snippet, int snippetStartLine, int snippetEndLine, double score, double coverage) {
    }

    public record Result(List<Hit> hits, boolean weakMatch, double bestCoverage, String hint) {
    }

    private record Scored(Candidate candidate, int matchedTerms, double score) {
    }
}
