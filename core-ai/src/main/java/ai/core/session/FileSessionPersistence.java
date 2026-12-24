package ai.core.session;

import ai.core.agent.subagent.SubagentPersistenceKeys;
import ai.core.session.transcript.LlmContextLogStore;
import ai.core.session.transcript.SessionSnapshotReader;
import ai.core.session.transcript.TranscriptStore;
import ai.core.utils.AtomicFiles;
import core.framework.util.Files;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

/**
 * @author stephen
 */
public class FileSessionPersistence implements SessionPersistence {
    public static void rejectSubagentId(String id) {
        SessionFileNames.check(id);
        if (id.contains(SubagentPersistenceKeys.THREAD_INFIX)) {
            throw new IllegalArgumentException("subagent thread id is not allowed as a primary session id: " + id);
        }
    }

    private static String primarySessionId(String name) {
        if (name.contains(SubagentPersistenceKeys.THREAD_INFIX)) return null;
        if (name.endsWith(".data")) {
            return name.substring(0, name.length() - ".data".length());
        }
        if (name.endsWith(LlmContextLogStore.FILE_SUFFIX)) {
            return name.substring(0, name.length() - LlmContextLogStore.FILE_SUFFIX.length());
        }
        return null;
    }

    private final String directory;

    public FileSessionPersistence(String directory) {
        this.directory = directory;
        Files.createDir(Paths.get(directory));
    }

    public Path directoryPath() {
        return Paths.get(directory);
    }

    @Override
    public void save(String id, String context) {
        AtomicFiles.writeString(Paths.get(path(id)), context);
    }

    @Override
    public void clear() {
        Files.deleteDir(Paths.get(directory));
    }

    @Override
    public void delete(List<String> ids) {
        var dirPath = Paths.get(directory);
        for (var id : ids) {
            var dataPath = Paths.get(path(id));
            if (java.nio.file.Files.exists(dataPath)) {
                Files.delete(dataPath);
            }
            deleteSubagentFiles(id);
            TranscriptStore.delete(dirPath, id);
            LlmContextLogStore.delete(dirPath, id);
        }
    }

    private void deleteSubagentFiles(String id) {
        SessionFileNames.check(id);
        var dir = new File(directory);
        var threadFiles = dir.listFiles((d, name) -> name.startsWith(id + SubagentPersistenceKeys.THREAD_INFIX) && name.endsWith(".data"));
        if (threadFiles == null) return;
        for (var file : threadFiles) {
            Files.delete(file.toPath());
        }
    }

    @Override
    public Optional<String> load(String id) {
        var path = Paths.get(path(id));
        if (!java.nio.file.Files.exists(path)) return Optional.empty();
        return Optional.of(Files.text(path));
    }

    @Override
    public boolean exists(String id) {
        return java.nio.file.Files.exists(Paths.get(path(id)))
                || SessionSnapshotReader.hasRecoverableLlmLog(Paths.get(directory), id);
    }

    @Override
    public List<SessionInfo> listSessions() {
        var dir = new File(directory);
        var files = dir.listFiles((d, name) -> primarySessionId(name) != null);
        if (files == null || files.length == 0) return List.of();
        var dirPath = Paths.get(directory);
        var latestById = new HashMap<String, Long>();
        for (var file : files) {
            var name = file.getName();
            var id = primarySessionId(name);
            if (id == null) continue;
            if (name.endsWith(LlmContextLogStore.FILE_SUFFIX)
                    && !java.nio.file.Files.exists(Paths.get(path(id)))
                    && !SessionSnapshotReader.hasRecoverableLlmLog(dirPath, id)) {
                continue;
            }
            latestById.merge(id, file.lastModified(), Math::max);
        }
        var sessions = new ArrayList<SessionInfo>(latestById.size());
        for (var entry : latestById.entrySet()) {
            sessions.add(new SessionInfo(entry.getKey(), Instant.ofEpochMilli(entry.getValue())));
        }
        sessions.sort(Comparator.comparing(SessionInfo::lastModified).reversed());
        return sessions;
    }

    private String path(String id) {
        SessionFileNames.check(id);
        return directory + "/" + id + ".data";
    }
}
