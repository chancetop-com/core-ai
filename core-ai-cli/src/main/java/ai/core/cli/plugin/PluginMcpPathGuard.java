package ai.core.cli.plugin;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Pure-validation helpers for plugin MCP path containment, placeholder expansion, and endpoint URL checks.
 *
 * @author stephen
 */
final class PluginMcpPathGuard {
    static final String PLACEHOLDER_PLUGIN_ROOT = "${PLUGIN_ROOT}";
    static final String PLACEHOLDER_PLUGIN_DATA = "${PLUGIN_DATA}";

    private static final int MAX_PORT = 65535;
    private static final int IPV4_OCTET_COUNT = 4;
    private static final int IPV4_LOOPBACK_PREFIX = 127;
    private static final int IPV6_BYTE_LENGTH = 16;
    private static final int IPV6_GROUP_COUNT = 8;

    static ValidationResult resolveCommand(Path realPluginRoot, String rawCommand) {
        if (rawCommand == null || rawCommand.isBlank()) {
            return ValidationResult.fail("'command' must be a non-blank string");
        }
        if (rawCommand.contains(PLACEHOLDER_PLUGIN_DATA)) {
            return ValidationResult.fail("'command' uses " + PLACEHOLDER_PLUGIN_DATA
                    + ", which is not supported because core-ai does not provide a plugin data directory yet");
        }
        if (rawCommand.contains(PLACEHOLDER_PLUGIN_ROOT) || rawCommand.contains("${")) {
            return ValidationResult.fail("placeholder expansion is not allowed in 'command'");
        }
        if (containsWhitespaceOrControl(rawCommand)) {
            return ValidationResult.fail("'command' must be a single executable token without whitespace");
        }
        if (rawCommand.startsWith("./")) {
            var resolved = resolveContainedRelativePath(realPluginRoot, rawCommand.substring(2), "command");
            if (!resolved.valid()) {
                return resolved;
            }
            if (realPluginRoot.toString().equals(resolved.value())) {
                return ValidationResult.fail("'command' must point to an executable inside the plugin root, not the root directory itself");
            }
            return resolved;
        }
        if (rawCommand.indexOf('/') >= 0 || rawCommand.indexOf('\\') >= 0 || rawCommand.indexOf(':') >= 0
                || ".".equals(rawCommand) || "..".equals(rawCommand)) {
            return ValidationResult.fail("'command' must be a bare executable name or a './'-relative plugin path");
        }
        return ValidationResult.ok(rawCommand);
    }

    static ValidationResult resolveCwd(Path realPluginRoot, String rawCwd) {
        if (rawCwd == null || rawCwd.isBlank()) {
            return ValidationResult.fail("'cwd' must be a non-blank string");
        }
        if (rawCwd.contains(PLACEHOLDER_PLUGIN_DATA)) {
            return ValidationResult.fail("'cwd' uses " + PLACEHOLDER_PLUGIN_DATA
                    + ", which is not supported because core-ai does not provide a plugin data directory yet");
        }
        if (PLACEHOLDER_PLUGIN_ROOT.equals(rawCwd)) {
            return ValidationResult.ok(realPluginRoot.toString());
        }
        if (rawCwd.startsWith(PLACEHOLDER_PLUGIN_ROOT + "/")) {
            String suffix = rawCwd.substring(PLACEHOLDER_PLUGIN_ROOT.length() + 1);
            if (suffix.contains(PLACEHOLDER_PLUGIN_ROOT)) {
                return ValidationResult.fail("'cwd' contains an unexpected nested " + PLACEHOLDER_PLUGIN_ROOT);
            }
            return resolveContainedRelativePath(realPluginRoot, suffix, "cwd");
        }
        if (rawCwd.startsWith("./")) {
            String suffix = rawCwd.substring(2);
            if (suffix.contains(PLACEHOLDER_PLUGIN_ROOT)) {
                return ValidationResult.fail("'cwd' mixes './' with " + PLACEHOLDER_PLUGIN_ROOT);
            }
            return resolveContainedRelativePath(realPluginRoot, suffix, "cwd");
        }
        return ValidationResult.fail("'cwd' must be a './'-relative path, '" + PLACEHOLDER_PLUGIN_ROOT
                + "', '" + PLACEHOLDER_PLUGIN_ROOT + "/...', '" + PLACEHOLDER_PLUGIN_DATA + "', or '" + PLACEHOLDER_PLUGIN_DATA + "/...'");
    }

