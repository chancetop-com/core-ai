package ai.core.cli.speech;

import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Runs a picocli command against a stub server and captures stdout, stderr and the exit code.
 * stdin is replaced by a stream that fails the test if a command ever reads it.
 *
 * @author stephen
 */
final class SpeechCommandRunner {
    static Result run(String serverUrl, Object command, String... args) {
        var commandLine = new CommandLine(command);
        var all = new ArrayList<String>(List.of("--server", serverUrl, "--api-key", "test-key"));
        all.addAll(Arrays.asList(args));
        return execute(commandLine, all.toArray(new String[0]));
    }

    static Result execute(CommandLine commandLine, String... args) {
        var originalOut = System.out;
        var originalErr = System.err;
        var originalIn = System.in;
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            System.setIn(new ForbiddenInput());
            var exit = commandLine.execute(args);
            return new Result(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            System.setIn(originalIn);
        }
    }

    record Result(int exit, String out, String err) {
    }

    /** Fake clock and sleeper: every sleep advances the clock instead of waiting. */
    static final class FakeTime {
        private long nanos;
        private int sleeps;

        SpeechVoiceWaiter waiter() {
            return new SpeechVoiceWaiter(() -> nanos, duration -> {
                sleeps++;
                nanos += duration.toNanos();
            }, SpeechVoiceWaiter.POLL_INTERVAL);
        }

        int sleeps() {
            return sleeps;
        }

        long elapsedSeconds() {
            return nanos / 1_000_000_000L;
        }
    }

    private static final class ForbiddenInput extends InputStream {
        @Override
        public int read() throws IOException {
            throw new IOException("the command must not read stdin");
        }
    }
}
