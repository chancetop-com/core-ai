package ai.core.cli.auth;

import java.io.File;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Mutual exclusion between processes, some of them not Java: whoever creates the file holds the lock,
 * and deleting the file releases it. The file names its holder, so that a process which was suspended
 * for too long does not release the lock of the one that took over. A file nobody deleted belongs to a
 * process that died; only the holder of a second file may remove it, so that two waiting processes
 * cannot both take over.
 *
 * @author xander
 */
final class SignInLock {
    /** Longer than any renewal can take, see the request timeout of the holders. */
    private static final long ABANDONED_MILLIS = Duration.ofSeconds(75).toMillis();
    private static final long WAIT_MILLIS = Duration.ofSeconds(90).toMillis();
    private static final long POLL_MILLIS = 100;

    /** False when the file exists. */
    private static boolean create(Path path, String content) throws IOException {
        try {
            Files.writeString(path, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return true;
        } catch (FileAlreadyExistsException e) {
            return false;
        } catch (AccessDeniedException e) {
            // Windows says this about a file that is just being deleted
            if (File.separatorChar == '\\') return false;
            throw e;
        }
    }

    private static boolean abandoned(Path path) {
        try {
            return System.currentTimeMillis() - Files.getLastModifiedTime(path).toMillis() > ABANDONED_MILLIS;
        } catch (IOException e) {
            // released in the meantime
            return false;
        }
    }

    private static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // the next process treats it as abandoned
        }
    }

    private final Path file;
    private final Path takeover;

    SignInLock(Path file) {
        this.file = file;
        this.takeover = file.resolveSibling(file.getFileName() + ".takeover");
    }

    <T> T hold(Supplier<T> action) {
        var holder = UUID.randomUUID().toString();
        acquire(holder);
        try {
            return action.get();
        } finally {
            release(holder);
        }
    }

    private void release(String holder) {
        try {
            if (holder.equals(Files.readString(file))) delete(file);
        } catch (IOException ignored) {
            // taken over and released by another process
        }
    }

    private void acquire(String holder) {
        long deadline = System.nanoTime() + Duration.ofMillis(WAIT_MILLIS).toNanos();
        while (!tryAcquire(holder)) {
            if (System.nanoTime() > deadline) throw new IllegalStateException("The ChatGPT sign-in is being renewed by another process. Try again.");
            pause();
        }
    }

    private boolean tryAcquire(String holder) {
        try {
            if (create(file, holder)) return true;
            if (abandoned(file)) removeAbandoned();
            return false;
        } catch (IOException e) {
            throw new IllegalStateException("Could not lock the ChatGPT sign-in: " + e.getMessage(), e);
        }
    }

    private void removeAbandoned() throws IOException {
        if (!create(takeover, "")) {
            if (abandoned(takeover)) delete(takeover);
            return;
        }
        try {
            // another process may have removed it and taken the lock since this one looked
            if (abandoned(file)) delete(file);
        } finally {
            delete(takeover);
        }
    }

    private void pause() {
        try {
            Thread.sleep(POLL_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the ChatGPT sign-in", e);
        }
    }
}
