package ai.core.cli.ui;

import ai.core.api.server.session.ApprovalDecision;
import ai.core.cli.DebugLog;
import ai.core.cli.log.CliLogger;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.MaskingCallback;
import org.jline.reader.Reference;
import org.jline.reader.UserInterruptException;
import org.jline.reader.impl.LineReaderImpl;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

/**
 * @author stephen
 */
@SuppressFBWarnings("LG_LOST_LOGGER_DUE_TO_WEAK_REFERENCE")
public class TerminalUI {
    private static final Logger LOGGER = LoggerFactory.getLogger(TerminalUI.class);

    private static boolean isDumbTerminal(Terminal t) {
        return t == null || Terminal.TYPE_DUMB.equals(t.getType()) || Terminal.TYPE_DUMB_COLOR.equals(t.getType());
    }

    @SuppressFBWarnings("SACM_STATIC_ARRAY_CREATED_IN_METHOD")
    private static Terminal buildTerminal() throws IOException {
        LOGGER.debug("terminal: os.name={}", System.getProperty("os.name", ""));
        for (String providerName : new String[]{"ffm", "jni", "jansi"}) {
            try {
                Terminal t = TerminalBuilder.builder().system(true).provider(providerName).build();
                if (!isDumbTerminal(t)) {
                    LOGGER.debug("terminal: using provider={}", providerName);
                    return t;
                }
                LOGGER.debug("terminal: provider {} returned dumb terminal, skipping", providerName);
                t.close();
            } catch (Exception e) {
                LOGGER.debug("terminal: provider {} failed: {}", providerName, e.getMessage());
            }
        }
        LOGGER.debug("terminal: all providers failed, falling back to default");
        return TerminalBuilder.builder().system(true).build();
    }

    private static PrintWriter wrapWriter(PrintWriter delegate) {
        String os = System.getProperty("os.name", "");
        if (!os.toLowerCase(Locale.ROOT).contains("win")) return delegate;
        return new PrintWriter(new CrLfFilterWriter(delegate), true);
    }

    private final PrintWriter writer;
    private final LineReader jlineReader;
    private final SlashCommandCompleter slashCompleter;
    private final AgentNameCompleter agentNameCompleter;
    private final BufferedReader simpleReader;
    private final PasteBuffer pasteBuffer = new PasteBuffer();
    private final TerminalPasteHandler pasteHandler;
    private final DialogGate dialogs;
    private Terminal terminal;
    private boolean promptMode;

    public TerminalUI() {
        initDebugLogging();
        boolean noConsole = System.console() == null;
        boolean isDumb;
        if (noConsole) {
            isDumb = true;
        } else {
            try {
                this.terminal = buildTerminal();
                isDumb = isDumbTerminal(terminal);
                LOGGER.debug("terminal built: type={}, class={}", terminal.getType(), terminal.getClass().getName());
            } catch (IOException e) {
                LOGGER.warn("terminal build failed: {}", e.getMessage());
                isDumb = true;
            }
            if (isDumb) {
                isDumb = !tryTtyTerminal();
            }
        }
        if (isDumb) {
            this.writer = terminal != null ? terminal.writer() : new PrintWriter(System.out, true, StandardCharsets.UTF_8);
            this.jlineReader = null;
            this.slashCompleter = null;
            this.agentNameCompleter = null;
            this.simpleReader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            this.pasteHandler = new TerminalPasteHandler(terminal, this.writer);
        } else {
            this.writer = wrapWriter(terminal.writer());
            this.slashCompleter = new SlashCommandCompleter();
            this.agentNameCompleter = new AgentNameCompleter();
            this.pasteHandler = new TerminalPasteHandler(terminal, this.writer);
            this.jlineReader = buildJLineReader();
            this.simpleReader = null;
            pasteHandler.enableBracketedPaste();
        }
        this.dialogs = new DialogGate(isDumb ? _ -> announceDialog() : Thread::interrupt);
        CliLogger.setTerminalWriter(this.writer);
    }

    TerminalUI(Terminal terminal) {
        this.terminal = terminal;
        this.writer = terminal.writer();
        this.slashCompleter = new SlashCommandCompleter();
        this.agentNameCompleter = new AgentNameCompleter();
        this.pasteHandler = new TerminalPasteHandler(terminal, this.writer);
        this.jlineReader = buildJLineReader();
        this.simpleReader = null;
        this.dialogs = new DialogGate(Thread::interrupt);
    }

    public DialogGate dialogs() {
        return dialogs;
    }

    public void setSlashCommands(List<ai.core.cli.command.SlashCommand> commands) {
        if (slashCompleter != null) slashCompleter.setCommands(commands);
    }

    public void resetSlashCommands() {
        if (slashCompleter != null) slashCompleter.resetCommands();
    }

    public void setAgentProfiles(List<String> names) {
        if (agentNameCompleter != null) agentNameCompleter.setAgentNames(names);
    }

