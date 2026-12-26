package ai.core.cli.ui;

import org.jline.reader.LineReader;
import org.jline.reader.Reference;
import org.jline.reader.impl.LineReaderImpl;
import org.jline.terminal.Terminal;
import org.jline.utils.NonBlockingReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.PrintWriter;

/**
 * Handles paste-related logic for TerminalUI including bracketed paste mode,
 * Windows paste buffer draining, and paste content display.
 * A dialog takes the keyboard by interrupting the prompt. A paste that is under way is read to its end first, otherwise
 * its rest would arrive as typed keys, and the interrupt is passed on to the prompt afterwards.
 *
 * @author xander
 */
class TerminalPasteHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(TerminalPasteHandler.class);
    private static final String PASTE_END_MARKER = "\u001B[201~";
    private static final String BRACKETED_PASTE_ON = "\u001B[?2004h";
    private static final String BRACKETED_PASTE_OFF = "\u001B[?2004l";
    private static final int MAX_PASTE_CHARS = 500_000;

    private final Terminal terminal;
    private final PrintWriter writer;

    TerminalPasteHandler(Terminal terminal, PrintWriter writer) {
        this.terminal = terminal;
        this.writer = writer;
    }

    void enableBracketedPaste() {
        if (terminal != null) {
            terminal.writer().print(BRACKETED_PASTE_ON);
            terminal.writer().flush();
        }
    }

    void disableBracketedPaste() {
        if (terminal != null) {
            terminal.writer().print(BRACKETED_PASTE_OFF);
            terminal.writer().flush();
        }
    }

    String handleWindowsPaste(String line, int terminalWidth) {
        LOGGER.debug("windows input: readLine returned ({} chars), checking for remaining...", line.length());
        String remaining = drainRemainingPasteBuffer();
        if (remaining == null || remaining.isEmpty()) {
            LOGGER.debug("windows input: no remaining content found");
            return null;
        }
        String result = line + "\n" + remaining;
        LOGGER.debug("windows paste: {} + {} = {} chars", line.length(), remaining.length(), result.length());
        int lines = (int) result.chars().filter(c -> c == '\n').count() + 1;
        writer.println(AnsiTheme.MUTED + "  [Pasted " + result.length() + " chars, " + lines + " lines]" + AnsiTheme.RESET);
        writer.flush();
        return result;
    }

    String drainRemainingPasteBuffer() {
        var sb = new StringBuilder();
        readPaste(reader -> {
            int c = reader.read(50L);
            if (c >= 0 && c != '\r') sb.append((char) c);
            return c >= 0 && sb.length() < MAX_PASTE_CHARS;
        });
        LOGGER.debug("drain paste buffer: collected {} chars", sb.length());
        return sb.isEmpty() ? null : sb.toString().trim();
    }

    String readBracketedPaste() {
        if (terminal == null) return "";
        var sb = new StringBuilder();
        readPaste(reader -> {
            int c = reader.read(200L);
            if (c < 0) return false;
            sb.append((char) c);
            int marker = sb.length() - PASTE_END_MARKER.length();
            if (marker < 0 || !PASTE_END_MARKER.equals(sb.substring(marker))) return sb.length() < MAX_PASTE_CHARS;
            sb.setLength(marker);
            return false;
        });
        return sb.toString();
    }

    private void readPaste(PasteStep step) {
        var reader = terminal.reader();
        boolean interrupted = false;
        boolean more = true;
        while (more) {
            try {
                more = step.read(reader);
            } catch (InterruptedIOException e) {
                interrupted = true;
            } catch (IOException e) {
                LOGGER.debug("paste read error: {}", e.getMessage());
                more = false;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    void registerPasteWidget(LineReader reader, PasteBuffer pasteBuffer) {
        if (!(reader instanceof LineReaderImpl impl)) return;

        impl.getWidgets().put("bracketed-paste", () -> {
            LOGGER.debug("bracketed-paste widget triggered");
            String pasted = readBracketedPaste();
            String normalized = pasted.replace("\r\n", "\n").replace('\r', '\n');
            if (pasteBuffer.isLarge(normalized)) {
                impl.getBuffer().write(pasteBuffer.store(normalized));
            } else {
                impl.getBuffer().write(normalized);
            }
            impl.redrawLine();
            return true;
        });

        impl.getKeyMaps().get(LineReader.MAIN)
                .bind(new Reference("bracketed-paste"), "\u001B[200~");
    }

    @FunctionalInterface
    private interface PasteStep {
        /** @return whether more of the paste may follow */
        boolean read(NonBlockingReader reader) throws IOException;
    }
}
