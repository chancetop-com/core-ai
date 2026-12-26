/** Lets tests replace OpenAI with a server on this machine. Any other address is ignored: it would receive the user's tokens. */
export function loopbackOverride(value: string | undefined): string | null {
  if (!value) return null;
  try {
    const url = new URL(value);
    return url.protocol === 'http:' && url.hostname === '127.0.0.1' ? value.replace(/\/+$/, '') : null;
  } catch {
    return null;
  }
}

/** The first HTTP proxy in a proxy rule such as `PROXY 127.0.0.1:7890; SOCKS5 127.0.0.1:7891; DIRECT`. */
export function httpProxyOf(rule: string): string | null {
  for (const entry of rule.split(';')) {
    const [kind, address] = entry.trim().split(/\s+/);
    if (kind === 'DIRECT') return null;
    if (kind === 'PROXY' && address) return address;
  }
  return null;
}
