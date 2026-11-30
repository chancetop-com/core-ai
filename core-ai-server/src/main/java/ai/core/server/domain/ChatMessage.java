package ai.core.server.domain;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author Xander
 */
public class ChatMessage {
    public String id;

    public String sessionId;

    public Long seq;

    // user | agent
    public String role;

    public String content;

    public String thinking;

    /** One entry per model round; `thinking` keeps the joined text for older clients. */
    public List<ThinkingRecord> thinkingBlocks;

    public List<ToolCallRecord> tools;

    public SandboxRecord sandbox;

    public CompressionRecord compression;

    public List<EventRecord> events;

    // optional pointer for debug jump, not indexed
    public String traceId;

    public ZonedDateTime createdAt;

    public static class ThinkingRecord {
        public String text;

        public Long durationMs;
    }

    public static class ToolCallRecord {
        public String callId;

        public String name;

        public String arguments;

        public String result;

        public String status;

        public String toolType;

        public String parentCallId;

        public Long durationMs;
    }

    public static class SandboxRecord {
        public String sandboxId;

        public String sandboxType;

        public String message;

        public Long durationMs;

        public String hostname;

        public String ip;

        public String image;
    }

    public static class CompressionRecord {
        public Integer beforeCount;

        public Integer afterCount;

        public Integer contextTokens;

        public Integer afterContextTokens;

        public Integer maxContextTokens;

        public Double triggerThreshold;
    }

    public static class EventRecord {
        public String name;

        public String data;

        public String card;

        public String callId;
    }
}
