package ai.core.cli.appserver;

import ai.core.schedule.ScheduledTask;
import ai.core.schedule.ScheduledTaskStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SchedulesApiTest {
    @SuppressFBWarnings("RFI_SET_ACCESSIBLE")
    private static void setScheduledTaskStore(EngineBootstrap target, ScheduledTaskStore value) throws Exception {
        Field field = EngineBootstrap.class.getDeclaredField("scheduledTaskStore");
        field.setAccessible(true);
        field.set(target, value);
    }

    private static ScheduledTask task(String id, String sessionId) {
        var task = new ScheduledTask();
        task.id = id;
        task.name = "Task " + id;
        task.cronExpression = "*/10 * * * *";
        task.timezone = "Asia/Shanghai";
        task.sessionId = sessionId;
        task.workspace = "D:\\core-ai";
        task.enabled = Boolean.TRUE;
        return task;
    }

    private ScheduledTaskStore store;
    private EngineSessionRegistry registry;
    private EngineScheduler scheduler;
    private SchedulesApi api;

    @BeforeEach
    void setUp() throws Exception {
        var bootstrap = mock(EngineBootstrap.class);
        store = mock(ScheduledTaskStore.class);
        registry = mock(EngineSessionRegistry.class);
        scheduler = mock(EngineScheduler.class);
        setScheduledTaskStore(bootstrap, store);
        api = new SchedulesApi(bootstrap, registry, scheduler);
    }

    @Test
    void listKeepsTasksWithoutSession() {
        var orphan = task("t-orphan", null);
        when(store.listAll()).thenReturn(List.of(orphan));
        when(scheduler.owns(orphan)).thenReturn(Boolean.TRUE);

        var result = api.list(Params.object().put("scope", "all"));

        var listed = result.path("tasks").get(0);
        assertEquals("t-orphan", listed.path("id").asText());
        assertTrue(listed.path("sessionTitle").isNull());
        verifyNoInteractions(registry);
    }

    @Test
    void listResolvesSessionTitleForOwnedTask() {
        var owned = task("t-owned", "s-1");
        when(store.listAll()).thenReturn(List.of(owned));
        when(scheduler.owns(owned)).thenReturn(Boolean.TRUE);
        when(registry.sessionTitle("s-1")).thenReturn("Fix build");

        var result = api.list(Params.object().put("scope", "all"));

        assertEquals("Fix build", result.path("tasks").get(0).path("sessionTitle").asText());
    }

    @Test
    void listLeavesTitleNullForTaskOwnedByAnotherWorkspace() {
        var foreign = task("t-foreign", "s-1");
        when(store.listAll()).thenReturn(List.of(foreign));
        when(scheduler.owns(foreign)).thenReturn(Boolean.FALSE);

        var result = api.list(Params.object().put("scope", "all"));

        assertTrue(result.path("tasks").get(0).path("sessionTitle").isNull());
        verify(registry, never()).sessionTitle("s-1");
    }

    @Test
    void getAndUpdateKeepTasksWithoutSession() {
        var orphan = task("t-orphan", null);
        when(store.get("t-orphan")).thenReturn(orphan);
        when(store.update(any())).thenReturn(orphan);
        when(scheduler.owns(orphan)).thenReturn(Boolean.TRUE);

        var fetched = api.get(Params.object().put("id", "t-orphan"));
        assertTrue(fetched.path("task").path("sessionTitle").isNull());
        assertTrue(fetched.path("sessionExists").isBoolean());
        assertFalse(fetched.path("sessionExists").asBoolean());
        verify(registry, never()).sessionExists(isNull());

        var updated = api.update(Params.object().put("id", "t-orphan").put("enabled", false));
        assertTrue(updated.path("task").path("sessionTitle").isNull());
        verify(registry, never()).sessionTitle(isNull());
    }
}
