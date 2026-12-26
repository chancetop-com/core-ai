package ai.core.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Splits a PowerShell command line into simple commands and their words, for {@link PowershellReadOnlyChecker}.
 * The result is only present when no part of the line can run code on its own: subexpressions, script blocks,
 * method calls, splatting, escapes and redirections make the split unavailable. Plain {@code $name} words are kept,
 * PowerShell never parses their value as code. Typographic quotes and dashes are rejected because PowerShell treats
 * them like the ASCII ones.
 *
 * @author xander
 */
final class PowershellCommandLexer {
    private static final Set<String> STREAM_MERGES = Set.of("2>&1", "*>&1");
    private static final int STREAM_MERGE_LENGTH = 4;
    private static final String SEPARATORS = " \t\n\r;&|";
    private static final String STOP_PARSING = "--%";
    private static final Pattern TYPOGRAPHIC_QUOTE_OR_DASH = Pattern.compile("[\u2013-\u2015\u2018-\u201F]");

    static Optional<List<List<String>>> split(String source) {
        if (TYPOGRAPHIC_QUOTE_OR_DASH.matcher(source).find()) return Optional.empty();
        var lexer = new PowershellCommandLexer(source);
        while (!lexer.unsafe && lexer.pos < source.length()) {
            lexer.next(source.charAt(lexer.pos));
        }
        lexer.endCommand();
        return lexer.unsafe ? Optional.empty() : Optional.of(lexer.commands);
    }

    private final String source;
    private final List<List<String>> commands = new ArrayList<>();
    private final StringBuilder word = new StringBuilder();
    private List<String> words = new ArrayList<>();
    private boolean inWord;
    private boolean unsafe;
    private int pos;

    private PowershellCommandLexer(String source) {
        this.source = source;
    }

    private void next(char c) {
        switch (c) {
            case ' ', '\t' -> {
                endWord();
                pos++;
            }
            case '\n', '\r', ';', '&', '|' -> {
                endCommand();
                pos++;
            }
            case '\'', '"' -> readQuoted(c);
            case '2', '*' -> readStreamMerge(c);
            case '`', '?', '<', '>', '(', ')', '{', '}', '@' -> unsafe = true;
            case '$' -> appendIf(c, pos + 1 < source.length() && isVariableStart(source.charAt(pos + 1)));
            case '#' -> appendIf(c, inWord);
            default -> appendIf(c, !Character.isISOControl(c) && !Character.isWhitespace(c) && !Character.isSpaceChar(c));
        }
    }

    private void appendIf(char c, boolean literal) {
        if (!literal) {
            unsafe = true;
            return;
        }
        word.append(c);
        inWord = true;
        pos++;
    }

    private void readStreamMerge(char c) {
        int end = pos + STREAM_MERGE_LENGTH;
        if (!inWord && end <= source.length() && STREAM_MERGES.contains(source.substring(pos, end)) && isSeparatorOrEnd(end)) {
            pos = end;
            return;
        }
        appendIf(c, c != '*');
    }

    /**
     * Text right after a closing quote is a word of its own in some positions and part of the same word in others,
     * so it is not accepted.
     */
    private void readQuoted(char quote) {
        int end = source.indexOf(quote, pos + 1);
        if (end < 0 || !isSeparatorOrEnd(end + 1)) {
            unsafe = true;
            return;
        }
        var text = source.substring(pos + 1, end);
        if (quote == '"' && (text.indexOf('$') >= 0 || text.indexOf('`') >= 0)) {
            unsafe = true;
            return;
        }
        word.append(text);
        inWord = true;
        pos = end + 1;
    }

    private boolean isVariableStart(char c) {
        return c == '_' || Character.isLetter(c);
    }

    private boolean isSeparatorOrEnd(int index) {
        return index >= source.length() || SEPARATORS.indexOf(source.charAt(index)) >= 0;
    }

    private void endWord() {
        if (!inWord) return;
        if (STOP_PARSING.contentEquals(word)) unsafe = true;
        words.add(word.toString());
        word.setLength(0);
        inWord = false;
    }

    private void endCommand() {
        endWord();
        if (words.isEmpty()) return;
        commands.add(words);
        words = new ArrayList<>();
    }
}
