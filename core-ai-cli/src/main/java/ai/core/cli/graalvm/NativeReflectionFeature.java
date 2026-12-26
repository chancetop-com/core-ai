package ai.core.cli.graalvm;

import ai.core.api.tool.function.CoreAiMethod;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeForeignAccess;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.graalvm.nativeimage.hosted.RuntimeResourceAccess;

import java.io.File;
import java.io.IOException;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * @author stephen
 */
public class NativeReflectionFeature implements Feature {
    private static final Logger LOGGER = Logger.getLogger(NativeReflectionFeature.class.getName());

    private static final String[] PACKAGES = {
        "ai/core/llm/domain",
        "ai/core/api/jsonschema",
        "ai/core/api/server",
        "ai/core/api/a2a",
        "io/modelcontextprotocol/spec",
        "io/modelcontextprotocol/json/jackson2",
        "io/modelcontextprotocol/json/schema/jackson2",
        // ACP SDK
        "com/agentclientprotocol/sdk/spec",
        "com/agentclientprotocol/sdk/json",
        "com/agentclientprotocol/sdk/agent",
        "com/agentclientprotocol/sdk/agent/transport"
    };

    private static final String[] EXTRA_CLASSES = {
        "VersionProvider",
        "core.framework.api.json.Property",
        "ai.core.api.tool.function.CoreAiParameter",
        "ai.core.api.tool.function.CoreAiMethod",
        "ai.core.agent.AgentPersistence$AgentPersistenceDomain",
        "ai.core.agent.NodeStatus",
        // Subagent thread index for file-backed JSON persistence
        "ai.core.agent.subagent.SubagentThreadIndex",
        "ai.core.agent.subagent.SubagentThreadIndex$ThreadRef",
        "ai.core.agent.subagent.SubagentThreadKind",
        "ai.core.session.FileRuleBasedPermissionStore$PermissionsDomain",
        "ai.core.session.transcript.TranscriptRecord",
        "ai.core.tool.tools.WriteTodosTool.Todo",
        "ai.core.tool.tools.WriteTodosTool.Status",
        "ai.core.tool.tools.WriteTodoTaskTool.CreateTaskParams",
        "ai.core.tool.tools.WriteTodoTaskTool.UpdateTaskParams",
        "ai.core.tool.tools.WriteTodoTaskTool.GetTaskParams",
        "ai.core.tool.tools.WriteTodoTaskTool.TaskEntity",
        "ai.core.tool.tools.CaptionImageTool$CaptionImageToolParams",
        "ai.core.tool.tools.SummarizePdfTool$SummarizePdfToolParams",
        // Scheduled task domain for file-backed JSON persistence
        "ai.core.schedule.ScheduledTask",
        "ai.core.schedule.ScheduledTaskRun",
        // Helper configuration for file-backed JSON persistence
        "ai.core.cli.helper.HelperConfig",
        "ai.core.cli.helper.HelperEntry",
        // Direct-provider store for file-backed JSON persistence; Jackson cannot construct the
        // nested FileModel without reflection, which the native image must register explicitly.
        "ai.core.cli.config.LlmProviderStore$FileModel",
        "ai.core.cli.config.LlmProviderProfile",
        // Vendor management classes for GraalVM reflection
        "ai.core.vender.Vendor",
        "ai.core.vender.VendorConfig",
        "ai.core.vender.VendorManagement",
        "ai.core.vender.VendorException",
        "ai.core.vender.vendors.RipgrepVendor",
        "ai.core.vender.vendors.FfmpegVendor",
        "ai.core.cli.appserver.WorkspaceDirs$Registry",
        "ai.core.cli.appserver.WorkspaceDirs$Registry$Entry",
        "ai.core.cli.appserver.WorkspaceDirs$Owner",
        "ai.core.cli.appserver.SessionModelStore$Entry",
        "ai.core.cli.auth.AuthConfig",
        "ai.core.cli.auth.LocalCallbackServer",
        // MCP SDK stdio transport (for subprocess process extraction via reflection)
        "io.modelcontextprotocol.client.transport.StdioClientTransport",
        // MCP SDK service loader implementations
        "io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier",
        "io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper",
        "io.modelcontextprotocol.json.schema.jackson2.JacksonJsonSchemaValidatorSupplier",
        "io.modelcontextprotocol.json.schema.jackson2.DefaultJsonSchemaValidator",
        // JLine FFM terminal provider for Windows native terminal support
        "org.jline.terminal.impl.ffm.FfmTerminalProvider",
        "org.jline.terminal.impl.ffm.FfmTerminal",
        // SLF4J provider for Class.forName() via slf4j.provider system property
        "ai.core.cli.log.CliLoggerServiceProvider",
        // ACP SDK ServiceLoader SPI implementation (discovered via META-INF/services/)
        "com.agentclientprotocol.sdk.json.JacksonAcpJsonMapperSupplier",
        "com.agentclientprotocol.sdk.json.JacksonAcpJsonMapper"
    };

