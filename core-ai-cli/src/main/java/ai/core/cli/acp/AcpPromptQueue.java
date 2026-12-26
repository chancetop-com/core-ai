package ai.core.cli.acp;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Runs the prompts of one session one after the other: the protocol library takes the next prompt as soon as
 * the user stops one, while the stopped one is still on its way out of the agent.
 * They run on virtual threads like the turns of the terminal and the desktop, because only there does a stop
 * break a read from the network, so a model that says nothing does not hold up the next prompt.
 *
 * @author xander
 */
final class AcpPromptQueue {
    // the library hands every message to a thread of its own, so what an editor sends in one go can arrive in another order
    static final Duration OUT_OF_ORDER = Duration.ofMillis(100);

    private static <T> T onVirtualThread(Supplier<T> prompt) {
        var task = new FutureTask<>(prompt::get);
        awaitEnd(Thread.ofVirtual().name("acp-prompt").start(task));
        if (task.state() == Future.State.FAILED) throw failure(task.exceptionNow());
        return task.resultNow();
    }

    /** An interrupt is meant for the prompt, not for the wait: the next one must not start before this one has ended. */
    private static void awaitEnd(Thread prompt) {
        var interrupted = false;
        while (prompt.isAlive()) {
            try {
                prompt.join();
            } catch (InterruptedException e) {
                interrupted = true;
                prompt.interrupt();
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static RuntimeException failure(Throwable thrown) {
        if (thrown instanceof Error error) throw error;
        return thrown instanceof RuntimeException exception ? exception : new IllegalStateException(thrown);
    }

    private final Runnable forgetStop;
    private final Runnable stopRunning;
    private final ReentrantLock turn = new ReentrantLock(true);
    // guards the three below; a stop holds it until it is through, so that nothing of it reaches into the next prompt
    private final Object stopLock = new Object();
    private final List<Ticket> waiting = new ArrayList<>();
    private Ticket latest;
    private boolean closed;

    /**
     * @param forgetStop  makes the agent ready for a prompt after an earlier one was stopped
     * @param stopRunning stops what the agent is doing
     */
    AcpPromptQueue(Runnable forgetStop, Runnable stopRunning) {
        this.forgetStop = forgetStop;
        this.stopRunning = stopRunning;
    }

    /** @param ifStopped the result when the user stops the prompt before its turn comes */
    <T> T run(Supplier<T> prompt, T ifStopped) {
        var ticket = new Ticket(System.nanoTime());
        synchronized (stopLock) {
            waiting.add(ticket);
        }
        turn.lock();
        try {
            return start(ticket) ? onVirtualThread(prompt) : ifStopped;
        } finally {
            turn.unlock();
        }
    }

    /**
     * Stops the running prompt, or, when that is stopped already, the ones behind it. A prompt only gets behind
     * another one after a stop, so the first stop never means one that waits, even if it is handled late. Neither
     * does a stop mean a prompt that came after it or at the same moment: an editor may stop twice before it sends
     * the next prompt, and nobody can read and stop that one so fast.
     */
    void stop() {
        stop(System.nanoTime());
    }

    void stop(long pressedAt) {
        synchronized (stopLock) {
            if (latest != null && latest.stopped) {
                waiting.stream().filter(ticket -> pressedAt - ticket.arrivedAt > OUT_OF_ORDER.toNanos()).forEach(ticket -> ticket.stopped = true);
            } else if (latest == null || pressedAt - latest.arrivedAt > 0) {
                if (latest != null) latest.stopped = true;
                stopRunning.run();
            }
        }
    }

    /** Starts no further prompt, for an editor that is gone. The one that runs goes on. */
    void close() {
        synchronized (stopLock) {
            closed = true;
        }
    }

    private boolean start(Ticket ticket) {
        synchronized (stopLock) {
            waiting.remove(ticket);
            if (closed || ticket.stopped) return false;
            latest = ticket;
            forgetStop.run();
            return true;
        }
    }

    private static final class Ticket {
        private final long arrivedAt;
        private boolean stopped;

        Ticket(long arrivedAt) {
            this.arrivedAt = arrivedAt;
        }
    }
}
