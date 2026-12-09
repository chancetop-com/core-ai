package ai.core.server.knowledge;

import ai.core.server.knowledge.store.KnowledgeSearchLog;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentStore;
import ai.core.server.knowledge.store.PgKnowledgePinnedRow;
import ai.core.server.knowledge.store.PgKnowledgeSearchStore;
import ai.core.server.knowledge.store.PgKnowledgeSectionHitRow;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Read side shared by the REST API, core-ai-cli and in-process chat tools: space index listing, strict-AND-first
 * keyword search with partial fallback, line-addressed reads with resolved internal links, and pinned documents.
 * Every call re-checks live access, and searches are logged to {@code knowledge.search_logs}.
 *
 * @author xander
 */
public class KnowledgeSearchService {
    public static final int DEFAULT_LIMIT = 8;
    public static final int MAX_LIMIT = 20;
    public static final int DEFAULT_MAX_LINES = 200;
    public static final int MAX_LINES = 400;
    public static final int MAX_READ_CHARS = 16_000;
    static final int MAX_QUERY_LENGTH = 500;
    private static final int CANDIDATES_PER_SPACE = 120;
    private static final int MAX_LOGGED_DOCS = 10;
    private static final int MAX_LINKS = 20;
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\[[^\\]]+]\\(([^)\\s]+)\\)");
    private static final Logger LOGGER = LoggerFactory.getLogger(KnowledgeSearchService.class);

    public static String citation(String kbId, String docId, int version, int startLine, int endLine) {
        return "kb:" + kbId + ":" + docId + "@v" + version + "#L" + startLine + "-L" + endLine;
    }

    static ReadSlice slice(String content, int startLine, int maxLines) {
        var lines = (content == null ? "" : content).split("\n", -1);
        int total = lines.length;
        int start = Math.max(1, startLine);
        int limit = Math.max(1, Math.min(MAX_LINES, maxLines));
        if (start > total) return new ReadSlice(List.of(), start, start - 1, total, null);
        var selected = new ArrayList<String>();
        int chars = 0;
        int index = start - 1;
        while (index < total && selected.size() < limit) {
            var line = lines[index];
            int nextChars = chars + line.length() + 1;
            if (nextChars > MAX_READ_CHARS && !selected.isEmpty()) break;
            selected.add(line);
            chars = nextChars;
            index++;
        }
        int end = start + selected.size() - 1;
        Integer next = end < total ? end + 1 : null;
        return new ReadSlice(selected, start, end, total, next);
    }

    static List<String> extractInternalLinkPaths(List<String> lines, String currentPath) {
        if (lines == null || lines.isEmpty()) return List.of();
        var paths = new LinkedHashSet<String>();
        for (var line : lines) {
            var matcher = MARKDOWN_LINK.matcher(line);
            while (matcher.find() && paths.size() < MAX_LINKS) {
                var target = matcher.group(1);
                if (target == null || !target.startsWith("/") || target.startsWith("//")) continue;
                int anchor = target.indexOf('#');
                if (anchor >= 0) target = target.substring(0, anchor);
                int queryIdx = target.indexOf('?');
                if (queryIdx >= 0) target = target.substring(0, queryIdx);
                if (target.isBlank()) continue;
                try {
                    var normalized = KnowledgeValues.normalizePath(target);
                    if (!normalized.equals(currentPath)) paths.add(normalized);
                } catch (IllegalArgumentException e) {
                    LOGGER.debug("ignoring invalid internal link path={}", target, e);
                }
            }
        }
        return new ArrayList<>(paths);
    }

    private static KnowledgeSearchRanker.Candidate candidate(PgKnowledgeSectionHitRow row) {
        return new KnowledgeSearchRanker.Candidate(row.sectionId, row.kbId, row.documentId, row.path, row.title, row.version, row.managedBy,
            row.staleAfter, row.verifiedAt, row.pinned, row.updatedAt, row.headingPath, row.content,
            row.startLine == null ? 1 : row.startLine, row.endLine == null ? 1 : row.endLine,
            row.rawHits == null ? 0 : row.rawHits);
    }

    @Inject
    KnowledgeBaseService baseService;
    @Inject
    PgKnowledgeDocumentStore documentStore;
    @Inject
    PgKnowledgeSearchStore searchStore;

    public SearchResult search(SearchRequest request) {
        if (request.kbIds() == null || request.kbIds().isEmpty()) throw new BadRequestException("at least one knowledge space is required");
        var query = request.query() == null ? "" : request.query().strip();
        if (query.isEmpty()) throw new BadRequestException("query is required");
        if (query.length() > MAX_QUERY_LENGTH) throw new BadRequestException("query is longer than " + MAX_QUERY_LENGTH + " characters");
        int limit = request.limit() == null ? DEFAULT_LIMIT : Math.max(1, Math.min(MAX_LIMIT, request.limit()));
        var accessible = new ArrayList<KnowledgeBaseService.Access>(request.kbIds().size());
        for (var kbId : request.kbIds()) {
            accessible.add(baseService.get(request.userId(), kbId, KnowledgeRole.VIEWER, request.channel()));
        }
        var terms = KnowledgeSearchTerms.parse(query);
        var texts = KnowledgeSearchTerms.texts(terms);
        long startedAt = System.nanoTime();
        var candidates = new ArrayList<KnowledgeSearchRanker.Candidate>();
        boolean partialMatch = false;
        if (!terms.isEmpty()) {
            var prefix = prefix(request.prefix());
            collectCandidates(accessible, prefix, blankToNull(request.excludeDocId()), terms, true, candidates);
            if (candidates.isEmpty() && terms.size() > 1) {
                partialMatch = true;
                collectCandidates(accessible, prefix, blankToNull(request.excludeDocId()), terms, false, candidates);
            }
        }
        var ranked = KnowledgeSearchRanker.rank(query, terms, candidates, partialMatch, limit);
        int latencyMs = (int) ((System.nanoTime() - startedAt) / 1_000_000);
        log(request, accessible, query, texts, ranked, latencyMs);
        var names = new LinkedHashMap<String, String>();
        for (var access : accessible) names.put(access.base().id, access.base().name);
        return new SearchResult(query, texts, ranked, names);
    }

    public ReadResult read(ReadRequest request) {
        var access = baseService.get(request.userId(), request.kbId(), KnowledgeRole.VIEWER, request.channel());
        var doc = resolve(request.kbId(), request.docId(), request.path());
        boolean published = KnowledgeValues.DOC_PUBLISHED.equals(doc.status);
        boolean canSeeDrafts = !request.publishedOnly() && access.role().atLeast(KnowledgeRole.EDITOR);
        if (KnowledgeValues.DOC_ARCHIVED.equals(doc.status) || !published && !canSeeDrafts) {
            throw new NotFoundException("document not found, id=" + doc.id);
        }
        String content = doc.content;
        String path = doc.path;
        String title = doc.title;
        int version = doc.version;
        if (request.version() != null && !request.version().equals(doc.version)) {
            var revision = documentStore.getRevision(doc.id, request.version())
                .orElseThrow(() -> new NotFoundException("document revision not found, id=" + doc.id + ", version=" + request.version()));
            content = revision.content;
            path = revision.path;
            title = revision.title;
            version = revision.version;
        }
        int startLine = request.startLine() == null ? 1 : request.startLine();
        int maxLines = request.maxLines() == null ? DEFAULT_MAX_LINES : request.maxLines();
        var slice = slice(content, startLine, maxLines);
        var links = resolveInternalLinks(access.base().id, slice.lines(), path);
        if (version == doc.version && request.channel() != KnowledgeChannel.WEB) {
            searchStore.recordRead(doc.id, ZonedDateTime.now());
        }
        return new ReadResult(access.base().id, access.base().name, doc, path, title, version, slice, links);
    }

    public List<PgKnowledgeDocumentRow> list(String userId, String kbId, String prefix, KnowledgeChannel channel) {
        var access = baseService.get(userId, kbId, KnowledgeRole.VIEWER, channel);
        return documentStore.list(access.base().id, prefix(prefix), List.of(KnowledgeValues.DOC_PUBLISHED));
    }

    public List<PgKnowledgePinnedRow> pinned(String userId, String kbId, KnowledgeChannel channel) {
        var access = baseService.get(userId, kbId, KnowledgeRole.VIEWER, channel);
        return searchStore.pinned(access.base().id, KnowledgeValues.DOC_PUBLISHED);
    }

    public Map<String, List<String>> pinnedPaths(List<String> kbIds) {
        var result = new LinkedHashMap<String, List<String>>();
        for (var row : searchStore.pinnedPaths(kbIds, KnowledgeValues.DOC_PUBLISHED)) {
            result.computeIfAbsent(row.kbId, key -> new ArrayList<>()).add(row.path);
        }
        return result;
    }

    private void collectCandidates(List<KnowledgeBaseService.Access> accessible, String prefix, String excludeDocId,
                                   List<KnowledgeSearchTerms.Term> terms, boolean requireAll, List<KnowledgeSearchRanker.Candidate> out) {
        for (var access : accessible) {
            var rows = searchStore.candidates(new PgKnowledgeSearchStore.CandidateQuery(access.base().id, KnowledgeValues.DOC_PUBLISHED,
                prefix, excludeDocId, terms, requireAll, CANDIDATES_PER_SPACE));
            for (var row : rows) out.add(candidate(row));
        }
    }

    private List<LinkedDocument> resolveInternalLinks(String kbId, List<String> lines, String currentPath) {
        var linkPaths = extractInternalLinkPaths(lines, currentPath);
        if (linkPaths.isEmpty()) return List.of();
        var rows = searchStore.resolveLinks(kbId, linkPaths, KnowledgeValues.DOC_PUBLISHED);
        if (rows.isEmpty()) return List.of();
        var byPath = new LinkedHashMap<String, LinkedDocument>(rows.size());
        for (var row : rows) {
            byPath.put(row.path, new LinkedDocument(row.id, row.path, row.title));
        }
        var ordered = new ArrayList<LinkedDocument>(byPath.size());
        for (var linkPath : linkPaths) {
            var target = byPath.get(linkPath);
            if (target != null) ordered.add(target);
        }
        return ordered;
    }

    private PgKnowledgeDocumentRow resolve(String kbId, String docId, String path) {
        PgKnowledgeDocumentRow doc;
        if (docId != null && !docId.isBlank()) {
            doc = documentStore.get(docId.strip()).orElse(null);
        } else if (path != null && !path.isBlank()) {
            String normalized;
            try {
                normalized = KnowledgeValues.normalizePath(path);
            } catch (IllegalArgumentException e) {
                throw new BadRequestException(e.getMessage(), "BAD_REQUEST", e);
            }
            doc = documentStore.findActiveByPath(kbId, normalized, KnowledgeValues.DOC_ARCHIVED).orElse(null);
        } else {
            throw new BadRequestException("doc_id or path is required");
        }
        if (doc == null || !kbId.equals(doc.kbId)) {
            throw new NotFoundException("document not found, " + (docId != null && !docId.isBlank() ? "id=" + docId : "path=" + path));
        }
        return doc;
    }

    private void log(SearchRequest request, List<KnowledgeBaseService.Access> accessible, String query, List<String> terms,
                     KnowledgeSearchRanker.Result ranked, int latencyMs) {
        var now = ZonedDateTime.now();
        var parsedTerms = String.join(" ", terms);
        for (var access : accessible) {
            var kbId = access.base().id;
            var docIds = new ArrayList<String>();
            for (var hit : ranked.hits()) {
                var candidate = hit.candidate();
                if (kbId.equals(candidate.kbId()) && !docIds.contains(candidate.documentId()) && docIds.size() < MAX_LOGGED_DOCS) {
                    docIds.add(candidate.documentId());
                }
            }
            try {
                searchStore.insertLog(new KnowledgeSearchLog(UUID.randomUUID().toString(), kbId, request.channel().source, request.userId(),
                    request.agentId(), request.sessionId(), query, parsedTerms, docIds.size(), docIds.isEmpty() ? null : String.join(",", docIds),
                    latencyMs, now));
            } catch (RuntimeException e) {
                LOGGER.warn("failed to record knowledge search log, kbId={}", kbId, e);
            }
        }
    }

    private String prefix(String raw) {
        try {
            return KnowledgeValues.normalizePrefix(raw);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage(), "BAD_REQUEST", e);
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    public record SearchRequest(String userId, List<String> kbIds, String query, String prefix, String excludeDocId, Integer limit,
                                KnowledgeChannel channel, String agentId, String sessionId) {
    }

    public record SearchResult(String query, List<String> parsedTerms, KnowledgeSearchRanker.Result ranked, Map<String, String> spaceNames) {
    }

    public record ReadRequest(String userId, String kbId, String docId, String path, Integer version, Integer startLine, Integer maxLines,
                              KnowledgeChannel channel, boolean publishedOnly) {
    }

    public record ReadSlice(List<String> lines, int startLine, int endLine, int totalLines, Integer nextStartLine) {
    }

    public record LinkedDocument(String docId, String path, String title) {
    }

    public record ReadResult(String kbId, String kbName, PgKnowledgeDocumentRow document, String path, String title, int version,
                             ReadSlice slice, List<LinkedDocument> links) {
    }
}
