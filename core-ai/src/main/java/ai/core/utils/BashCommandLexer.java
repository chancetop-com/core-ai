package ai.core.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Splits a bash/zsh command line into simple commands and their words, for {@link BashReadOnlyChecker}.
 * The result is only present when every word is literal: anything the shell would expand, substitute or
 * redirect makes the split unavailable, because the words seen here would not be the words that run. So does a
 * carriage return, which Unix shells keep as part of the word.
 *
 * @author xander
 */
final class BashCommandLexer {
    private static final String STDERR_TO_STDOUT = "2>&1";
    private static final String SEPARATORS = " \t\n;&|";
    private static final String ESCAPABLE_IN_DOUBLE_QUOTES = "$`\"\\";
    private static final Pattern LITERAL_BRACES = Pattern.compile("\\{[A-Za-z0-9_+/-]*}");

    static Optional<List<List<String>>> split(String source) {
        var lexer = new BashCommandLexer(source);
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

    private BashCommandLexer(String source) {
        this.source = source;
    }

    private void next(char c) {
        switch (c) {
            case ' ', '\t' -> {
                endWord();
                pos++;
            }
            case '\n', ';', '&', '|' -> {
                endCommand();
                pos++;
            }
            case '\\' -> readEscape();
            case '\'' -> readSingleQuoted();
            case '"' -> readDoubleQuoted();
            case '`', '*', '?', '[', ']', '<', '>', '(', ')' -> unsafe = true;
            case '$' -> appendIf(c, isSeparatorOrEnd(pos + 1));
            case '#' -> appendIf(c, inWord);
            case '{' -> appendIf(c, LITERAL_BRACES.matcher(source).region(pos, source.length()).lookingAt());
            case '2' -> readDigitOrMerge(c);
            default -> appendIf(c, !Character.isISOControl(c) && !Character.isWhitespace(c));
        }
    }

    private void appendIf(char c, boolean literal) {
        if (!literal) {
            unsafe = true;
            return;
        }
        append(c);
        pos++;
    }

    private void append(char c) {
        word.append(c);
        inWord = true;
    }

    private void readDigitOrMerge(char c) {
        int end = pos + STDERR_TO_STDOUT.length();
        if (!inWord && source.startsWith(STDERR_TO_STDOUT, pos) && isSeparatorOrEnd(end)) {
            pos = end;
            return;
        }
        appendIf(c, true);
    }

    private void readEscape() {
        if (pos + 1 >= source.length()) {
            unsafe = true;
            return;
        }
        char escaped = source.charAt(pos + 1);
        if (escaped != '\n') append(escaped);
        pos += 2;
    }

    private void readSingleQuoted() {
        int end = source.indexOf('\'', pos + 1);
        if (end < 0) {
            unsafe = true;
            return;
        }
        word.append(source, pos + 1, end);
        inWord = true;
        pos = end + 1;
    }

    private void readDoubleQuoted() {
        inWord = true;
        pos++;
        while (pos < source.length() && source.charAt(pos) != '"') {
            char c = source.charAt(pos);
            if (c == '$' || c == '`') {
                unsafe = true;
                return;
            }
            if (c == '\\' && pos + 1 < source.length()) {
                readEscapeInDoubleQuotes();
            } else {
                word.append(c);
                pos++;
            }
        }
        if (pos >= source.length()) unsafe = true;
        pos++;
    }

    private void readEscapeInDoubleQuotes() {
        char escaped = source.charAt(pos + 1);
        if (ESCAPABLE_IN_DOUBLE_QUOTES.indexOf(escaped) >= 0) {
            word.append(escaped);
        } else if (escaped != '\n') {
            word.append('\\').append(escaped);
        }
        pos += 2;
    }

    private boolean isSeparatorOrEnd(int index) {
        return index >= source.length() || SEPARATORS.indexOf(source.charAt(index)) >= 0;
    }

    private void endWord() {
        if (!inWord) return;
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
