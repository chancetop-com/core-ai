package ai.core.server.trace.domain;

/**
 * Aggregation view for trace facet counts: $group emits the facet value as _id.
 *
 * @author Xander
 */
public class TraceFacetRow {
    public String value;

    public Long count;
}
