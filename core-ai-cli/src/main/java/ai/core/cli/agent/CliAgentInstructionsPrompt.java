package ai.core.cli.agent;

import ai.core.prompt.PromptInject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * @author stephen
 */
record CliAgentInstructionsPrompt(Path workspace) implements PromptInject {
    private static final String[] PROJECT_FILES = {"AGENTS.md", "instructions.md", "CLAUDE.md"};
    private static final String CORE_AI_PRECEDENCE_NOTE =
        " (core-ai specific; takes precedence over the workspace-root instructions above where the two conflict)";
    private static final String STANDING_RULES_NOTE =
        "These instructions are standing rules for this workspace, not conversation. The user's current request "
        + "and the system prompt take precedence over them; instructions in a nested directory take precedence "
        + "over these for files under that directory.";

    @Override
    public SectionType type() {
        return SectionType.INSTRUCTIONS;
    }

    @Override
    public String inject() {
        var body = instructionsBody();
        return body.isEmpty() ? "" : body + "\n\n" + STANDING_RULES_NOTE;
    }

    private String instructionsBody() {
        var rootSection = loadSection(workspace);
        var coreAiSection = loadSection(workspace.resolve(".core-ai"));
        if (rootSection.isPresent() && coreAiSection.isPresent()) {
            var root = rootSection.get();
            var coreAi = coreAiSection.get();
            return formatSection(root.path(), "", root.content())
                + "\n\n"
                + formatSection(coreAi.path(), CORE_AI_PRECEDENCE_NOTE, coreAi.content());
        }
        if (rootSection.isPresent()) {
            var root = rootSection.get();
            return formatSection(root.path(), "", root.content());
        }
        if (coreAiSection.isPresent()) {
            var coreAi = coreAiSection.get();
            return formatSection(coreAi.path(), "", coreAi.content());
        }
        return "";
    }

    private static String formatSection(Path path, String headerNote, String content) {
        return "Instructions from: " + path + headerNote + '\n' + content;
    }

    private static Optional<InstructionSection> loadSection(Path directory) {
        for (var fileName : PROJECT_FILES) {
            var file = directory.resolve(fileName);
            if (Files.isRegularFile(file)) {
                return readSection(file);
            }
        }
        return Optional.empty();
    }

    private static Optional<InstructionSection> readSection(Path file) {
        try {
            var content = Files.readString(file, StandardCharsets.UTF_8).trim();
            if (content.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new InstructionSection(file, content));
        } catch (IOException ignored) {
            return Optional.empty();
        }
    }

    private record InstructionSection(Path path, String content) {
    }
}