    public void printStreamingChunk(String chunk) {
        writer.print(chunk);
        writer.flush();
    }

    public void showError(String message) {
        String hint = OutputPanel.parseErrorHint(message);
        writer.println("\n  " + AnsiTheme.ERROR + "✗ " + hint + AnsiTheme.RESET);
        if (!hint.equals(message)) {
            writer.println(AnsiTheme.MUTED + "    " + OutputPanel.truncateError(message) + AnsiTheme.RESET);
        }
        writer.flush();
    }

    public void printInputFrame() {
        writer.println();
        writer.flush();
    }

    public String readInput() {
        try {
            return dialogs.prompt(typed -> readInput(null, typed));
        } catch (UserInterruptException e) {
            return "/exit";
        }
    }

    public String readInput(String promptPrefix) {
        try {
            return dialogs.dialog(_ -> readInput(promptPrefix, null), null);
        } catch (UserInterruptException e) {
            return "/exit";
        }
    }

    private String readInput(String promptPrefix, String typed) {
        setBlockCursor();
        try {
            String input = doReadInput(promptPrefix, typed);
            writer.flush();
            return input;
        } finally {
            restoreCursor();
        }
    }

    public ApprovalDecision askPermission(ApprovalQuestion question) {
        return dialogs.dialog(unexpected -> askPermission(question, unexpected || question.asker() != null), ApprovalDecision.DENY);
    }

    private ApprovalDecision askPermission(ApprovalQuestion question, boolean unexpected) {
        if (unexpected) question.printHeadline(writer);
        if (nobodyCanAnswer()) return question.denyUnanswered(writer);
        var options = question.options();
        int choice = pick(options, options.size(), unexpected);
        if (unexpected) question.printAnswer(writer, choice);
        return question.decision(choice);
    }

    public String readRawLine() {
        return readRawLine(null);
    }

    public String readRawLine(String prompt) {
        return dialogs.dialog(_ -> doReadRawLine(prompt), null);
    }

