package ai.core.server.replay.domain;

/**
 * Usage snapshot duplicated from the source span so the compare view does not
 * need a second trace lookup (and survives trace archiving).
 *
 * @author stephen
 */
public class ReplayUsage {
    public Long inputTokens;

    public Long outputTokens;

    public Long cachedTokens;

    public Double costUsd;

    public Long durationMs;
}
