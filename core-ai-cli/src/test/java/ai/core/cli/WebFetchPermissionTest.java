package ai.core.cli;

import ai.core.session.permission.PermissionRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class WebFetchPermissionTest {
    private static final String URL = "https://example.com/a";

    @TempDir
    Path workspace;

    @Test
    void readingMethodsStayAutoAllowed() {
        var store = CliAppHelper.whiteToolsPermissionStore(workspace);
        assertTrue(store.checkPermission("web_fetch", Map.of("url", URL)).orElse(Boolean.FALSE));
        for (var method : List.of("GET", "HEAD", "get", "")) {
            assertTrue(store.checkPermission("web_fetch", Map.of("url", URL, "method", method, "format", "markdown")).orElse(Boolean.FALSE), method);
        }
    }

    @Test
    void otherMethodsAsk() {
        var store = CliAppHelper.whiteToolsPermissionStore(workspace);
        for (var method : List.of("POST", "PUT", "PATCH", "DELETE", "OPTIONS", "post")) {
            assertTrue(store.checkPermission("web_fetch", Map.of("url", URL, "method", method, "body", "GET x")).isEmpty(), method);
        }
    }

    @Test
    void blanketRuleWrittenByOlderVersionsIsDropped() throws IOException {
        Files.createDirectories(workspace.resolve(".core-ai"));
        Files.writeString(workspace.resolve(".core-ai/tool-permissions.json"), "{\"allow\":[\"web_fetch\"],\"deny\":[]}");
        var store = CliAppHelper.whiteToolsPermissionStore(workspace);
        assertTrue(store.checkPermission("web_fetch", Map.of("url", URL, "method", "POST")).isEmpty());
    }

    @Test
    void alwaysAllowCoversOnlyTheSameMethodAndAddress() {
        var store = CliAppHelper.whiteToolsPermissionStore(workspace);
        var post = Map.<String, Object>of("url", URL, "method", "POST", "body", "{}");
        var pattern = PermissionRule.buildPattern("web_fetch", post);
        assertEquals("web_fetch(POST https://example.com/a)", pattern);

        store.allow(pattern);

        assertTrue(store.checkPermission("web_fetch", post).orElse(Boolean.FALSE));
        assertTrue(store.checkPermission("web_fetch", Map.of("url", URL, "method", "DELETE", "body", "{}")).isEmpty());
        assertTrue(store.checkPermission("web_fetch", Map.of("url", "https://evil.example/", "method", "POST", "body", "{}")).isEmpty());
    }

    @Test
    void denyByAddressAppliesToEveryMethod() {
        var store = CliAppHelper.whiteToolsPermissionStore(workspace);
        store.deny("web_fetch(https://example.com/*)");
        assertFalse(store.checkPermission("web_fetch", Map.of("url", URL, "method", "GET")).orElse(Boolean.TRUE));
        assertFalse(store.checkPermission("web_fetch", Map.of("url", URL, "method", "POST")).orElse(Boolean.TRUE));
    }
}
