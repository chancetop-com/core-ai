package ai.core.server.skill;

import ai.core.server.skill.telemetry.SkillTelemetryBuffer;
import ai.core.server.util.IdLists;
import ai.core.skill.SkillRegistry;
import ai.core.skill.telemetry.SkillTelemetrySink;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.tools.ReadSkillResourceTool;
import core.framework.inject.Inject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Registers server-side skill tools into a {@link ToolRegistry}.
 * Shared by the run path, the session path and sub-agent assembly so skill wiring stays identical everywhere.
 *
 * @author Xander
 */
public class SkillToolAssembler {
    @Inject
    ScopedSkillProvider scopedSkillProvider;
    @Inject
    SkillService skillService;
    @Inject
    SkillArchiveBuilder skillArchiveBuilder;
    @Inject
    SkillTelemetryBuffer telemetryBuffer;

    public void attach(List<String> skillIds, ToolRegistry toolRegistry) {
        var clean = IdLists.clean(skillIds);
        if (clean.isEmpty()) return;
        toolRegistry.registerProvider(new Provider(scopedSkillProvider, clean, skillService, skillArchiveBuilder, telemetryBuffer));
    }

    private static class Provider implements ToolProvider {
        private final Map<String, ToolCall> tools;

        Provider(ScopedSkillProvider scopedSkillProvider, List<String> skillIds,
                 SkillService skillService, SkillArchiveBuilder skillArchiveBuilder,
                 SkillTelemetryBuffer telemetryBuffer) {
            var registry = new SkillRegistry();
            registry.addProvider(scopedSkillProvider.scoped(new java.util.HashSet<>(skillIds)));
            var sink = telemetryBuffer != null ? telemetryBuffer.asSink() : SkillTelemetrySink.NOOP;
            var toolList = List.of(
                    ServerSkillTool.builder()
                            .registry(registry)
                            .skillService(skillService)
                            .archiveBuilder(skillArchiveBuilder)
                            .telemetryBuffer(telemetryBuffer)
                            .build(),
                    ReadSkillResourceTool.builder().registry(registry).telemetrySink(sink).build());
            var map = new LinkedHashMap<String, ToolCall>();
            for (var tc : toolList) {
                map.put(tc.getName(), tc);
            }
            this.tools = Map.copyOf(map);
        }

        @Override
        public String id() {
            return "skill";
        }

        @Override
        public int priority() {
            return 10;
        }

        @Override
        public RefreshPolicy refreshPolicy() {
            return RefreshPolicy.ONCE;
        }

        @Override
        public Map<String, ToolCall> provide() {
            return tools;
        }
    }
}
