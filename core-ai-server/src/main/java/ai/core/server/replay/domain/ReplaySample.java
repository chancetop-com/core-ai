package ai.core.server.replay.domain;

/**
 * One execution result of a replay run variant. Output is the AssistantMessage JSON
 * of the first choice (same shape as the original span output) so the compare view
 * can diff like for like.
 *
 * @author stephen
 */
public class ReplaySample {
    public Integer index;

    public ReplaySampleStatus status;

    public String output;

    public Long inputTokens;

    public Long outputTokens;

    public Double costUsd;

    public Long durationMs;

    public String errorMessage;

    public String replayTraceId;
}
