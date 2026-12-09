package ai.core.server.trace.maintenance;

import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.trace.SpanStore;
import ai.core.server.trace.TraceDailyStatsStore;
import ai.core.server.trace.TraceQuery;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.domain.Span;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.service.TraceBodyStore;
import ai.core.server.trace.service.TracePayloadStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/**
 * Archives traces older than the retention window to object storage,
 * then deletes the archived traces and their spans from PostgreSQL.
 *
 * @author stephen
 */
public class TraceArchiveService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TraceArchiveService.class);
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final DateTimeFormatter YEAR_MONTH = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final int ARCHIVE_BATCH_SIZE = 50;
    private static final int SPAN_PAGE_SIZE = 10;
    // Azure accepts at most 256MB per single Put Blob. The limit is enforced on the gzip
    // body, so a part is bounded on the uncompressed side: gzip never grows the input
    // materially, keeping every upload well below the 256MB ceiling even for incompressible
    // base64 payloads (which is what trace spans mostly contain).
    private static final long MAX_PART_UNCOMPRESSED_BYTES = 160L * 1024 * 1024;
    private static final long MAX_PART_UPLOAD_BYTES = 256L * 1024 * 1024;
    static final int TRACE_DELETE_BATCH_SIZE = 30;

    @Inject
    TraceDailyStatsStore statsStore;
    @Inject
    TraceStore traceStore;
    @Inject
    SpanStore spanStore;
    @Inject
    TracePayloadStore payloadStore;
    @Inject
    TraceBodyStore bodyStore;

    private final ObjectStorageServiceResolver objectStorageResolver;
    private final String configuredContainer;
    private final String archivePrefix;
    int retentionDays = 30;
    long maxPartUncompressedBytes = MAX_PART_UNCOMPRESSED_BYTES;

    public TraceArchiveService(ObjectStorageServiceResolver objectStorageResolver, String configuredContainer, String archivePrefix) {
        this.objectStorageResolver = objectStorageResolver;
        this.configuredContainer = configuredContainer;
        this.archivePrefix = archivePrefix;
    }

    private ObjectStorageService storageService() {
        return objectStorageResolver.resolve();
    }

    /**
     * Container the archives are written to: the configured {@code trace.archive.container},
     * or the private artifact container by default. Never a public container - archives hold
     * raw prompts, completions and tool payloads.
     */
    String archiveContainer() {
        if (configuredContainer != null && !configuredContainer.isBlank()) return configuredContainer;
        return objectStorageResolver.artifactContainer();
    }

    public int uploadArchive(ZonedDateTime cutoff) {
        int totalCount = checkArchivePrerequisites(cutoff);
        if (totalCount <= 0) return totalCount;

        LocalDate cutoffDate = cutoff.toLocalDate();
        String blobPrefix = (archivePrefix != null ? archivePrefix + "/" : "")
                + String.format("traces-archive/%s/%s", cutoffDate.format(YEAR_MONTH), cutoffDate);

        var state = new ArchiveState();
        try (var partWriter = new ArchivePartWriter(blobPrefix, state)) {
            int offset = 0;
            while (true) {
                var batchQuery = new TraceQuery();
                batchQuery.startBefore = cutoff;
                batchQuery.ascending = true;
                batchQuery.skip = offset;
                batchQuery.limit = ARCHIVE_BATCH_SIZE;
                var batch = traceStore.list(batchQuery);
                if (batch.isEmpty()) break;

                for (var trace : batch) {
                    archiveTrace(trace, partWriter);
                }
                offset += batch.size();
            }
            partWriter.finish();
        } catch (IOException | RuntimeException e) {
            throw new RuntimeException("archive upload failed: " + e.getMessage(), e);
        }

        LOGGER.info("archived {} traces + {} spans in {} parts to {}, cutoff={}",
                totalCount, state.totalSpanCount, state.part - 1, blobPrefix, cutoff);
        return totalCount;
    }

    private int checkArchivePrerequisites(ZonedDateTime cutoff) {
        if (storageService() == null) {
            LOGGER.warn("archive skipped: object storage not configured, cutoff={}", cutoff);
            return -1;
        }

        LocalDate cutoffDate = cutoff.toLocalDate();

        // Safety: verify stats cover the cutoff date before archiving raw data
        long statsCount = countStatsForDate(cutoffDate);
        if (statsCount == 0) {
            LOGGER.warn("archive skipped: no trace_daily_stats for {}, cutoff={}", cutoffDate, cutoff);
            return -1;
        }

        int totalCount = (int) traceStore.countStartedBefore(cutoff);
        if (totalCount == 0) {
            LOGGER.info("no traces to archive, cutoff={}", cutoff);
            return 0;
        }
        return totalCount;
    }

    private void archiveTrace(Trace trace, ArchivePartWriter partWriter) throws IOException {
        if (payloadStore != null) payloadStore.hydrate(trace, true);
        partWriter.writeTrace(trace);
        int offset = 0;
        while (true) {
            var page = loadSpanPage(trace.traceId, offset);
            if (page.isEmpty()) break;
            if (payloadStore != null) payloadStore.hydrate(page, true);
            for (var span : page) {
                partWriter.writeSpan(trace, span);
            }
            offset += page.size();
        }
    }

    private List<Span> loadSpanPage(String traceId, int offset) {
        return spanStore.pageByTrace(traceId, offset, SPAN_PAGE_SIZE);
    }

    public void deleteArchivedTraces(ZonedDateTime cutoff) {
        long totalSpansDeleted = 0;
        long totalTracesDeleted = 0;
        while (true) {
            // always read the oldest page: deleting the traces as we go moves the cursor forward
            // without skip, which would re-scan the whole collection (and fetch every trace doc)
            // on each page - the query plan is a started_at index scan plus TRACE_DELETE_BATCH_SIZE fetches
            var batchQuery = new TraceQuery();
            batchQuery.startBefore = cutoff;
            batchQuery.ascending = true;
            batchQuery.limit = TRACE_DELETE_BATCH_SIZE;
            var batch = traceStore.list(batchQuery);
            if (batch.isEmpty()) break;

            var traceIds = TraceMaintenanceHelper.extractTraceIds(batch);
            var ids = batch.stream().map(t -> t.id).filter(id -> id != null).toList();
            if (ids.isEmpty()) break;

            var bodyRefs = new ArrayList<String>();
            bodyRefs.addAll(spanStore.findBodyRefs(traceIds));
            bodyRefs.addAll(traceStore.findBodyRefs(traceIds));

            totalSpansDeleted += deleteSpans(traceIds);
            if (payloadStore != null) {
                var storageKeys = payloadStore.deleteForTraces(traceIds);
                payloadStore.deleteObjects(storageKeys);
            }

            long deleted = traceStore.deleteByIds(ids);
            if (bodyStore != null) bodyStore.deleteObjects(bodyRefs);
            totalTracesDeleted += deleted;
            if (deleted == 0) break;
            if (totalTracesDeleted % (TRACE_DELETE_BATCH_SIZE * 50) == 0) {
                LOGGER.info("deleting archived traces, deleted {} traces / {} spans so far, cutoff={}",
                        totalTracesDeleted, totalSpansDeleted, cutoff);
            }
        }
        LOGGER.info("deleted {} spans and {} traces with started_at < {}", totalSpansDeleted, totalTracesDeleted, cutoff);
    }

    /**
     * Deletes spans of the given traces in bounded batches inside the store; a single statement
     * over many large spans can exceed the database round-trip limits.
     */
    private long deleteSpans(List<String> traceIds) {
        return spanStore.deleteByTraceIds(traceIds);
    }

    private byte[] archiveLine(String type, Object value) {
        String json = JsonUtil.toJson(value);
        String line = "{\"_type\":\"" + type + "\"," + json.substring(1) + "\n";
        return line.getBytes(StandardCharsets.UTF_8);
    }

    private void deleteTempFileQuietly(Path tempFile) {
        if (tempFile == null) return;
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException e) {
            LOGGER.warn("failed to delete temp file: {}", tempFile, e);
        }
    }

    private long countStatsForDate(LocalDate date) {
        return statsStore.countByDate(date.atStartOfDay(UTC));
    }

    private static final class ArchiveState {
        int part = 1;
        int totalSpanCount;
    }

    /**
     * Streams one archive part at a time into a temp file and uploads it when the
     * uncompressed size budget is reached. Spans are paged, so the heap never holds
     * more than one page of payloads plus the current gzip buffer.
     */
    private final class ArchivePartWriter implements AutoCloseable {
        private final String blobPrefix;
        private final ArchiveState state;
        private Path tempFile;
        private GZIPOutputStream gzipOut;
        private long rawBytes;
        private int spanCount;
        private int traceCount;
        private String headerTraceId;

        ArchivePartWriter(String blobPrefix, ArchiveState state) throws IOException {
            this.blobPrefix = blobPrefix;
            this.state = state;
            open();
        }

        void writeTrace(Trace trace) throws IOException {
            if (trace.traceId != null && trace.traceId.equals(headerTraceId)) return;
            var line = archiveLine("trace", trace);
            rotateIfNeeded(line.length);
            write(line);
            headerTraceId = trace.traceId;
            traceCount++;
        }

        void writeSpan(Trace trace, Span span) throws IOException {
            var line = archiveLine("span", span);
            rotateIfNeeded(line.length);
            writeTrace(trace);
            write(line);
            spanCount++;
        }

        private void rotateIfNeeded(int nextLineBytes) throws IOException {
            if (rawBytes > 0 && rawBytes + nextLineBytes > maxPartUncompressedBytes) {
                finishPart();
                open();
            }
        }

        private void write(byte[] line) throws IOException {
            gzipOut.write(line);
            rawBytes += line.length;
        }

        void finish() throws IOException {
            if (rawBytes > 0) finishPart();
        }

        private void finishPart() throws IOException {
            closeStreams();
            try {
                long compressedBytes = Files.size(tempFile);
                if (compressedBytes > MAX_PART_UPLOAD_BYTES) {
                    throw new IllegalStateException("archive part " + state.part + " is " + compressedBytes
                            + " bytes, above the object storage upload limit of " + MAX_PART_UPLOAD_BYTES);
                }
                String blobName = String.format("%s/part-%04d.json.gz", blobPrefix, state.part);
                storageService().uploadObject(archiveContainer(), blobName, tempFile);
                LOGGER.info("archive part {} uploaded: {} traces, {} spans, raw={} bytes, gzip={} bytes",
                        state.part, traceCount, spanCount, rawBytes, compressedBytes);
                state.totalSpanCount += spanCount;
                state.part++;
            } finally {
                deleteTempFileQuietly(tempFile);
                tempFile = null;
            }
            rawBytes = 0;
            spanCount = 0;
            traceCount = 0;
            headerTraceId = null;
        }

        private void open() throws IOException {
            tempFile = Files.createTempFile("traces-archive-part-", ".json.gz");
            var fileOut = new BufferedOutputStream(Files.newOutputStream(tempFile), 64 * 1024);
            gzipOut = new GZIPOutputStream(fileOut, 64 * 1024);
        }

        private void closeStreams() throws IOException {
            if (gzipOut != null) {
                gzipOut.close();
                gzipOut = null;
            }
        }

        private void closeStreamsQuietly() {
            try {
                closeStreams();
            } catch (IOException e) {
                LOGGER.warn("failed to close archive part stream: {}", tempFile, e);
            }
        }

        @Override
        public void close() {
            closeStreamsQuietly();
            deleteTempFileQuietly(tempFile);
            tempFile = null;
        }
    }
}