    static ValidationResult expandValue(Path realPluginRoot, String rawValue, String fieldLabel) {
        if (rawValue.contains(PLACEHOLDER_PLUGIN_DATA)) {
            return ValidationResult.fail(fieldLabel + " uses " + PLACEHOLDER_PLUGIN_DATA
                    + ", which is not supported because core-ai does not provide a plugin data directory yet");
        }
        if (!rawValue.contains(PLACEHOLDER_PLUGIN_ROOT)) {
            return ValidationResult.ok(rawValue);
        }
        var expanded = new StringBuilder(rawValue.length() + 64);
        int pos = 0;
        while (pos < rawValue.length()) {
            int idx = rawValue.indexOf(PLACEHOLDER_PLUGIN_ROOT, pos);
            if (idx < 0) {
                expanded.append(rawValue, pos, rawValue.length());
                break;
            }
            expanded.append(rawValue, pos, idx);
            int after = idx + PLACEHOLDER_PLUGIN_ROOT.length();
            if (after == rawValue.length()) {
                expanded.append(realPluginRoot);
                break;
            }
            char next = rawValue.charAt(after);
            if (next == '/') {
                int end = findRelativeTokenEnd(rawValue, after + 1);
                String relative = rawValue.substring(after + 1, end);
                if (relative.contains(PLACEHOLDER_PLUGIN_ROOT)) {
                    return ValidationResult.fail(fieldLabel + " contains malformed nested " + PLACEHOLDER_PLUGIN_ROOT);
                }
                var resolved = resolveContainedRelativePath(realPluginRoot, relative, fieldLabel);
                if (!resolved.valid()) {
                    return resolved;
                }
                expanded.append(resolved.value());
                pos = end;
            } else if (isAllowedPlaceholderDelimiter(next)) {
                expanded.append(realPluginRoot);
                pos = after;
            } else {
                return ValidationResult.fail(fieldLabel + " has invalid character '" + next + "' immediately after " + PLACEHOLDER_PLUGIN_ROOT);
            }
        }
        return ValidationResult.ok(expanded.toString());
    }

