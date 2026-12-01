import { describe, it, expect } from 'vitest';
import { clearActiveAgentBubble, ensureTrailingAgentBubble, needsReplySync, trackStrandedTurn } from './streamRecovery';
import type { ChatMessage } from './types';

const user = (content: string): ChatMessage => ({
  role: 'user',
  segments: [{ type: 'text', content }],
  timestamp: '2026-01-01T00:00:00Z',
});

const agentWith = (segments: ChatMessage['segments']): ChatMessage => ({
  role: 'agent',
  segments,
  timestamp: '2026-01-01T00:00:01Z',
});

const streamingBubble = (): ChatMessage => agentWith([
  { type: 'thinking', content: 'reasoning...' },
  { type: 'tools', tools: [{ type: 'start', tool: 'search', callId: 'c-1' }] },
]);

describe('clearActiveAgentBubble', () => {
  it('clears segments of the trailing agent bubble', () => {
    const messages = [user('hi'), streamingBubble()];

    const result = clearActiveAgentBubble(messages);

    expect(result[1].segments).toEqual([]);
    expect(result[1].role).toBe('agent');
  });

  it('keeps earlier messages untouched', () => {
    const earlier = agentWith([{ type: 'text', content: 'done earlier' }]);
    const messages = [user('q1'), earlier, user('q2'), streamingBubble()];

    const result = clearActiveAgentBubble(messages);

    expect(result[1]).toBe(earlier);
    expect(result[3].segments).toEqual([]);
  });

  it('returns input unchanged when the trailing message is a user message', () => {
    const messages = [user('hi')];

    expect(clearActiveAgentBubble(messages)).toBe(messages);
  });

  it('returns input unchanged when the trailing agent bubble is already empty', () => {
    const messages = [user('hi'), agentWith([])];

    expect(clearActiveAgentBubble(messages)).toBe(messages);
  });

  it('returns input unchanged for an empty list', () => {
    const messages: ChatMessage[] = [];

    expect(clearActiveAgentBubble(messages)).toBe(messages);
  });
});

describe('trackStrandedTurn', () => {
  const base = { strandedPolls: 0, maxStrandedPolls: 2 };

  it('keeps waiting while the stream is still attached', () => {
    expect(trackStrandedTurn({ ...base, hasLiveStream: true, reconnectsExhausted: true }))
      .toEqual({ strandedPolls: 0, recover: false });
  });

  it('keeps waiting while re-attach attempts are still available', () => {
    expect(trackStrandedTurn({ ...base, hasLiveStream: false, reconnectsExhausted: false }))
      .toEqual({ strandedPolls: 0, recover: false });
  });

  it('does not recover on the first stranded poll, so an in-flight re-attach is not cut short', () => {
    expect(trackStrandedTurn({ ...base, hasLiveStream: false, reconnectsExhausted: true }))
      .toEqual({ strandedPolls: 1, recover: false });
  });

  it('recovers once the backend keeps reporting running with no stream to hear it on', () => {
    expect(trackStrandedTurn({ ...base, strandedPolls: 1, hasLiveStream: false, reconnectsExhausted: true }))
      .toEqual({ strandedPolls: 2, recover: true });
  });

  it('resets the streak when the stream comes back', () => {
    expect(trackStrandedTurn({ ...base, strandedPolls: 1, hasLiveStream: true, reconnectsExhausted: true }))
      .toEqual({ strandedPolls: 0, recover: false });
  });
});

describe('needsReplySync', () => {
  it('checks legacy partial text and tool records as well as an unanswered user', () => {
    expect(needsReplySync([user('q')])).toBe(true);
    expect(needsReplySync([user('q'), streamingBubble()])).toBe(true);
    expect(needsReplySync([user('q'), agentWith([{ type: 'text', content: 'working' }])])).toBe(true);
  });

  it('recognizes both persisted and streamed terminal replies', () => {
    expect(needsReplySync([{ ...agentWith([]), seq: 2 }])).toBe(false);
    expect(needsReplySync([{ ...agentWith([]), completed: true }])).toBe(false);
    expect(needsReplySync([])).toBe(false);
  });
});

describe('ensureTrailingAgentBubble', () => {
  it('appends an empty agent bubble after a trailing user message', () => {
    const result = ensureTrailingAgentBubble([user('q')]);
    expect(result).toHaveLength(2);
    expect(result[1].role).toBe('agent');
    expect(result[1].segments).toEqual([]);
  });

  it('keeps the saved reply when a background turn starts without a new user message', () => {
    const previous = { ...agentWith([{ type: 'text', content: 'previous answer' }]), seq: 2 };
    const list = [user('q'), previous];
    expect(ensureTrailingAgentBubble(list)).toEqual([...list, expect.objectContaining({ role: 'agent', segments: [] })]);
  });

  it('keeps the list unchanged when it already ends with an agent bubble', () => {
    const list = [user('q'), agentWith([])];
    expect(ensureTrailingAgentBubble(list)).toBe(list);
  });
});
