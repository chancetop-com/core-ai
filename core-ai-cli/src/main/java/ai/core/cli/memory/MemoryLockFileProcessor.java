package ai.core.cli.memory;

import ai.core.agent.Agent;
import ai.core.cli.utils.AgentFork;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Processes leftover daily-log lock files at startup using an isolated forked agent. The lock is removed here once
 * the agent has finished; a run that fails or hits the turn limit keeps it for the next start.
 *
 * @author stephen
 */
final class MemoryLockFileProcessor {
    private static final Logger LOGGER = LoggerFactory.getLogger(MemoryLockFileProcessor.class);
    private static final int LOCK_PROCESSING_MAX_TURNS = 15;
    private static final double LOCK_TEMPERATURE = 0.3;

    private final Path workspace;
    private final Path dailyLogsDir;
    private final MdMemoryProvider memoryProvider;

    MemoryLockFileProcessor(Path workspace, MdMemoryProvider memoryProvider) {
        this.workspace = workspace;
        this.dailyLogsDir = workspace.resolve(".core-ai/daily-logs");
        this.memoryProvider = memoryProvider;
    }

    boolean process(Agent sourceAgent) {
        try {
            List<Path> lockFiles = findLockFiles();
            if (lockFiles.isEmpty()) return false;
            for (Path lockFile : lockFiles) {
                runLockProcessingAgent(lockFile, sourceAgent);
            }
            return true;
        } catch (Exception e) {
            LOGGER.warn("Startup lock processing failed: {}", e.getMessage());
            return false;
        }
    }

    private void runLockProcessingAgent(Path lockFile, Agent sourceAgent) {
        if (sourceAgent == null) return;
        try {
            String lockContent = Files.readString(lockFile).strip();
            if (lockContent.isBlank()) {
                return;
            }
            String userPrompt = LockProcessingPrompt.format(lockFile, lockContent,
                    workspace, ZonedDateTime.now(MemoryTriggerService.getTimezone()), LOCK_PROCESSING_MAX_TURNS);
            var tools = new ArrayList<>(MemoryFileTool.allMemory(workspace));
            tools.add(MemoryExtractionTool.builder().build());
            tools.add(SaveUserMemoryTool.builder().globalMemory(memoryProvider.getGlobalMemory()).build());
            tools.add(KnowledgeLogTool.addBuilder().workspace(workspace).build());
            var agent = AgentFork.forkConfigOnly(sourceAgent, new AgentFork.ForkConfig("lock", LOCK_PROCESSING_MAX_TURNS,
                    LOCK_TEMPERATURE, false, null, tools));
            agent.injectUserMessage(userPrompt);
            agent.continueWithInjectedMessage();
            Files.deleteIfExists(lockFile);
        } catch (Exception e) {
            LOGGER.warn("Lock agent failed: {}", e.getMessage());
        }
    }

    private List<Path> findLockFiles() {
        if (!Files.isDirectory(dailyLogsDir)) return List.of();
        try (Stream<Path> stream = Files.list(dailyLogsDir)) {
            return stream
                    .filter(MemoryFiles::isLockFile)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            LOGGER.warn("Failed to list lock files: {}", e.getMessage());
            return List.of();
        }
    }
}