    private static final String TOKENIZER_MODEL_RESOURCE = "com/knuddels/jtokkit/cl100k_base.tiktoken";

    // base packages to scan recursively for @CoreAiMethod tool classes
    private static final String[] TOOL_SCAN_PACKAGES = {
        "ai/core"
    };

    static Set<String> configuredReflectionClassNames() {
        return Set.of(EXTRA_CLASSES);
    }

    private final Set<Class<?>> registered = new HashSet<>();

    @Override
    public void duringSetup(DuringSetupAccess access) {
        registerJLineKernel32Downcalls();
        registerJLinePosixDowncalls();
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        for (String pkg : PACKAGES) {
            scanPackage(access, pkg);
        }
        for (String className : EXTRA_CLASSES) {
            registerClass(access, className);
        }
        for (String pkg : TOOL_SCAN_PACKAGES) {
            scanToolClasses(access, pkg);
        }
        registerTokenizerModel(access);
    }

    // jtokkit reads the BPE ranks as a classpath resource at runtime; register the cl100k model explicitly so only that
    // one model is embedded (p50k/r50k/o200k stay out, -5.2MB) without depending on an -H:IncludeResources regex
    private void registerTokenizerModel(BeforeAnalysisAccess access) {
        var clazz = access.findClassByName("com.knuddels.jtokkit.EncodingFactory");
        if (clazz == null) {
            LOGGER.log(Level.WARNING, "jtokkit EncodingFactory not on the image classpath, cl100k tokenizer model not embedded");
            return;
        }
        RuntimeResourceAccess.addResource(clazz.getModule(), TOKENIZER_MODEL_RESOURCE);
    }

