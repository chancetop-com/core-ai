package ai.core.server.speech;

import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

/**
 * Safety net for voice profiles that nobody is polling: advances stale {@code CREATING_*} rows,
 * retries provider cleanup of {@code DELETING} rows, removes consent of failed rows and anonymizes
 * long-deleted ones. Rows are claimed with {@code FOR UPDATE SKIP LOCKED} so pods never process the
 * same row twice. It only advances rows that already exist and never starts a creation.
 *
 * @author stephen
 */
public class SpeechVoiceReconciliationJob implements Job {
    static final int BATCH = 20;
    static final Duration CREATING_STALE = Duration.ofMinutes(10);
    static final Duration DELETING_STALE = Duration.ofMinutes(5);
    static final Duration ANONYMIZE_AFTER = Duration.ofDays(180);
    private static final Logger LOGGER = LoggerFactory.getLogger(SpeechVoiceReconciliationJob.class);

    @Inject
    SpeechVoiceStore store;
    @Inject
    SpeechVoiceService voiceService;

    @Override
    public void execute(JobContext context) {
        each(store.claimStale(SpeechVoiceStatus.CREATING_CONSENT, Duration.ZERO, CREATING_STALE, BATCH), voiceService::advance);
        each(store.claimStale(SpeechVoiceStatus.CREATING_VOICE, Duration.ZERO, CREATING_STALE, BATCH), voiceService::advance);
        each(store.claimStale(SpeechVoiceStatus.DELETING, DELETING_STALE, DELETING_STALE, BATCH), voiceService::retryDelete);
        each(store.claimFailedConsentCleanup(CREATING_STALE, BATCH), voiceService::cleanupConsent);
        try {
            var anonymized = store.anonymizeDeleted(ANONYMIZE_AFTER, BATCH);
            if (anonymized > 0) LOGGER.info("anonymized deleted voice profiles, count={}", anonymized);
        } catch (RuntimeException e) {
            LOGGER.warn("voice profile anonymization failed", e);
        }
    }

    private void each(List<PgSpeechVoiceRow> rows, Consumer<PgSpeechVoiceRow> action) {
        for (var row : rows) {
            try {
                action.accept(row);
            } catch (RuntimeException e) {
                LOGGER.warn("voice profile reconciliation failed, id={}, status={}", row.id, row.status, e);
            }
        }
    }
}