package ai.core.server.project;

import ai.core.server.domain.FileRecord;
import ai.core.server.domain.ProjectSubjectAttribution;
import ai.core.server.file.FileRecordStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class ProjectAttributionStoreTest {
    private static ProjectSubjectAttribution row(String projectId, String subjectId, String type, String targetId) {
        var row = new ProjectSubjectAttribution();
        row.id = "a-" + targetId + "-" + subjectId;
        row.projectId = projectId;
        row.subjectId = subjectId;
        row.targetType = type;
        row.targetId = targetId;
        return row;
    }

    private ProjectAttributionStore store;
    private ProjectAttributionRepository attributionRepository;
    private FileRecordStore fileRecordStore;

    @BeforeEach
    void setUp() {
        store = new ProjectAttributionStore();
        attributionRepository = mock(ProjectAttributionRepository.class);
        store.attributionRepository = attributionRepository;
        store.subjectStore = mock(ProjectSubjectStore.class);
        fileRecordStore = mock(FileRecordStore.class);
        store.fileRecordStore = fileRecordStore;
        var record = new FileRecord();
        record.id = "f-1";
        record.createdAt = ZonedDateTime.parse("2026-08-15T08:00:00Z");
        when(fileRecordStore.get("f-1")).thenReturn(Optional.of(record));
        when(attributionRepository.fileAttribution("p-1", "f-1")).thenReturn(Optional.empty());
        when(attributionRepository.insertIfAbsent(any())).thenReturn(Boolean.TRUE);
    }

    @Test
    void fileGetsOneHomePerProject() {
        when(attributionRepository.fileAttribution("p-1", "f-1")).thenReturn(Optional.of(row("p-1", "s-other", "file", "f-1")));

        var result = store.attribute("p-1", "s-1", "file", "f-1", ProjectAttributionStore.SOURCE_INHERITED);

        assertEquals(ProjectAttributionStore.Result.CONFLICT, result);
        verify(attributionRepository, never()).insertIfAbsent(any());
    }

    @Test
    void sameFileSameSubjectIsIdempotent() {
        when(attributionRepository.fileAttribution("p-1", "f-1")).thenReturn(Optional.of(row("p-1", "s-1", "file", "f-1")));

        assertEquals(ProjectAttributionStore.Result.EXISTS, store.attribute("p-1", "s-1", "file", "f-1", ProjectAttributionStore.SOURCE_CASCADE));
        verify(attributionRepository, never()).insertIfAbsent(any());
    }

    @Test
    void insertsDenormalizedRow() {
        var result = store.attribute("p-1", "s-1", "file", "f-1", ProjectAttributionStore.SOURCE_UPLOAD);

        assertEquals(ProjectAttributionStore.Result.INSERTED, result);
        var inserted = ArgumentCaptor.forClass(ProjectSubjectAttribution.class);
        verify(attributionRepository).insertIfAbsent(inserted.capture());
        assertEquals("p-1", inserted.getValue().projectId);
        assertEquals("s-1", inserted.getValue().subjectId);
        assertEquals("file", inserted.getValue().targetType);
        assertEquals("f-1", inserted.getValue().targetId);
        assertEquals(ProjectAttributionStore.SOURCE_UPLOAD, inserted.getValue().source);
        // no metadata supplied: the file time is read from file_records so the row is pageable
        assertEquals(ZonedDateTime.parse("2026-08-15T08:00:00Z"), inserted.getValue().targetCreatedAt);
    }

    @Test
    void attributeFileKeepsSuppliedMetadataWithoutLookup() {
        var at = ZonedDateTime.parse("2026-09-01T10:00:00Z");
        store.attributeFile("p-1", "s-1", "f-1", ProjectAttributionStore.SOURCE_INHERITED, "agent-1", at);

        var inserted = ArgumentCaptor.forClass(ProjectSubjectAttribution.class);
        verify(attributionRepository).insertIfAbsent(inserted.capture());
        assertEquals("agent-1", inserted.getValue().agentId);
        assertEquals(at, inserted.getValue().targetCreatedAt);
        verify(fileRecordStore, never()).get(any());
    }

    @Test
    void missingFileWritesNoRow() {
        // the file expired / was deleted: homing it would create a row the list cannot render but the count would include
        when(fileRecordStore.get("f-gone")).thenReturn(Optional.empty());

        var result = store.attributeFile("p-1", "s-1", "f-gone", ProjectAttributionStore.SOURCE_CASCADE, "agent-1", null);

        assertEquals(ProjectAttributionStore.Result.MISSING, result);
        verify(attributionRepository, never()).insertIfAbsent(any());
    }

    @Test
    void filedFilterExcludesRowsWithoutFileTime() {
        when(attributionRepository.filedFileCount("p-1", null, null, null)).thenReturn(3L);

        assertEquals(3L, store.filedFileCount("p-1", null, null, null));
        verify(attributionRepository).filedFileCount("p-1", null, null, null);
    }

    @Test
    void filedFilesPagesOnTheAttributionTable() {
        var expected = List.of(row("p-1", "s-1", "file", "f-1"));
        when(attributionRepository.filedFiles("p-1", "s-1", null, null, 100, 50)).thenReturn(expected);

        var actual = store.filedFiles("p-1", "s-1", null, null, 100, 50);

        assertEquals(expected, actual);
        verify(attributionRepository).filedFiles("p-1", "s-1", null, null, 100, 50);
    }

    @Test
    void sessionsKeepMultiSubjectSemantics() {
        // a second subject for the same session is allowed: only the exact (subject, target) pair dedupes
        when(attributionRepository.exists("s-2", "session", "sess-1")).thenReturn(Boolean.FALSE);
        assertEquals(ProjectAttributionStore.Result.INSERTED, store.attribute("p-1", "s-2", "session", "sess-1", ProjectAttributionStore.SOURCE_ATTRIBUTOR));
        when(attributionRepository.exists("s-2", "session", "sess-1")).thenReturn(Boolean.TRUE);
        assertEquals(ProjectAttributionStore.Result.EXISTS, store.attribute("p-1", "s-2", "session", "sess-1", ProjectAttributionStore.SOURCE_ATTRIBUTOR));
    }

    @Test
    void moveFileReplacesHomeOrUnassigns() {
        var previous = row("p-1", "s-1", "file", "f-1");
        previous.agentId = "agent-1";
        previous.targetCreatedAt = ZonedDateTime.parse("2026-07-01T00:00:00Z");
        when(attributionRepository.fileAttribution("p-1", "f-1")).thenReturn(Optional.of(previous)).thenReturn(Optional.empty());
        store.moveFile("p-1", "s-2", "f-1", ProjectAttributionStore.SOURCE_MANUAL);
        verify(attributionRepository).deleteByProjectAndTarget("p-1", ProjectAttributionStore.TARGET_FILE, "f-1");
        var inserted = ArgumentCaptor.forClass(ProjectSubjectAttribution.class);
        verify(attributionRepository).insertIfAbsent(inserted.capture());
        assertEquals("s-2", inserted.getValue().subjectId);
        assertEquals(ProjectAttributionStore.SOURCE_MANUAL, inserted.getValue().source);
        // the re-homed report keeps its date and producer
        assertEquals("agent-1", inserted.getValue().agentId);
        assertEquals(previous.targetCreatedAt, inserted.getValue().targetCreatedAt);

        store.moveFile("p-1", null, "f-1", ProjectAttributionStore.SOURCE_MANUAL);
        verify(attributionRepository, times(2)).deleteByProjectAndTarget("p-1", ProjectAttributionStore.TARGET_FILE, "f-1");
        verify(attributionRepository, times(1)).insertIfAbsent(any());
    }

    @Test
    void fileSubjectsMapsFileToSubject() {
        when(attributionRepository.fileSubjects("p-1")).thenReturn(Map.of("f-1", "s-1", "f-2", "s-2"));

        var map = store.fileSubjects("p-1");

        assertEquals("s-1", map.get("f-1"));
        assertEquals("s-2", map.get("f-2"));
    }
}
