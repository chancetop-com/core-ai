package ai.core.cli.listener;

import ai.core.agent.Agent;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.AgentSession;
import ai.core.api.server.session.ReasoningChunkEvent;
import ai.core.api.server.session.TextChunkEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.cli.ui.AnsiTheme;
import ai.core.cli.ui.TerminalUI;
import ai.core.llm.domain.Usage;
import org.jline.terminal.Attributes;
import org.jline.utils.NonBlockingReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * While a turn runs, a background thread watches the terminal for ESC and Ctrl+C. It has to be off whenever a dialog
 * reads the keyboard, so it is started and stopped only between dialogs or by the dialog itself. Every thread has a
 * stop flag of its own: questions can follow each other so closely that a thread is stopped before it began to read.
 *
 * @author stephen
 */
public class CliEventListener extends BaseEventListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(CliEventListener.class);

    private static final int ESC = 27;
    private static final int CTRL_C = 3;
    private static final long ESC_READER_STOP_MILLIS = 1000;

    private static String truncate(String text) {
        if (text == null) return "null";
        return text.length() <= 200 ? text : text.substring(0, 200) + "...(" + text.length() + " chars)";
    }

    private static String fmtK(long n) {
        return String.format("%.1fk", n / 1000.0);
    }

    private final Agent agent;
    private final AtomicBoolean turnRunning = new AtomicBoolean(false);
    private volatile long turnTokensBefore;
    private volatile long turnInputBefore;
    private volatile long turnOutputBefore;
    private volatile long turnCachedBefore;
    private Thread escReaderThread;
    private AtomicBoolean escReaderActive;
    private Attributes savedTerminalAttributes;
    private boolean spinnerPaused;

    public CliEventListener(TerminalUI ui, AgentSession session, Agent agent) {
        super(ui, session);
        this.agent = agent;
    }

    public AgentEventListener behindDialogs() {
        ui.dialogs().onDialog(this::pauseForDialog, this::resumeAfterDialog);
        return new DialogAwareListener(this, ui.dialogs());
    }

    private void pauseForDialog() {
        spinnerPaused = panel.stopSpinnerIfActive();
        panel.getMarkdownRenderer().flush();
        stopEscReader();
    }

    private void resumeAfterDialog() {
        if (!turnRunning.get()) return;
        startEscReader();
        if (spinnerPaused) panel.startSpinner();
    }

    @Override
    public void prepareTurn() {
        super.prepareTurn();
        trackTurnUsage();
        ui.dialogs().betweenDialogs(() -> {
            turnRunning.set(true);
            var terminal = ui.getTerminal();
            if (terminal != null) {
                savedTerminalAttributes = terminal.getAttributes();
                terminal.enterRawMode();
            }
            startEscReader();
        });
    }

    private void trackTurnUsage() {
        var usage = agent.getCurrentTokenUsage();
        turnTokensBefore = usage.getTotalTokens();
        turnInputBefore = usage.getPromptTokens();
        turnOutputBefore = usage.getCompletionTokens();
        var details = usage.getPromptTokensDetails();
        turnCachedBefore = details != null ? details.cachedTokens : 0;
        var subagentUsage = new Usage();
        agent.getExecutionContext().setTokenCostCallback(subagentUsage::add);
        panel.getSpinner().setStatsSupplier(() -> {
            var u = agent.getCurrentTokenUsage();
            long tokens = u.getTotalTokens() - turnTokensBefore + subagentUsage.getTotalTokens();
            if (tokens == 0) return null;
            long input = u.getPromptTokens() - turnInputBefore + subagentUsage.getPromptTokens();
            long output = u.getCompletionTokens() - turnOutputBefore + subagentUsage.getCompletionTokens();
            var sb = new StringBuilder(64);
            sb.append(String.format("%s tokens (\u2191 %s \u2193 %s", fmtK(tokens), fmtK(input), fmtK(output)));
            var promptDetails = u.getPromptTokensDetails();
            long cached = promptDetails != null ? promptDetails.cachedTokens - turnCachedBefore : 0;
            if (cached > 0) {
                sb.append(" ~").append(fmtK(cached));
            }
            sb.append(')');
            int tasks = Math.max(0, getRunTasksCount());
            int tools = getRunTasksToolCount();
            if (tasks > 0) sb.append(" | ").append(tasks).append(tasks == 1 ? " task" : " tasks");
            if (tools > 0) sb.append(" | ").append(tools).append(tools == 1 ? " tool" : " tools");
            return sb.toString();
        });
    }

    @Override
    protected void printTurnSummary() {
        long elapsed = panel.getSpinner().getElapsedMs();
        var event = lastTurnComplete.get();
        Long inputTokens = event != null ? event.inputTokens : null;
        Long outputTokens = event != null ? event.outputTokens : null;
        var details = agent.getCurrentTokenUsage().getPromptTokensDetails();
        Long cachedTokens = details != null ? (long) details.cachedTokens : null;
        Double costUsd = event != null ? event.costUsd : null;
        panel.turnSummary(elapsed, inputTokens, outputTokens, cachedTokens, costUsd, budgetSummary());
    }

    private String budgetSummary() {
        var context = agent.getExecutionContext();
        var budget = context == null ? null : context.getRunBudget();
        if (budget == null) return null;
        var parts = new StringBuilder(48);
        if (budget.tokens() != null && budget.tokens().limitTokens() > 0) {
            long percent = Math.round(100.0 * budget.tokens().spentTokens() / budget.tokens().limitTokens());
            parts.append(percent).append("% tokens");
        }
        if (budget.cost() != null && budget.cost().limitMicros() > 0) {
            if (!parts.isEmpty()) parts.append(" | ");
            parts.append(String.format("$%.4f/$%.2f",
                    budget.cost().spentMicros() / (double) ai.core.agent.budget.CostBudget.MICROS_PER_USD,
                    budget.cost().limitMicros() / (double) ai.core.agent.budget.CostBudget.MICROS_PER_USD));
        }
        return parts.isEmpty() ? null : "budget " + parts;
    }

    @Override
    public void waitForTurn() {
        super.waitForTurn();
        ui.dialogs().betweenDialogs(() -> {
            turnRunning.set(false);
            stopEscReader();
            var terminal = ui.getTerminal();
            if (terminal != null && savedTerminalAttributes != null) {
                terminal.setAttributes(savedTerminalAttributes);
            }
        });
    }

    @Override
    public void onReasoningChunk(ReasoningChunkEvent event) {
        LOGGER.debug("reasoning chunk: length={}", event.chunk.length());
        super.onReasoningChunk(event);
    }

    @Override
    public void onTextChunk(TextChunkEvent event) {
        LOGGER.debug("text chunk: length={}", event.chunk.length());
        super.onTextChunk(event);
    }

    @Override
    public void onToolStart(ToolStartEvent event) {
        LOGGER.debug("tool start: {} callId={} args={}", event.toolName, event.callId, truncate(event.arguments));
        if (!isBackgroundTaskTool(event)) {
            panel.stopSpinnerIfActive();
            panel.getMarkdownRenderer().flush();
            showSkillHintIfApplicable(event);
        }
        super.onToolStart(event);
    }

    private void showSkillHintIfApplicable(ToolStartEvent event) {
        if (!"read_file".equals(event.toolName) || event.arguments == null) return;
        String skillName = extractSkillName(event.arguments);
        if (skillName != null) {
            ui.getWriter().println("\n  " + AnsiTheme.CMD_NAME + "\uD83D\uDCD6 Using skill: " + skillName + AnsiTheme.RESET);
            ui.getWriter().flush();
        }
    }

    private String extractSkillName(String arguments) {
        int idx = arguments.indexOf("SKILL.md");
        if (idx < 0) return null;
        String before = arguments.substring(0, idx);
        int lastSlash = before.lastIndexOf('/');
        if (lastSlash < 0) return null;
        int secondLastSlash = before.lastIndexOf('/', lastSlash - 1);
        if (secondLastSlash < 0) return null;
        return before.substring(secondLastSlash + 1, lastSlash);
    }

    @Override
    public void onToolResult(ToolResultEvent event) {
        LOGGER.debug("tool result: {} callId={} status={} result={}",
                event.toolName, event.callId, event.status, truncate(event.result));
        super.onToolResult(event);
    }

    @Override
    public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
        LOGGER.debug("tool approval request: {} callId={} taskId={}", event.toolName, event.callId, event.taskId);
        super.onToolApprovalRequest(event);
        LOGGER.debug("tool approval sent: {} callId={}", event.toolName, event.callId);
    }

    private void startEscReader() {
        escReaderActive = new AtomicBoolean(true);
        var ttyFile = new File("/dev/tty");
        if (ttyFile.exists()) {
            LOGGER.debug("ESC reader: using /dev/tty");
            startTtyEscReader(ttyFile);
            return;
        }
        var terminal = ui.getTerminal();
        if (terminal != null && ui.isJLineEnabled()) {
            LOGGER.debug("ESC reader: using JLine, terminal type={}", terminal.getType());
            startJLineEscReader(terminal);
            return;
        }
        LOGGER.debug("ESC reader: not available, terminal={}, jlineEnabled={}", terminal, ui.isJLineEnabled());
    }

    private void startJLineEscReader(org.jline.terminal.Terminal terminal) {
        var active = escReaderActive;
        escReaderThread = new Thread(() -> {
            try {
                var reader = terminal.reader();
                LOGGER.debug("ESC reader: started, reader class={}", reader.getClass().getName());
                while (turnRunning.get() && active.get()) {
                    int ch = reader.read(50L);
                    if (ch == ESC || ch == CTRL_C) {
                        if (ch == CTRL_C) {
                            LOGGER.debug("Ctrl+C pressed (jline), cancelling turn");
                            cancelTurn();
                            continue;
                        }
                        int next = reader.read(50L);
                        if (next == NonBlockingReader.READ_EXPIRED) {
                            LOGGER.debug("ESC pressed (jline), cancelling turn");
                            cancelTurn();
                            continue;
                        }
                        drainEscapeSequence(reader, next);
                    }
                }
            } catch (Exception e) {
                LOGGER.debug("jline esc reader error: {}", e.getMessage());
            }
        }, "esc-reader");
        escReaderThread.setDaemon(true);
        escReaderThread.start();
    }

    private void cancelTurn() {
        try {
            session.cancelTurn();
        } catch (RuntimeException e) {
            LOGGER.debug("cancelTurn failed: {}", e.getMessage());
        }
    }

    private void drainEscapeSequence(NonBlockingReader reader, int firstByte) {
        // An escape sequence is typically ESC [ <params> <final_byte>
        // Drain remaining bytes with a short timeout until we get the final byte
        // or until no more bytes are available
        try {
            int ch = firstByte;
            while (ch != NonBlockingReader.EOF) {
                // CSI sequences: ESC [ ... final byte in 0x40-0x7E
                // SS3 sequences: ESC O <final byte>
                if (ch >= 0x40 && ch <= 0x7E) {
                    break; // final byte of escape sequence
                }
                ch = reader.read(20L);
            }
        } catch (Exception e) {
            LOGGER.trace("Failed to drain escape sequence: {}", e.getMessage());
        }
    }

    private void startTtyEscReader(File ttyFile) {
        var active = escReaderActive;
        escReaderThread = new Thread(() -> {
            stty("-icanon", "-echo", "-isig");
            boolean cancelled = pollCancelKey(ttyFile, active);
            stty("sane");
            if (cancelled) {
                LOGGER.debug("cancel key pressed (tty), cancelling turn");
                session.cancelTurn();
            }
        }, "esc-reader");
        escReaderThread.setDaemon(true);
        escReaderThread.start();
    }

    @SuppressWarnings("PMD.AvoidFileStream")
    @edu.umd.cs.findbugs.annotations.SuppressFBWarnings("IOI_USE_OF_FILE_STREAM_CONSTRUCTORS")
    private boolean pollCancelKey(File ttyFile, AtomicBoolean active) {
        try (var ttyIn = new FileInputStream(ttyFile)) {
            byte[] buf = new byte[8];
            while (turnRunning.get() && active.get()) {
                if (ttyIn.available() > 0) {
                    int n = ttyIn.read(buf);
                    if (n == 1 && (buf[0] == ESC || buf[0] == CTRL_C)) {
                        return true;
                    }
                } else {
                    Thread.sleep(50);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOGGER.debug("esc reader error: {}", e.getMessage());
        }
        return false;
    }

    private void stopEscReader() {
        if (escReaderThread == null) return;
        escReaderActive.set(false);
        var reader = escReaderThread;
        escReaderThread = null;
        finish(() -> reader.join(ESC_READER_STOP_MILLIS));
        if (new File("/dev/tty").exists()) {
            stty("sane");
        }
    }

    private void stty(String... args) {
        try {
            var cmd = new String[args.length + 1];
            cmd[0] = "stty";
            System.arraycopy(args, 0, cmd, 1, args.length);
            var process = new ProcessBuilder(cmd)
                    .redirectInput(new File("/dev/tty"))
                    .redirectOutput(new File("/dev/tty"))
                    .start();
            finish(process::waitFor);
        } catch (IOException e) {
            LOGGER.debug("stty failed: {}", e.getMessage());
        }
    }

    /**
     * Waits to the end even when the asking subagent is cancelled meanwhile, since a terminal mode that changes later
     * would hit the next reader, and leaves the interrupt for the dialog to see.
     */
    private void finish(Wait wait) {
        boolean interrupted = false;
        while (true) {
            try {
                wait.await();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    @FunctionalInterface
    private interface Wait {
        void await() throws InterruptedException;
    }
}
