package ai.core.server.runtime;

import ai.core.api.server.runtime.RuntimeLimitsRequest;
import ai.core.server.domain.SystemSettings;
import ai.core.server.domain.User;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.settings.SystemSettingsStore;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class RuntimeLimitsConcurrencyTest {
    @Mock
    private SystemSettingsStore store;
    @InjectMocks
    private SystemSettingsService source;
    private AutoCloseable mocks;

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
    }

    @AfterEach
    void close() throws Exception {
        mocks.close();
    }

    @Test
    void reloadsAnAdminChangeAndKeepsDefaultAndSafetyCap() {
        var settings = new SystemSettings();
        when(store.get("default")).thenReturn(Optional.of(settings));
        var provider = new RuntimeLimitsProvider(source);
        assertEquals(50, provider.get().maxConcurrentRunsPerPod);
        settings.runtimeMaxConcurrentRunsPerPod = 20;
        assertEquals(20, provider.get().maxConcurrentRunsPerPod);
        settings.runtimeMaxConcurrentRunsPerPod = 2000;
        assertEquals(500, provider.get().maxConcurrentRunsPerPod);
    }

    @Test
    void adminCanSetAndResetTheLimitButCannotExceedTheSafetyCap() {
        var service = new RuntimeSettingsService();
        service.userStore = mock(UserStore.class);
        service.systemSettingsStore = mock(SystemSettingsStore.class);
        var admin = new User();
        admin.role = "admin";
        when(service.userStore.get("admin")).thenReturn(Optional.of(admin));
        when(service.systemSettingsStore.get("default")).thenReturn(Optional.of(new SystemSettings()));
        var request = new RuntimeLimitsRequest();
        request.maxConcurrentRunsPerPod = 30;
        assertThrows(ForbiddenException.class, () -> service.update(request, "other"));
        assertEquals(30, service.update(request, "admin").maxConcurrentRunsPerPod);
        request.maxConcurrentRunsPerPod = null;
        assertEquals(50, service.update(request, "admin").maxConcurrentRunsPerPod);
        request.maxConcurrentRunsPerPod = 501;
        assertThrows(BadRequestException.class, () -> service.update(request, "admin"));
        request.maxConcurrentRunsPerPod = 0;
        assertThrows(BadRequestException.class, () -> service.update(request, "admin"));
    }
}
