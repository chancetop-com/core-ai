package ai.core.cli.speech;

import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubExitCodes;

import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Polls a voice profile until it settles or the deadline passes. The clock and the sleep are
 * injected so tests can run a 300 second wait without sleeping.
 *
 * @author stephen
 */
final class SpeechVoiceWaiter {
    static final Duration POLL_INTERVAL = Duration.ofSeconds(2);

    static SpeechVoiceWaiter system() {
        return new SpeechVoiceWaiter(System::nanoTime, duration -> Thread.sleep(duration.toMillis()), POLL_INTERVAL);
    }

    private final LongSupplier clockNanos;
    private final Sleeper sleeper;
    private final Duration interval;

    SpeechVoiceWaiter(LongSupplier clockNanos, Sleeper sleeper, Duration interval) {
        this.clockNanos = clockNanos;
        this.sleeper = sleeper;
        this.interval = interval;
    }

    <T> T await(String id, Supplier<T> poll, Predicate<T> settled, long timeoutSeconds) {
        var start = clockNanos.getAsLong();
        var timeoutNanos = Duration.ofSeconds(timeoutSeconds).toNanos();
        while (true) {
            pause();
            var current = poll.get();
            if (settled.test(current)) return current;
            if (clockNanos.getAsLong() - start >= timeoutNanos) {
                throw new HubCliError(HubExitCodes.TIMEOUT, "timed out waiting for voice profile " + id
                        + "; check later with 'core-ai-cli speech voice show " + id + "'");
            }
        }
    }

    private void pause() {
        try {
            sleeper.sleep(interval);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HubCliError(HubExitCodes.TOOL_ERROR, "interrupted while waiting for the voice profile", e);
        }
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }
}
