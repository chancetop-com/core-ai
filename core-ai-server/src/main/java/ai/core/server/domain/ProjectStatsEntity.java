package ai.core.server.domain;

/**
 * Cached cost snapshot of a project, stored in its own collection. A separate @Collection entity
 * (rather than an embedded field on {@link Project}) because core-ng only generates codecs for
 * registered entities — partial updates like {@code $set} on a nested class instance would fail
 * with "Can't find a codec". Recomputed by the stats refresh job whenever the project is dirty.
 *
 * @author stephen
 */
public class ProjectStatsEntity {
    public String id;   // project id

    public ProjectStatsData stats;
}
