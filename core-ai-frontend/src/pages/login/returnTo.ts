/**
 * Validates a `returnTo` query parameter for the login round-trip: only a same-origin
 * in-app path is accepted, so a crafted link cannot turn the login page into an open
 * redirect and `/login` itself is rejected to avoid a loop.
 */
export function sanitizeReturnTo(raw: string | null | undefined): string | null {
  if (!raw || raw[0] !== '/' || raw[1] === '/' || raw[1] === '\\') return null;
  // Control characters and backslashes are stripped or normalized by browsers, which can
  // turn an innocuous-looking path into a protocol-relative URL.
  for (const ch of raw) {
    const code = ch.charCodeAt(0);
    if (ch === '\\' || code < 0x20 || code === 0x7f) return null;
  }
  let url: URL;
  try {
    url = new URL(raw, window.location.origin);
  } catch {
    return null;
  }
  if (url.origin !== window.location.origin) return null;
  if (url.pathname === '/login' || url.pathname.startsWith('/login/')) return null;
  return `${url.pathname}${url.search}${url.hash}`;
}