    private void scanPackage(BeforeAnalysisAccess access, String pkg) {
        ClassLoader cl = access.getApplicationClassLoader();
        try {
            Enumeration<java.net.URL> resources = cl.getResources(pkg);
            while (resources.hasMoreElements()) {
                var url = resources.nextElement();
                if ("file".equals(url.getProtocol())) {
                    scanDirectory(access, new File(url.getPath()), pkg);
                } else if ("jar".equals(url.getProtocol())) {
                    scanJar(access, url, pkg);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "failed to scan package: {0}", pkg.replace('/', '.'));
        }
    }

    private void scanDirectory(BeforeAnalysisAccess access, File dir, String pkg) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                scanDirectory(access, file, pkg + "/" + file.getName());
            } else if (file.getName().endsWith(".class")) {
                String className = pkg.replace('/', '.') + "." + file.getName().replace(".class", "");
                registerClass(access, className);
            }
        }
    }

    private void scanJar(BeforeAnalysisAccess access, java.net.URL url, String pkg) throws IOException {
        String jarPath = url.getPath();
        int bangIndex = jarPath.indexOf('!');
        if (bangIndex > 0) jarPath = jarPath.substring(0, bangIndex);
        if (jarPath.startsWith("file:")) jarPath = jarPath.substring(5);

        try (JarFile jar = new JarFile(jarPath)) {
            String prefix = pkg + "/";
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith(prefix) && name.endsWith(".class")) {
                    // register all classes including nested ones (e.g., agent/ListAgentsResponse)
                    String className = name.replace('/', '.').replace(".class", "");
                    registerClass(access, className);
                }
            }
        }
    }

    // --- @CoreAiMethod auto-discovery ---

    private void scanToolClasses(BeforeAnalysisAccess access, String basePkg) {
        ClassLoader cl = access.getApplicationClassLoader();
        try {
            Enumeration<java.net.URL> resources = cl.getResources(basePkg);
            while (resources.hasMoreElements()) {
                var url = resources.nextElement();
                if ("file".equals(url.getProtocol())) {
                    scanDirectoryForTools(access, new File(url.getPath()), basePkg);
                } else if ("jar".equals(url.getProtocol())) {
                    scanJarForTools(access, url, basePkg);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "failed to scan tool package: {0}", basePkg.replace('/', '.'));
        }
    }

    private void scanDirectoryForTools(BeforeAnalysisAccess access, File dir, String pkg) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                scanDirectoryForTools(access, file, pkg + "/" + file.getName());
            } else if (file.getName().endsWith(".class")) {
                String className = pkg.replace('/', '.') + "." + file.getName().replace(".class", "");
                registerIfTool(access, className);
            }
        }
    }

    private void scanJarForTools(BeforeAnalysisAccess access, java.net.URL url, String basePkg) throws IOException {
        String jarPath = url.getPath();
        int bangIndex = jarPath.indexOf('!');
        if (bangIndex > 0) jarPath = jarPath.substring(0, bangIndex);
        if (jarPath.startsWith("file:")) jarPath = jarPath.substring(5);

        try (JarFile jar = new JarFile(jarPath)) {
            String prefix = basePkg + "/";
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith(prefix) && name.endsWith(".class")) {
                    String className = name.replace('/', '.').replace(".class", "");
                    registerIfTool(access, className);
                }
            }
        }
    }

    private void registerIfTool(BeforeAnalysisAccess access, String className) {
        var clazz = access.findClassByName(className);
        if (clazz == null) return;

        boolean hasCoreAiMethod = false;
        try {
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.getAnnotation(CoreAiMethod.class) != null) {
                    hasCoreAiMethod = true;
                    registerMethodParameterTypes(access, method);
                }
            }
        } catch (Throwable ignored) {
            // class introspection may fail for some classes, safe to skip
        }

        if (hasCoreAiMethod) {
            registerClassDeep(access, clazz);
        }
    }

    private void registerMethodParameterTypes(BeforeAnalysisAccess access, Method method) {
        for (Type genericType : method.getGenericParameterTypes()) {
            registerType(access, genericType);
        }
    }

    private void registerType(BeforeAnalysisAccess access, Type type) {
        if (type instanceof Class<?> clazz) {
            registerClassDeep(access, clazz);
        } else if (type instanceof ParameterizedType pt) {
            registerType(access, pt.getRawType());
            for (Type arg : pt.getActualTypeArguments()) {
                registerType(access, arg);
            }
        }
    }

    private void registerClassDeep(BeforeAnalysisAccess access, Class<?> clazz) {
        if (clazz == null || clazz.isPrimitive() || clazz == Object.class) return;
        if (clazz.getPackageName().startsWith("java.")) return;
        if (!registered.add(clazz)) return;

        registerClassMembers(clazz);

        for (Class<?> inner : clazz.getDeclaredClasses()) {
            registerClassDeep(access, inner);
        }
        for (var field : clazz.getDeclaredFields()) {
            registerType(access, field.getGenericType());
        }
    }

    // --- common registration ---

    private void registerClass(BeforeAnalysisAccess access, String className) {
        var clazz = access.findClassByName(className);
        if (clazz == null) return;
        registerClassMembers(clazz);
    }

    private void registerClassMembers(Class<?> clazz) {
        RuntimeReflection.register(clazz);
        for (var c : clazz.getDeclaredConstructors()) {
            RuntimeReflection.register(c);
        }
        for (var m : clazz.getDeclaredMethods()) {
            RuntimeReflection.register(m);
        }
        for (var f : clazz.getDeclaredFields()) {
            RuntimeReflection.register(f);
        }
    }

    // register FFM downcall descriptors for JLine's Kernel32 Windows API calls
    private void registerJLineKernel32Downcalls() {
        var intLayout = ValueLayout.JAVA_INT;      // C int / DWORD / BOOL
        var shortLayout = ValueLayout.JAVA_SHORT;    // C short / WORD
        var charLayout = ValueLayout.JAVA_CHAR;     // C wchar_t
        var ptrLayout = ValueLayout.ADDRESS;       // pointer
        MemoryLayout coord = MemoryLayout.structLayout(shortLayout.withName("x"), shortLayout.withName("y"));

        FunctionDescriptor[] descriptors = {
            FunctionDescriptor.of(intLayout, ptrLayout, intLayout),                                                       // WaitForSingleObject, SetConsoleMode
            FunctionDescriptor.of(ptrLayout, intLayout),                                                                  // GetStdHandle, _get_osfhandle
            FunctionDescriptor.of(intLayout, intLayout, ptrLayout, intLayout, intLayout, ptrLayout, intLayout, ptrLayout), // FormatMessageW
            FunctionDescriptor.of(intLayout, ptrLayout, shortLayout),                                                     // SetConsoleTextAttribute
            FunctionDescriptor.of(intLayout, ptrLayout, ptrLayout),                                                       // GetConsoleMode, GetConsoleScreenBufferInfo
            FunctionDescriptor.of(intLayout, ptrLayout),                                                                  // SetConsoleTitleW, GetFileType
            FunctionDescriptor.of(intLayout, ptrLayout, coord),                                                           // SetConsoleCursorPosition
            FunctionDescriptor.of(intLayout, ptrLayout, charLayout, intLayout, coord, ptrLayout),                          // FillConsoleOutputCharacterW
            FunctionDescriptor.of(intLayout, ptrLayout, shortLayout, intLayout, coord, ptrLayout),                         // FillConsoleOutputAttribute
            FunctionDescriptor.of(intLayout, ptrLayout, ptrLayout, intLayout, ptrLayout, ptrLayout),                       // WriteConsoleW
            FunctionDescriptor.of(intLayout, ptrLayout, ptrLayout, intLayout, ptrLayout),                                  // ReadConsoleInputW, PeekConsoleInputW
            FunctionDescriptor.of(intLayout),                                                                             // GetLastError
            FunctionDescriptor.of(intLayout, ptrLayout, ptrLayout, ptrLayout, coord, ptrLayout)                            // ScrollConsoleScreenBufferW
        };
        for (FunctionDescriptor desc : descriptors) {
            registerDowncall(desc);
        }
        LOGGER.log(Level.INFO, "registered {0} JLine Kernel32 FFM downcall descriptors", descriptors.length);
    }

    // register FFM downcall descriptors for JLine's POSIX CLibrary (macOS/Linux terminal support)
    private void registerJLinePosixDowncalls() {
        var intLayout = ValueLayout.JAVA_INT;
        var longLayout = ValueLayout.JAVA_LONG;
        var ptrLayout = ValueLayout.ADDRESS;

        // ioctl is variadic (firstVariadicArg index 2); macOS aarch64 lays out variadic args differently
        registerDowncall(
            FunctionDescriptor.of(intLayout, intLayout, longLayout, ptrLayout),
            Linker.Option.firstVariadicArg(2));                                       // ioctl
        registerDowncall(FunctionDescriptor.of(intLayout, intLayout));                // isatty
        registerDowncall(FunctionDescriptor.of(intLayout, intLayout, intLayout, ptrLayout)); // tcsetattr
        registerDowncall(FunctionDescriptor.of(intLayout, intLayout, ptrLayout));     // tcgetattr
        registerDowncall(FunctionDescriptor.of(intLayout, intLayout, ptrLayout, longLayout)); // ttyname_r
        registerDowncall(FunctionDescriptor.of(intLayout, ptrLayout, ptrLayout, ptrLayout, ptrLayout, ptrLayout)); // openpty
        LOGGER.log(Level.INFO, "registered JLine POSIX FFM downcall descriptors");
    }

    private void registerDowncall(FunctionDescriptor desc, Linker.Option... options) {
        try {
            RuntimeForeignAccess.registerForDowncall(desc, (Object[]) options);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "failed to register FFM downcall: {0}", desc);
        }
    }
}
