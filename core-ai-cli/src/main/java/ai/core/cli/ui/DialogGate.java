package ai.core.cli.ui;

import org.jline.reader.UserInterruptException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Lets one reader at a time have the terminal. Subagents ask for approval from their own threads, while the
 * user may be typing at the input prompt or answering somebody else.
 * <ul>
 *   <li>{@code dialog} runs a question alone, in arrival order. It takes the keyboard from the input prompt and
 *       returns the {@code cancelled} value when the asking thread is interrupted before the question is shown. The
 *       question is told whether it is unexpected, i.e. the user was busy with something else when it was asked.</li>
 *   <li>{@code prompt} reads a line of input, gives way to dialogs, and then resumes with the text typed so far.</li>
 *   <li>{@code output} prints session output; while a dialog is open it is held back and printed afterwards, so it
 *       cannot tear the question apart.</li>
 *   <li>{@code betweenDialogs} changes the terminal mode without pulling it from under an open dialog.</li>
 * </ul>
 *
 * @author xander
 */
public final class DialogGate {
    private static final Logger LOGGER = LoggerFactory.getLogger(DialogGate.class);

    private final Consumer<Thread> takeKeyboard;
    private final ReentrantLock dialogs = new ReentrantLock(true);
    private final ReentrantLock keyboard = new ReentrantLock();
    private final Condition keyboardChanged = keyboard.newCondition();
    private final ReentrantLock screen = new ReentrantLock();
    private final Deque<Runnable> heldOutput = new ArrayDeque<>();
    private Thread promptReader;
    private boolean promptGaveWay;
    private int requested;
    private boolean dialogOpen;
    private volatile Runnable beforeDialog = () -> { };
    private volatile Runnable afterDialog = () -> { };

    public DialogGate(Consumer<Thread> takeKeyboard) {
        this.takeKeyboard = takeKeyboard;
    }

    public void onDialog(Runnable before, Runnable after) {
        this.beforeDialog = before;
        this.afterDialog = after;
    }

    public <T> T dialog(Function<Boolean, T> question, T cancelled) {
        boolean unexpected = requestKeyboard();
        try {
            return askInTurn(question, unexpected, cancelled);
        } catch (InterruptedException e) {
            LOGGER.debug("dialog cancelled before it was shown");
            return cancelled;
        } finally {
            releaseKeyboard();
        }
    }

    public String prompt(UnaryOperator<String> reader) {
        String typed = null;
        while (true) {
            enterPrompt();
            try {
                return reader.apply(typed);
            } catch (UserInterruptException e) {
                if (!hasGivenWay()) throw e;
                typed = e.getPartialLine();
            } finally {
                leavePrompt();
            }
        }
    }

    public void output(Runnable output) {
        screen.lock();
        try {
            if (dialogOpen) {
                heldOutput.add(output);
            } else {
                output.run();
            }
        } finally {
            screen.unlock();
        }
    }

    public void betweenDialogs(Runnable change) {
        dialogs.lock();
        try {
            change.run();
        } finally {
            dialogs.unlock();
        }
    }

    private <T> T askInTurn(Function<Boolean, T> question, boolean unexpected, T cancelled) throws InterruptedException {
        dialogs.lockInterruptibly();
        try {
            awaitPromptReader();
            return ask(question, unexpected, cancelled);
        } finally {
            dialogs.unlock();
        }
    }

    private <T> T ask(Function<Boolean, T> question, boolean unexpected, T cancelled) {
        holdOutput();
        try {
            beforeDialog.run();
            if (Thread.currentThread().isInterrupted()) return cancelled;
            return question.apply(unexpected);
        } finally {
            afterDialog.run();
            printHeldOutput();
        }
    }

    private void holdOutput() {
        screen.lock();
        try {
            dialogOpen = true;
        } finally {
            screen.unlock();
        }
    }

    private void printHeldOutput() {
        screen.lock();
        try {
            while (!heldOutput.isEmpty()) {
                printHeld(heldOutput.poll());
            }
            dialogOpen = false;
        } finally {
            screen.unlock();
        }
    }

    private void printHeld(Runnable output) {
        try {
            output.run();
        } catch (RuntimeException e) {
            LOGGER.error("failed to print output held back by a dialog", e);
        }
    }

    private boolean requestKeyboard() {
        keyboard.lock();
        try {
            boolean busy = requested > 0 || promptReader != null;
            requested++;
            if (promptReader != null && !promptGaveWay) {
                promptGaveWay = true;
                takeKeyboard.accept(promptReader);
            }
            return busy;
        } finally {
            keyboard.unlock();
        }
    }

    private void releaseKeyboard() {
        keyboard.lock();
        try {
            requested--;
            keyboardChanged.signalAll();
        } finally {
            keyboard.unlock();
        }
    }

    private void awaitPromptReader() throws InterruptedException {
        keyboard.lock();
        try {
            while (promptReader != null) keyboardChanged.await();
        } finally {
            keyboard.unlock();
        }
    }

    private void enterPrompt() {
        keyboard.lock();
        try {
            while (requested > 0) keyboardChanged.awaitUninterruptibly();
            promptReader = Thread.currentThread();
            promptGaveWay = false;
        } finally {
            keyboard.unlock();
        }
    }

    private boolean hasGivenWay() {
        keyboard.lock();
        try {
            return promptGaveWay;
        } finally {
            keyboard.unlock();
        }
    }

    private void leavePrompt() {
        keyboard.lock();
        try {
            if (promptGaveWay) Thread.interrupted();
            promptReader = null;
            keyboardChanged.signalAll();
        } finally {
            keyboard.unlock();
        }
    }
}
