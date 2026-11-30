import { describe, expect, it } from 'vitest';
import { sanitizeReturnTo } from './returnTo';

describe('sanitizeReturnTo', () => {
  it('keeps same-origin app paths with query and hash', () => {
    expect(sanitizeReturnTo('/chat?sessionId=abc')).toBe('/chat?sessionId=abc');
    expect(sanitizeReturnTo('/traces/t1?tab=detail#top')).toBe('/traces/t1?tab=detail#top');
    expect(sanitizeReturnTo('/')).toBe('/');
  });

  it('rejects absolute and protocol-relative URLs', () => {
    expect(sanitizeReturnTo('https://evil.example/chat')).toBeNull();
    expect(sanitizeReturnTo('//evil.example/chat')).toBeNull();
    expect(sanitizeReturnTo('/\\evil.example/chat')).toBeNull();
    expect(sanitizeReturnTo('/\tevil.example')).toBeNull();
  });

  it('rejects the login page itself', () => {
    expect(sanitizeReturnTo('/login')).toBeNull();
    expect(sanitizeReturnTo('/login?returnTo=/chat')).toBeNull();
  });

  it('rejects empty and relative values', () => {
    expect(sanitizeReturnTo(null)).toBeNull();
    expect(sanitizeReturnTo('')).toBeNull();
    expect(sanitizeReturnTo('chat')).toBeNull();
  });
});
