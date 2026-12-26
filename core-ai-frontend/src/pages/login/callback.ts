const LOOPBACK_HOSTS = new Set(['127.0.0.1', 'localhost', '[::1]']);

/**
 * Validates the `callback` query parameter of the CLI/desktop sign-in: the user's API key is
 * sent there, so only a plain `http` address on this computer is accepted. Returns the parsed
 * form of the address, which is what callers must navigate to.
 */
export function sanitizeCallback(raw: string | null | undefined): string | null {
  if (!raw) return null;
  // Browsers strip or normalize control characters and backslashes, so the address that is
  // opened could differ from the one that was checked.
  for (const ch of raw) {
    const code = ch.charCodeAt(0);
    if (ch === '\\' || code < 0x20 || code === 0x7f) return null;
  }
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  if (url.protocol !== 'http:' || !LOOPBACK_HOSTS.has(url.hostname)) return null;
  // The address must be written the way it is parsed. This rejects user info, even when empty,
  // and alternative spellings of a loopback host such as `http://2130706433`.
  if (url.username || url.password || !raw.startsWith(url.origin)) return null;
  return url.href;
}

/** Adds a result parameter to a sanitized callback, keeping its own query and fragment intact. */
export function buildCallbackUrl(callback: string, name: 'api_key' | 'error', value: string): string {
  const url = new URL(callback);
  url.searchParams.set(name, value);
  return url.href;
}
