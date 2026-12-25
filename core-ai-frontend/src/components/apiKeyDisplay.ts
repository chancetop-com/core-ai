export function readStoredApiKey(): string | null {
  try {
    const key = typeof localStorage?.getItem === 'function' ? localStorage.getItem('apiKey') : null;
    return key && key.trim() ? key.trim() : null;
  } catch {
    return null;
  }
}

export function maskApiKey(key: string): string {
  const trimmed = key.trim();
  if (!trimmed || trimmed.startsWith('<') || trimmed.length <= 12) return trimmed;
  const prefixLen = Math.min(11, Math.floor(trimmed.length / 3));
  const suffixLen = 4;
  return `${trimmed.slice(0, prefixLen)}••••${trimmed.slice(-suffixLen)}`;
}
