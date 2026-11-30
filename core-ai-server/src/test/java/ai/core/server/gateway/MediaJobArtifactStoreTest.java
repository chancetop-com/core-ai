package ai.core.server.gateway;

import ai.core.server.domain.FileRecord;
import ai.core.server.domain.MediaJob;
import ai.core.server.file.FileRecordQuery;
import ai.core.server.file.FileRecordStore;
import ai.core.server.file.FileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Stephen
 */
class MediaJobArtifactStoreTest {
    private MediaJobArtifactStore store;
    private MediaJobStore mediaJobStore;
    private FileRecordStore fileRecordStore;

    @BeforeEach
    void setUp() {
        store = new MediaJobArtifactStore();
        mediaJobStore = mock(MediaJobStore.class);
        fileRecordStore = mock(FileRecordStore.class);
        store.mediaJobStore = mediaJobStore;
        store.fileRecordStore = fileRecordStore;
        store.fileService = mock(FileService.class);
    }

    @Test
    void findsTheMp4SavedByTheVideoTool() {
        var job = new MediaJob();
        job.id = "job-1";
        job.userId = "user-1";
        var record = new FileRecord();
        record.id = "file-1";
        when(fileRecordStore.find(any(FileRecordQuery.class))).thenReturn(List.of(record));

        assertSame(record, store.findSavedVideo(job).orElseThrow());

        var captor = ArgumentCaptor.forClass(FileRecordQuery.class);
        verify(fileRecordStore).find(captor.capture());
        var query = captor.getValue();
        assertEquals("user-1", query.userId);
        assertEquals(List.of(
                "video-" + GatewayVideoHandle.encode("job-1") + ".mp4",
                "video-" + GatewayVideoHandle.encodeLegacy("job-1") + ".mp4"), query.fileNames);
        assertEquals(1, query.limit);
    }

    @Test
    void storeBytesMarksArtifactStored() {
        var job = new MediaJob();
        job.id = "job-1";
        job.userId = "user-1";
        var record = new FileRecord();
        record.id = "file-1";
        record.fileName = "media-job-1.mp4";
        record.contentType = "video/mp4";
        record.size = 11L;
        when(store.fileService.uploadIfAbsent(any(), any(), any(), any())).thenReturn(record);

        var stored = store.storeBytes(job, "video-bytes".getBytes(StandardCharsets.UTF_8), "video/mp4");

        assertSame(record, stored);
        assertEquals("file-1", job.fileId);
        assertEquals("stored", job.artifactState);
        assertEquals(11L, job.artifactSize);
        assertEquals("file-1", capturedReplace().fileId);
        assertEquals("stored", capturedReplace().artifactState);
        assertEquals(11L, capturedReplace().artifactSize);
    }

    @Test
    void claimReturnsWhetherTheConditionalUpdateMatched() {
        when(mediaJobStore.claimArtifact("job-1")).thenReturn(Boolean.FALSE);
        assertFalse(store.claim("job-1"));

        when(mediaJobStore.claimArtifact("job-1")).thenReturn(Boolean.TRUE);
        assertTrue(store.claim("job-1"));
    }

    @Test
    void markUnavailableWritesExpiredState() {
        var job = new MediaJob();
        job.id = "job-1";

        store.markUnavailable(job, "HTTP 404: gone");

        assertEquals("expired", capturedReplace().artifactState);
        assertEquals("HTTP 404: gone", capturedReplace().artifactError);
        assertEquals("expired", job.artifactState);
    }

    private MediaJob capturedReplace() {
        var captor = ArgumentCaptor.forClass(MediaJob.class);
        verify(mediaJobStore, atLeastOnce()).replace(captor.capture());
        return captor.getValue();
    }
}