    static ValidationResult validateHttpUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return ValidationResult.fail("'url' must be a non-blank string");
        }
        if (containsWhitespaceOrControl(rawUrl)) {
            return ValidationResult.fail("'url' must not contain whitespace or control characters");
        }
        URI uri = parseHttpUri(rawUrl);
        if (uri == null || !uri.isAbsolute()) {
            return ValidationResult.fail("'url' must be an absolute HTTP(S) URL");
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return ValidationResult.fail("'url' scheme must be 'http' or 'https', got '" + scheme + "'");
        }
        if (uri.getRawUserInfo() != null) {
            return ValidationResult.fail("'url' must not contain user information");
        }
        if (uri.getRawFragment() != null) {
            return ValidationResult.fail("'url' must not contain a fragment");
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            return ValidationResult.fail("'url' must contain a valid host");
        }
        if (uri.getPort() > MAX_PORT) {
            return ValidationResult.fail("'url' port out of range: " + uri.getPort());
        }
        if ("http".equals(scheme) && !isLoopbackHost(host)) {
            return ValidationResult.fail("'url' uses insecure 'http' for non-loopback host '" + host + "'");
        }
        return ValidationResult.ok(rawUrl);
    }

    private static ValidationResult resolveContainedRelativePath(Path realPluginRoot, String relativePath, String fieldLabel) {
        if (relativePath.indexOf('\0') >= 0 || relativePath.indexOf('\\') >= 0) {
            return ValidationResult.fail(fieldLabel + " path contains disallowed character: " + relativePath);
        }
        if (relativePath.isEmpty()) {
            return ValidationResult.ok(realPluginRoot.toString());
        }
        Path current = realPluginRoot;
        String[] segments = relativePath.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                Path parent = current.getParent();
                if (parent == null || !parent.startsWith(realPluginRoot)) {
                    return ValidationResult.fail(fieldLabel + " path escapes plugin root: " + relativePath);
                }
                current = parent;
                continue;
            }
            var stepped = stepContainedSegment(realPluginRoot, current, segment);
            if (stepped == null) {
                return ValidationResult.fail(fieldLabel + " path escapes plugin root or has unresolvable link: " + relativePath);
            }
            current = stepped;
        }
        return ValidationResult.ok(current.toString());
    }

    private static Path stepContainedSegment(Path realPluginRoot, Path current, String segment) {
        try {
            Path next = current.resolve(segment);
            if (!next.startsWith(realPluginRoot)) {
                return null;
            }
            if (!Files.exists(next, LinkOption.NOFOLLOW_LINKS)) {
                return next;
            }
            Path realNext = next.toRealPath();
            return realNext.startsWith(realPluginRoot) ? realNext : null;
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    private static int findRelativeTokenEnd(String rawValue, int start) {
        int end = start;
        while (end < rawValue.length()) {
            char c = rawValue.charAt(end);
            if (c == ';' || c == ',' || Character.isWhitespace(c)) {
                break;
            }
            if (c == ':' && rawValue.startsWith(PLACEHOLDER_PLUGIN_ROOT, end + 1)) {
                break;
            }
            end++;
        }
        return end;
    }

    private static boolean isAllowedPlaceholderDelimiter(char c) {
        return c == ':' || c == ';' || c == ',' || Character.isWhitespace(c);
    }

    private static boolean containsWhitespaceOrControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F || Character.isWhitespace(c)) {
                return true;
            }
        }
        return false;
    }

    private static URI parseHttpUri(String rawUrl) {
        try {
            return new URI(rawUrl);
        } catch (URISyntaxException ignored) {
            return parseHttpUriWithLiteralBraces(rawUrl);
        }
    }

    private static URI parseHttpUriWithLiteralBraces(String rawUrl) {
        int schemeSep = rawUrl.indexOf("://");
        if (schemeSep <= 0) {
            return null;
        }
        int pathStart = findPathOrQueryStart(rawUrl, schemeSep + 3);
        if (pathStart < 0) {
            return null;
        }
        String prefix = rawUrl.substring(0, pathStart);
        String tail = rawUrl.substring(pathStart).replace("{", "%7B").replace("}", "%7D");
        try {
            return new URI(prefix + tail);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static int findPathOrQueryStart(String rawUrl, int from) {
        for (int i = from; i < rawUrl.length(); i++) {
            char c = rawUrl.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                return i;
            }
        }
        return -1;
    }

    private static boolean isLoopbackHost(String host) {
        if ("localhost".equals(host.toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (isIpv4Loopback(host)) {
            return true;
        }
        return isIpv6Loopback(host);
    }

    private static boolean isIpv4Loopback(String host) {
        int[] octets = parseIpv4Octets(host);
        return octets != null && octets[0] == IPV4_LOOPBACK_PREFIX;
    }

    private static int[] parseIpv4Octets(String text) {
        String[] parts = text.split("\\.", -1);
        if (parts.length != IPV4_OCTET_COUNT) {
            return null;
        }
        int[] octets = new int[IPV4_OCTET_COUNT];
        for (int i = 0; i < IPV4_OCTET_COUNT; i++) {
            int parsed = parseDecimalOctet(parts[i]);
            if (parsed < 0) {
                return null;
            }
            octets[i] = parsed;
        }
        return octets;
    }

    private static int parseDecimalOctet(String part) {
        if (part.isEmpty() || part.length() > 3) {
            return -1;
        }
        int value = 0;
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            value = value * 10 + c - '0';
        }
        return value <= 255 ? value : -1;
    }

    private static boolean isIpv6Loopback(String host) {
        if (host.length() < 3 || host.charAt(0) != '[' || host.charAt(host.length() - 1) != ']') {
            return false;
        }
        byte[] bytes = parseIpv6Bytes(host.substring(1, host.length() - 1));
        if (bytes == null) {
            return false;
        }
        if (isStandardIpv6Loopback(bytes)) {
            return true;
        }
        return isIpv4MappedLoopback(bytes);
    }

    private static boolean isStandardIpv6Loopback(byte[] bytes) {
        for (int i = 0; i < IPV6_BYTE_LENGTH - 1; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return bytes[IPV6_BYTE_LENGTH - 1] == 1;
    }

    private static boolean isIpv4MappedLoopback(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF && (bytes[12] & 0xFF) == IPV4_LOOPBACK_PREFIX;
    }

    private static byte[] parseIpv6Bytes(String literal) {
        int doubleColon = literal.indexOf("::");
        if (doubleColon >= 0 && literal.indexOf("::", doubleColon + 2) >= 0) {
            return null;
        }
        String leftPart = doubleColon >= 0 ? literal.substring(0, doubleColon) : literal;
        String rightPart = doubleColon >= 0 ? literal.substring(doubleColon + 2) : "";
        int[] leftGroups = parseIpv6Side(leftPart, doubleColon < 0);
        int[] rightGroups = doubleColon >= 0 ? parseIpv6Side(rightPart, true) : new int[0];
        if (leftGroups == null || rightGroups == null) {
            return null;
        }
        int totalGroups = leftGroups.length + rightGroups.length;
        if (doubleColon < 0 && totalGroups != IPV6_GROUP_COUNT || doubleColon >= 0 && totalGroups >= IPV6_GROUP_COUNT) {
            return null;
        }
        byte[] bytes = new byte[IPV6_BYTE_LENGTH];
        writeGroups(bytes, 0, leftGroups);
        writeGroups(bytes, (IPV6_GROUP_COUNT - rightGroups.length) * 2, rightGroups);
        return bytes;
    }

    private static int[] parseIpv6Side(String side, boolean allowIpv4Tail) {
        if (side.isEmpty()) {
            return new int[0];
        }
        String[] tokens = side.split(":", -1);
        int lastIdx = tokens.length - 1;
        boolean hasIpv4Tail = allowIpv4Tail && tokens[lastIdx].indexOf('.') >= 0;
        int groupLen = hasIpv4Tail ? tokens.length + 1 : tokens.length;
        int[] groups = new int[groupLen];
        int hexCount = hasIpv4Tail ? lastIdx : tokens.length;
        for (int i = 0; i < hexCount; i++) {
            int parsed = parseHexGroup(tokens[i]);
            if (parsed < 0) {
                return null;
            }
            groups[i] = parsed;
        }
        if (hasIpv4Tail) {
            int[] octets = parseIpv4Octets(tokens[lastIdx]);
            if (octets == null) {
                return null;
            }
            groups[lastIdx] = (octets[0] << 8) | octets[1];
            groups[lastIdx + 1] = (octets[2] << 8) | octets[3];
        }
        return groups;
    }

    private static int parseHexGroup(String token) {
        if (token.isEmpty() || token.length() > 4) {
            return -1;
        }
        int value = 0;
        for (int i = 0; i < token.length(); i++) {
            int digit = Character.digit(token.charAt(i), 16);
            if (digit < 0) {
                return -1;
            }
            value = (value << 4) | digit;
        }
        return value;
    }

    private static void writeGroups(byte[] target, int byteOffset, int[] groups) {
        for (int i = 0; i < groups.length; i++) {
            target[byteOffset + i * 2] = (byte) ((groups[i] >>> 8) & 0xFF);
            target[byteOffset + i * 2 + 1] = (byte) (groups[i] & 0xFF);
        }
    }

    private PluginMcpPathGuard() {
    }

    record ValidationResult(boolean valid, String value, String error) {
        static ValidationResult ok(String value) {
            return new ValidationResult(true, value, null);
        }

        static ValidationResult fail(String error) {
            return new ValidationResult(false, null, error);
        }
    }
}
