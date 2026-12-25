package ai.core.cli.appserver;

import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptRecord;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Xander
 */
class SessionNotificationsTest {
    @Test
    void pushesTheRecordInTheShapeThatSessionRecordsReturns() {
        var record = new TranscriptRecord();
        record.seq = 7;
        record.ts = 1000;
        record.turnId = "t2";
        record.kind = TranscriptKinds.TOOL_RESULT;
        record.put("callId", "c1").put("status", "success").put("result", "ok").put("durationMs", 12L);
        Map<String, JsonNode> notifications = new HashMap<>();

        SessionNotifications.notifyRecord(notifications::put, "s1", record);

        var params = notifications.get("session/record");
        assertEquals("s1", params.path("sessionId").asText());
        assertEquals(JsonUtil.OBJECT_MAPPER.valueToTree(record.toMap()), params.path("record"));
        assertEquals("t2", params.path("record").path("turn_id").asText());
        assertEquals("ok", params.path("record").path("result").asText());
    }
}
