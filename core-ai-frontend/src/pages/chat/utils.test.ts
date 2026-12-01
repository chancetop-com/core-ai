import { describe, expect, it } from 'vitest';
import type { HistoryMessage } from '../../api/session';
import { compressionUsageText, historyToChatMessages, restoreCachedChatMessages } from './utils';

describe('historyToChatMessages', () => {
  it('restores a persisted sandbox segment when reopening a completed session', () => {
    const message: HistoryMessage = {
      role: 'agent',
      content: 'done',
      sandbox: {
        sandbox_id: 'sandbox-1',
        sandbox_type: 'ready',
        message: 'Sandbox is ready',
        duration_ms: 1108,
        hostname: 'sandbox-host',
        ip: '10.0.65.162',
        image: 'sandbox-runtime:latest',
      },
    };

    expect(historyToChatMessages([message])[0].segments).toEqual([
      {
        type: 'sandbox',
        historical: true,
        sandboxId: 'sandbox-1',
        sandboxType: 'ready',
        message: 'Sandbox is ready',
        durationMs: 1108,
        hostname: 'sandbox-host',
        ip: '10.0.65.162',
        image: 'sandbox-runtime:latest',
      },
      { type: 'text', content: 'done' },
    ]);
  });

  it('keeps legacy history messages without sandbox data unchanged', () => {
    const message: HistoryMessage = { role: 'agent', content: 'done' };

    expect(historyToChatMessages([message])[0].segments).toEqual([
      { type: 'text', content: 'done' },
    ]);
  });

  it('restores a persisted compression above the reply it shortened the context for', () => {
    const message: HistoryMessage = {
      role: 'agent',
      content: 'done',
      compression: {
        before_count: 16,
        after_count: 14,
        context_tokens: 6979,
        max_context_tokens: 8192,
        trigger_threshold: 0.8,
      },
    };

    expect(historyToChatMessages([message])[0].segments).toEqual([
      {
        type: 'compression',
        before: 16,
        after: 14,
        contextTokens: 6979,
        maxContextTokens: 8192,
        triggerThreshold: 0.8,
      },
      { type: 'text', content: 'done' },
    ]);
  });

  it('restores quick_replies buttons and generic cards from persisted events', () => {
    const card = { schema_version: 1, blocks: [{ type: 'table', columns: [{ key: 'name', label: 'Item' }], rows: [{ name: 'Pad Thai' }] }] };
    const message: HistoryMessage = {
      role: 'agent',
      content: 'done',
      events: [
        { name: 'quick_replies', data: JSON.stringify({ question: 'Continue?', options: [{ label: 'Yes' }, { label: 'No', value: 'no thanks' }] }) },
        { name: 'menu_table', data: '{}', card: JSON.stringify(card) },
        { name: 'unknown_event', data: '{"x":1}' },
      ],
    };

    expect(historyToChatMessages([message])[0].segments).toEqual([
      { type: 'quick_replies', question: 'Continue?', options: [{ label: 'Yes', value: 'Yes' }, { label: 'No', value: 'no thanks' }] },
      { type: 'card', name: 'menu_table', card },
      { type: 'text', content: 'done' },
    ]);
  });

  it('merges consecutive identical quick_replies groups', () => {
    const quick = { name: 'quick_replies', data: JSON.stringify({ options: [{ label: 'A' }, { label: 'B' }] }) };
    const message: HistoryMessage = { role: 'agent', content: '', events: [quick, { ...quick }] };

    const segments = historyToChatMessages([message])[0].segments;
    expect(segments.filter(s => s.type === 'quick_replies')).toHaveLength(1);
  });
});

describe('restoreCachedChatMessages', () => {
  it('marks cached live sandbox segments as historical after a page reload', () => {
    const cached = JSON.stringify([{
      role: 'agent',
      segments: [{
        type: 'sandbox',
        sandboxType: 'ready',
        sandboxId: 'sandbox-1',
        message: 'Sandbox is ready',
      }],
    }]);

    expect(restoreCachedChatMessages(cached)[0].segments[0]).toEqual({
      type: 'sandbox',
      historical: true,
      sandboxType: 'ready',
      sandboxId: 'sandbox-1',
      message: 'Sandbox is ready',
    });
  });

  it('returns an empty list for invalid cached data', () => {
    expect(restoreCachedChatMessages('{')).toEqual([]);
    expect(restoreCachedChatMessages(null)).toEqual([]);
  });
});

describe('compressionUsageText', () => {
  it('reports the context occupancy before and after compression', () => {
    expect(compressionUsageText({
      before: 66,
      after: 29,
      contextTokens: 39912,
      afterContextTokens: 12000,
      maxContextTokens: 128000,
      triggerThreshold: 0.8,
    })).toBe(' · 39,912 -> 12,000 tokens · 31% -> 9% of 128,000 · threshold 80%');
  });

  it('falls back to the single occupancy when the record predates after_context_tokens', () => {
    expect(compressionUsageText({ before: 66, after: 29, contextTokens: 39912, maxContextTokens: 128000, triggerThreshold: 0.8 }))
      .toBe(' · 39,912 / 128,000 tokens (31%) · threshold 80%');
  });

  it('reports only the threshold when the initial token count or capacity is null', () => {
    const usage = { before: 66, after: 29, afterContextTokens: 10, triggerThreshold: 0.8 };
    expect(compressionUsageText({ ...usage, contextTokens: null, maxContextTokens: 128000 })).toBe(' · threshold 80%');
    expect(compressionUsageText({ ...usage, contextTokens: 0, maxContextTokens: null })).toBe(' · threshold 80%');
  });

  it('keeps measured zeros in both token counts and the threshold', () => {
    expect(compressionUsageText({
      before: 66, after: 29, contextTokens: 0, afterContextTokens: 0, maxContextTokens: 128000, triggerThreshold: 0,
    })).toBe(' · 0 -> 0 tokens · 0% -> 0% of 128,000 · threshold 0%');
  });

  it('omits usage the server did not send', () => {
    expect(compressionUsageText({ before: 66, after: 29 })).toBe('');
    expect(compressionUsageText({ before: 66, after: 29, contextTokens: 39912 })).toBe('');
    expect(compressionUsageText({ before: 66, after: 29, maxContextTokens: 128000 })).toBe('');
  });
});
