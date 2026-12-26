import { describe, expect, it } from 'vitest';
import { buildCallbackUrl, sanitizeCallback } from './callback';

describe('sanitizeCallback', () => {
  it.each([
    'http://127.0.0.1:54321/callback', // the format used by older CLI and desktop versions
    'http://127.0.0.1:54321/callback/q3Zk-9_xR7bTn0VwYcE1sLfHgJ2uMpA8dKoXiN5rQvU', // one-time path
    'http://localhost:54321/callback',
    'http://[::1]:54321/callback',
    'http://127.0.0.1/callback',
    'http://127.0.0.1:54321/callback?state=abc#done',
  ])('keeps the loopback address %s', raw => {
    expect(sanitizeCallback(raw)).toBe(raw);
  });

  it.each([
    ['empty value', ''],
    ['relative path', '/callback'],
    ['protocol-relative URL', '//127.0.0.1/callback'],
    ['unparsable URL', 'http://'],
    ['invalid port', 'http://127.0.0.1:99999/callback'],
    ['remote host', 'http://evil.example/x'],
    ['remote https host', 'https://evil.example/x'],
    ['private network host', 'http://192.168.1.10:54321/callback'],
    ['unspecified address', 'http://0.0.0.0:54321/callback'],
    ['https loopback', 'https://127.0.0.1:54321/callback'],
    ['javascript scheme', 'javascript:alert(1)'],
    ['javascript scheme with a loopback authority', 'javascript://127.0.0.1/%0aalert(1)'],
    ['data scheme', 'data:text/html,<script>alert(1)</script>'],
    ['file scheme', 'file:///etc/hosts'],
    ['custom app scheme', 'coreai://127.0.0.1/callback'],
    ['loopback IP as a subdomain', 'http://127.0.0.1.evil.example/callback'],
    ['localhost as a subdomain', 'http://localhost.evil.example/callback'],
    ['subdomain of localhost', 'http://evil.localhost/callback'],
    ['localhost with a trailing dot', 'http://localhost./callback'],
    ['loopback name as user info of a remote host', 'http://127.0.0.1:80@evil.example/callback'],
    ['user name', 'http://user@127.0.0.1:54321/callback'],
    ['user name and password', 'http://user:pass@127.0.0.1:54321/callback'],
    ['user info that repeats the host', 'http://127.0.0.1@127.0.0.1/callback'],
    ['empty user info', 'http://@127.0.0.1:54321/callback'],
    ['backslash before a remote host', 'http://127.0.0.1\\@evil.example/callback'],
    ['backslashes as slashes', 'http:\\\\127.0.0.1\\callback'],
    ['tab', 'http://127.0.0.1\t:54321/callback'],
    ['newline', 'java\nscript:alert(1)'],
    ['null character', 'http://127.0.0.1:54321/\0callback'],
    ['delete character', 'http://127.0.0.1:54321/\x7fcallback'],
    ['leading space', ' http://127.0.0.1:54321/callback'],
    ['decimal spelling of the loopback IP', 'http://2130706433/callback'],
    ['short spelling of the loopback IP', 'http://127.1/callback'],
    ['missing slashes', 'http:127.0.0.1/callback'],
  ])('rejects %s', (_name, raw) => {
    expect(sanitizeCallback(raw)).toBeNull();
  });

  it('rejects a missing value', () => {
    expect(sanitizeCallback(null)).toBeNull();
    expect(sanitizeCallback(undefined)).toBeNull();
  });
});

describe('buildCallbackUrl', () => {
  it('adds the result to a callback without a query', () => {
    expect(buildCallbackUrl('http://127.0.0.1:54321/callback', 'api_key', 'coreai_a-b_c'))
      .toBe('http://127.0.0.1:54321/callback?api_key=coreai_a-b_c');
    expect(buildCallbackUrl('http://127.0.0.1:54321/callback', 'error', 'denied'))
      .toBe('http://127.0.0.1:54321/callback?error=denied');
  });

  it('keeps an existing query and fragment', () => {
    expect(buildCallbackUrl('http://127.0.0.1:54321/callback?state=abc#done', 'api_key', 'key'))
      .toBe('http://127.0.0.1:54321/callback?state=abc&api_key=key#done');
  });

  it('replaces a result parameter already present in the callback', () => {
    expect(buildCallbackUrl('http://127.0.0.1:54321/callback?api_key=other', 'api_key', 'key'))
      .toBe('http://127.0.0.1:54321/callback?api_key=key');
  });

  it('escapes special characters in the value', () => {
    const url = new URL(buildCallbackUrl('http://127.0.0.1:54321/callback', 'api_key', 'a+b&c=d #e'));
    expect(url.searchParams.get('api_key')).toBe('a+b&c=d #e');
    expect(url.hash).toBe('');
  });
});
