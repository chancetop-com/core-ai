package ai.core.cli.appserver;

import ai.core.session.SessionPersistence;
import ai.core.session.transcript.TranscriptRecord;
import ai.core.session.transcript.TranscriptStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UsageApiTest {
    @TempDir
    Path dir;

    @Test
    void sumsCompletedTurnsFromPersistedTranscripts() {
        writeSession("s-1", 2, 100);
        writeSession("s-2", 1, 50);

        var node = UsageApi.summarize(dir, List.of(
                new SessionPersistence.SessionInfo("s-1", Instant.now()),
                new SessionPersistence.SessionInfo("s-2", Instant.now())), null, 200);

        var totals = node.path("totals");
        assertThat(totals.path("sessions").asInt()).isEqualTo(2);
        assertThat(totals.path("inputTokens").asLong()).isEqualTo(250);
        assertThat(totals.path("outputTokens").asLong()).isEqualTo(125);
        assertThat(totals.path("costUsd").asDouble()).isCloseTo(0.15, org.assertj.core.data.Offset.offset(0.0001));
        assertThat(totals.path("completedTurns").asInt()).isEqualTo(3);
        assertThat(node.path("sessions").size()).isEqualTo(2);
    }

    @Test
    void cutoffSkipsSessionsOlderThanTheRange() {
        writeSession("old", 1, 10);
        var node = UsageApi.summarize(dir,
                List.of(new SessionPersistence.SessionInfo("old", Instant.now().minusSeconds(86_400 * 8))),
                Instant.now().minusSeconds(86_400 * 7), 200);
        assertThat(node.path("totals").path("sessions").asInt()).isZero();
        assertThat(node.path("totals").path("completedTurns").asInt()).isZero();
    }

    @Test
    void readOnlySummaryDoesNotTruncatePartialTailAndSkipsInheritedTurns() throws IOException {
        try (var store = TranscriptStore.open(dir, "s-live")) {
            store.append(record(1, "turn_start", "t-inherited").put("inherited", Boolean.TRUE));
            store.append(record(2, "turn_complete", "t-inherited")
                    .put("inherited", Boolean.TRUE)
                    .put("input_tokens", 999)
                    .put("output_tokens", 500)
                    .put("cost_usd", 1.25));
            store.append(record(3, "turn_start", "t-own"));
            store.append(record(4, "turn_complete", "t-own")
                    .put("input_tokens", 40)
                    .put("output_tokens", 20)
                    .put("cost_usd", 0.02));
        }
        var file = dir.resolve("s-live.events.jsonl");
        Files.writeString(file, "{\"seq\":5,\"kind\":\"turn_start\",\"partial", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        long sizeBefore = Files.size(file);

        var node = UsageApi.summarize(dir,
                List.of(new SessionPersistence.SessionInfo("s-live", Instant.now())), null, 200);

        assertThat(Files.size(file)).isEqualTo(sizeBefore);
        var totals = node.path("totals");
        assertThat(totals.path("inputTokens").asLong()).isEqualTo(40);
        assertThat(totals.path("outputTokens").asLong()).isEqualTo(20);
        assertThat(totals.path("completedTurns").asInt()).isEqualTo(1);
    }

    private void writeSession(String sessionId, int turns, long inputPerTurn) {
        try (var store = TranscriptStore.open(dir, sessionId)) {
            long seq = 1;
            for (int i = 0; i < turns; i++) {
                var turnId = "t-" + i;
                store.append(record(seq++, "turn_start", turnId));
                store.append(record(seq++, "turn_complete", turnId)
                        .put("input_tokens", inputPerTurn)
                        .put("output_tokens", inputPerTurn / 2)
                        .put("cost_usd", 0.05));
            }
        }
    }

    private TranscriptRecord record(long seq, String kind, String turnId) {
        var record = new TranscriptRecord();
        record.seq = seq;
        record.ts = System.currentTimeMillis();
        record.kind = kind;
        record.turnId = turnId;
        return record;
    }
}