    private String doReadRawLine(String prompt) {
        if (jlineReader != null) {
            try {
                return prompt != null ? jlineReader.readLine(prompt) : jlineReader.readLine();
            } catch (UserInterruptException | EndOfFileException e) {
                return null;
            }
        }
        if (prompt != null) {
            writer.print(prompt);
            writer.flush();
        }
        try {
            return simpleReader.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    public int pickIndex(List<String> items) {
        return pickIndex(items, Math.min(items.size(), 10));
    }

    private int pickIndex(List<String> items, int limit) {
        return dialogs.dialog(_ -> pick(items, limit, false), -1);
    }

    private int pick(List<String> items, int limit, boolean unexpected) {
        if (items.isEmpty()) return -1;
        if (terminal == null || isDumbTerminal(terminal)) {
            return pickIndexNumeric(items, limit);
        }
        var savedAttrs = terminal.enterRawMode();
        try {
            return new TerminalPicker(terminal, writer, unexpected).pickIndexRaw(items, limit);
        } finally {
            terminal.setAttributes(savedAttrs);
        }
    }

    public int pickIndexAll(List<String> items) {
        return pickIndex(items, items.size());
    }

    public int getTerminalWidth() {
        if (terminal != null) {
            int width = terminal.getWidth();
            if (width > 0) return width;
        }
        return 80;
    }

    public String getTerminalType() {
        return terminal != null ? terminal.getType() : "null";
    }

    public boolean isJLineEnabled() {
        return jlineReader != null;
    }

    public boolean isInteractive() {
        return !promptMode && jlineReader != null && System.console() != null;
    }

    /** Whether a person can answer a prompt: false when stdin or stdout is redirected (scripts, CI). */
    public boolean canPrompt() {
        var console = System.console();
        return console != null && console.isTerminal();
    }

    public void setPromptMode(boolean promptMode) {
        this.promptMode = promptMode;
    }

    public Terminal getTerminal() {
        return terminal;
    }

    public boolean isAnsiSupported() {
        return System.console() != null;
    }

    public PrintWriter getWriter() {
        return writer;
    }

    public PasteBuffer getPasteBuffer() {
        return pasteBuffer;
    }

    public void close() throws IOException {
        pasteHandler.disableBracketedPaste();
        if (terminal != null) terminal.close();
    }

    private void initDebugLogging() {
        boolean isDebug = DebugLog.isEnabled();
        java.util.logging.Logger.getLogger("org.jline").setLevel(isDebug ? Level.FINE : Level.SEVERE);
        if (isDebug) {
            java.util.logging.Logger.getLogger("org.jline").addHandler(new JLineDebugHandler());
        }
    }

    private LineReader buildJLineReader() {
        var reader = LineReaderBuilder.builder()
                .terminal(terminal)
                .appName("core-ai")
                .completer(new org.jline.reader.impl.completer.AggregateCompleter(slashCompleter, agentNameCompleter, new FileReferenceCompleter()))
                .build();
        reader.setOpt(LineReader.Option.AUTO_LIST);
        reader.setOpt(LineReader.Option.AUTO_MENU);
        reader.setOpt(LineReader.Option.LIST_PACKED);
        reader.setOpt(LineReader.Option.AUTO_FRESH_LINE);
        reader.getKeyMaps().get(LineReader.MAIN).bind(new Reference(LineReader.MENU_COMPLETE), "\t");
        registerSlashWidget(reader);
        pasteHandler.registerPasteWidget(reader, pasteBuffer);
        return reader;
    }

    private boolean nobodyCanAnswer() {
        if (!promptMode || simpleReader == null) return false;
        try {
            return !simpleReader.ready();
        } catch (IOException e) {
            return true;
        }
    }

    private void announceDialog() {
        writer.println("\n  " + AnsiTheme.WARNING + "⚠ A tool call needs your approval. Press Enter to answer it." + AnsiTheme.RESET);
        writer.flush();
    }

    private String doReadInput(String promptPrefix, String typed) {
        String prompt = promptPrefix != null
                ? AnsiTheme.PROMPT + promptPrefix + AnsiTheme.RESET
                : AnsiTheme.PROMPT + "❯  " + AnsiTheme.RESET;
        if (jlineReader != null) {
            return readWithJLine(prompt, typed);
        }
        writer.print(prompt);
        writer.flush();
        try {
            return simpleReader.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    private String readWithJLine(String prompt, String typed) {
        try {
            String line = jlineReader.readLine(prompt, null, (MaskingCallback) null, typed);
            if (line == null) return null;
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) {
                String result = pasteHandler.handleWindowsPaste(line, getTerminalWidth());
                if (result != null) return result;
            }
            return line;
        } catch (EndOfFileException | IllegalStateException e) {
            return null;
        }
    }

    private void setBlockCursor() {
        writer.print("\u001B[2 q");
        writer.flush();
    }

    private void restoreCursor() {
        writer.print("\u001B[5 q");
        writer.flush();
    }

    private int pickIndexNumeric(List<String> items, int limit) {
        for (int i = 0; i < limit; i++) {
            writer.println("  " + (i + 1) + ". " + items.get(i));
        }
        writer.print(AnsiTheme.PROMPT + "Enter number (1-" + limit + ", q to cancel): " + AnsiTheme.RESET);
        writer.flush();
        String line = doReadRawLine(null);
        if (line == null || line.isBlank() || "q".equalsIgnoreCase(line.trim())) return -1;
        try {
            int choice = Integer.parseInt(line.trim());
            if (choice >= 1 && choice <= limit) return choice - 1;
        } catch (NumberFormatException ignored) {
            // not a valid number
        }
        return -1;
    }

    private boolean tryTtyTerminal() {
        if (System.console() == null) return false;
        var ttyPath = Path.of("/dev/tty");
        if (!Files.exists(ttyPath)) return false;
        try {
            Terminal oldTerminal = this.terminal;
            this.terminal = TerminalBuilder.builder()
                    .system(false)
                    .streams(Files.newInputStream(ttyPath), Files.newOutputStream(ttyPath))
                    .type("xterm-256color")
                    .name("core-ai")
                    .build();
            if (oldTerminal != null) oldTerminal.close();
            return !isDumbTerminal(this.terminal);
        } catch (IOException e) {
            return false;
        }
    }

    private void registerSlashWidget(LineReader reader) {
        if (!(reader instanceof LineReaderImpl impl)) return;
        impl.getWidgets().put("slash-auto-complete", () -> {
            impl.callWidget(LineReader.SELF_INSERT);
            if ("/".equals(impl.getBuffer().toString())) {
                impl.callWidget(LineReader.LIST_CHOICES);
            }
            return true;
        });
        impl.getKeyMaps().get(LineReader.MAIN).bind(new Reference("slash-auto-complete"), "/");

        impl.getWidgets().put("at-file-complete", () -> {
            impl.callWidget(LineReader.SELF_INSERT);
            String buf = impl.getBuffer().toString();
            if (buf.endsWith("@") && (buf.length() == 1 || buf.charAt(buf.length() - 2) == ' ')) {
                impl.callWidget(LineReader.LIST_CHOICES);
            }
            return true;
        });
        impl.getKeyMaps().get(LineReader.MAIN).bind(new Reference("at-file-complete"), "@");

        impl.getWidgets().put("backspace-refresh", () -> {
            impl.callWidget(LineReader.BACKWARD_DELETE_CHAR);
            org.jline.reader.impl.CompletionHelper.refreshCompletion(impl);
            return true;
        });
        impl.getKeyMaps().get(LineReader.MAIN).bind(new Reference("backspace-refresh"), "\u007F");
        impl.getKeyMaps().get(LineReader.MAIN).bind(new Reference("backspace-refresh"), "\u0008");
    }
}
