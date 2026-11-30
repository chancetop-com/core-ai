package ai.core.server.domain;

import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PostgreSQL stores serialize these entities with {@link JsonUtil}, which must keep using the Java
 * field names. This pins that behaviour while the legacy Mongo mapping annotations are removed: the
 * stored JSONB columns must not change.
 *
 * @author stephen
 */
class JsonAnnotationNeutralityTest {
    @Test
    void entityJsonUsesJavaFieldNamesNotMongoFieldNames() {
        var user = new User();
        user.id = "u1";
        user.name = "Stephen";
        user.passwordHash = "hash";
        user.apiKeyCreatedAt = ZonedDateTime.parse("2026-01-01T00:00:00Z");

        var json = JsonUtil.toJson(user);

        assertTrue(json.contains("\"id\":\"u1\""), json);
        assertTrue(json.contains("\"passwordHash\":\"hash\""), json);
        assertTrue(json.contains("\"apiKeyCreatedAt\""), json);
        assertFalse(json.contains("password_hash"), json);
        assertFalse(json.contains("api_key_created_at"), json);
        assertEquals("hash", JsonUtil.fromJson(User.class, json).passwordHash);
    }

    @Test
    void enumJsonUsesConstantNamesNotMongoValues() {
        var notification = new Notification();
        notification.id = "n1";
        notification.type = NotificationType.AGENT_NOTIFICATION;
        notification.status = NotificationStatus.UNREAD;

        var json = JsonUtil.toJson(notification);

        assertTrue(json.contains("\"type\":\"AGENT_NOTIFICATION\""), json);
        assertTrue(json.contains("\"status\":\"UNREAD\""), json);
        assertEquals(NotificationStatus.UNREAD, JsonUtil.fromJson(Notification.class, json).status);
    }
}
