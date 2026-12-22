package ai.core.server.file;

import java.security.SecureRandom;

/**
 * Short reference handed to agents in place of the 36-character record id. It is designed for
 * verbatim transcription across tool calls: an {@code f_} prefix plus Crockford base32 characters
 * without i, l, o and u, which are the usual victims of manual copying. The value is random,
 * globally unique, never derived from the record id and never reused.
 *
 * @author stephen
 */
public final class FileShortId {
    public static final String PREFIX = "f_";
    public static final int RANDOM_LENGTH = 10;
    private static final char[] ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    public static String next() {
        var value = new StringBuilder(PREFIX.length() + RANDOM_LENGTH).append(PREFIX);
        for (int i = 0; i < RANDOM_LENGTH; i++) {
            value.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        return value.toString();
    }

    public static boolean isShortId(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    private FileShortId() {
    }
}
