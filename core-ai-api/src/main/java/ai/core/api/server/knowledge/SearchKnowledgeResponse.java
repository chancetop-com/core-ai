package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.util.List;

/**
 * Ranked hits plus the parsed keywords; {@code weak_match} with a {@code hint} tells callers to refine once and then stop.
 *
 * @author xander
 */
public class SearchKnowledgeResponse {
    @Property(name = "query")
    public String query;

    @Property(name = "parsed_terms")
    public List<String> parsedTerms;

    @Property(name = "hits")
    public List<KnowledgeSearchHitView> hits;

    @Property(name = "weak_match")
    public Boolean weakMatch;

    @Property(name = "best_coverage")
    public Double bestCoverage;

    @Property(name = "hint")
    public String hint;
}
