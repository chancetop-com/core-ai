package ai.core.server;

import ai.core.server.web.StaticFileController;
import ai.core.server.web.WebAssetsUploader;
import core.framework.async.Task;
import core.framework.api.http.HTTPStatus;
import core.framework.http.HTTPMethod;
import core.framework.internal.log.ActionLog;
import core.framework.internal.log.LogManager;
import core.framework.internal.module.ModuleContext;
import core.framework.internal.web.request.PathParams;
import core.framework.web.Request;
import core.framework.web.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WebModuleTest {
    private static final String WEB_PATH = "core.webPath";

    @TempDir
    Path webDir;

    private TestWebModule module;

    @BeforeEach
    void setUp() {
        System.setProperty(WEB_PATH, webDir.toString());
        module = new TestWebModule();
        module.initialize();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(WEB_PATH);
    }

    @Test
    void servesScriptsFromTheirOwnFolder() throws Exception {
        Files.createDirectories(webDir.resolve("assets/js"));
        Files.writeString(webDir.resolve("assets/js/index-abc123.js"), "console.log('ok');");

        assertEquals(HTTPStatus.OK, module.get("/assets/js/index-abc123.js").status());
        assertEquals(HTTPStatus.NOT_FOUND, module.get("/assets/js/index-old.js").status());
    }

    @Test
    void uploadsWebAssetsBetweenStartupAndShutdown() throws Exception {
        verifyNoInteractions(module.uploader);

        for (var task : module.startupTasks) task.execute();
        verify(module.uploader).start(eq(webDir), any(StaticFileController.class));

        for (var task : module.shutdownTasks) task.execute();
        verify(module.uploader).stop();
    }

    private static final class TestWebModule extends WebModule {
        final WebAssetsUploader uploader = mock(WebAssetsUploader.class);
        final List<Task> startupTasks = new ArrayList<>();
        final List<Task> shutdownTasks = new ArrayList<>();

        TestWebModule() {
            context = new ModuleContext(new LogManager());
        }

        @Override
        public <T> T bind(Class<T> instanceClass) {
            if (WebAssetsUploader.class.equals(instanceClass)) return instanceClass.cast(uploader);
            return super.bind(instanceClass);
        }

        @Override
        public void onStartup(Task task) {
            startupTasks.add(task);
        }

        @Override
        public void onShutdown(Task task) {
            shutdownTasks.add(task);
        }

        Response get(String path) throws Exception {
            var request = mock(Request.class);
            when(request.path()).thenReturn(path);
            var holder = context.httpServer.httpHandler.route.get(path, HTTPMethod.GET, new PathParams(), new ActionLog("test", null));
            return holder.controller.execute(request);
        }
    }
}
