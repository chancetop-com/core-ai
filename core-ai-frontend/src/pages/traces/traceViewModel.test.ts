import { describe, expect, it } from 'vitest';
import type { Trace } from '../../api/client';
import { sourceColors, typeColors } from './colors';
import {
  extractAssistantContent,
  extractMessages,
  extractTracePreview,
  isReplayableRequest,
  isTraceStoppable,
  isTruncatedPayload,
  resolveTraceSource,
  resolveTraceType,
} from './traceViewModel';

describe('trace span payload extraction', () => {
  it('extracts chat-style messages', () => {
    const messages = extractMessages(JSON.stringify({
      messages: [
        { role: 'system', content: 'be brief' },
        { role: 'user', content: [{ type: 'text', text: 'hello' }] },
        {
          role: 'assistant',
          content: '',
          tool_calls: [{ id: 'call-1', function: { name: 'exec_command', arguments: '{"cmd":"ls"}' } }],
        },
        { role: 'tool', tool_call_id: 'call-1', content: 'a.txt' },
      ],
    }));

    expect(messages).toEqual([
      { role: 'system', content: 'be brief' },
      { role: 'user', content: 'hello' },
      {
        role: 'assistant',
        content: '',
        tool_calls: [{ id: 'call-1', function: { name: 'exec_command', arguments: '{"cmd":"ls"}' } }],
      },
      { role: 'tool', content: 'a.txt', tool_call_id: 'call-1' },
    ]);
  });

  it('extracts responses-style instructions and typed input items', () => {
    const messages = extractMessages(JSON.stringify({
      model: 'deepseek-flash',
      instructions: 'You are Codex, a coding agent.',
      input: [
        { type: 'message', id: 'msg_1', role: 'developer', content: [{ type: 'input_text', text: 'follow the repo rules' }] },
        { type: 'message', id: 'msg_2', role: 'user', content: [{ type: 'input_text', text: 'fix the bug' }] },
        { type: 'function_call', call_id: 'call_1', name: 'exec_command', arguments: '{"cmd":"ls"}' },
        { type: 'function_call_output', call_id: 'call_1', output: 'a.txt' },
        { type: 'reasoning', id: 'rs_1', summary: [{ type: 'summary_text', text: 'thinking' }] },
      ],
    }));

    expect(messages).toEqual([
      { role: 'system', content: 'You are Codex, a coding agent.' },
      { role: 'system', content: 'follow the repo rules' },
      { role: 'user', content: 'fix the bug' },
      {
        role: 'assistant',
        content: '',
        tool_calls: [{ id: 'call_1', function: { name: 'exec_command', arguments: '{"cmd":"ls"}' } }],
      },
      { role: 'tool', content: 'a.txt', tool_call_id: 'call_1' },
    ]);
  });

  it('supports a plain string responses input', () => {
    expect(extractMessages(JSON.stringify({ model: 'gpt-5', input: 'hi' })))
      .toEqual([{ role: 'user', content: 'hi' }]);
  });

  it('extracts anthropic messages with tool blocks', () => {
    const messages = extractMessages(JSON.stringify({
      system: [{ type: 'text', text: 'be brief' }],
      messages: [
        { role: 'user', content: [{ type: 'text', text: 'read a' }] },
        {
          role: 'assistant',
          content: [
            { type: 'text', text: 'reading' },
            { type: 'tool_use', id: 'toolu_1', name: 'read_file', input: { path: 'a.txt' } },
          ],
        },
        {
          role: 'user',
          content: [
            { type: 'tool_result', tool_use_id: 'toolu_1', content: [{ type: 'text', text: 'file content' }] },
            { type: 'text', text: 'continue' },
          ],
        },
      ],
    }));

    expect(messages).toEqual([
      { role: 'system', content: 'be brief' },
      { role: 'user', content: 'read a' },
      {
        role: 'assistant',
        content: 'reading',
        tool_calls: [{ id: 'toolu_1', function: { name: 'read_file', arguments: '{"path":"a.txt"}' } }],
      },
      { role: 'tool', content: 'file content', tool_call_id: 'toolu_1' },
      { role: 'user', content: 'continue' },
    ]);
  });

  it('extracts an anthropic message output with thinking and tool_use blocks', () => {
    const output = extractAssistantContent(JSON.stringify({
      type: 'message',
      content: [
        { type: 'thinking', thinking: 'checked the repo' },
        { type: 'text', text: 'done' },
        { type: 'tool_use', id: 'toolu_1', name: 'read_file', input: { path: 'a.txt' } },
      ],
    }));

    expect(output).toEqual({
      content: 'done',
      reasoning: 'checked the repo',
      tool_calls: [{ id: 'toolu_1', function: { name: 'read_file', arguments: '{"path":"a.txt"}' } }],
    });
  });

  it('returns no messages for payloads without a conversation', () => {
    expect(extractMessages(JSON.stringify({ model: 'gpt-5', tools: [] }))).toEqual([]);
    expect(extractMessages('not json')).toEqual([]);
    expect(extractMessages(null)).toEqual([]);
  });

  it('extracts the responses output items as an assistant response', () => {
    const output = extractAssistantContent(JSON.stringify({
      id: 'resp_1',
      status: 'completed',
      output: [
        { type: 'reasoning', id: 'rs_1', summary: [{ type: 'summary_text', text: 'checked the repo' }] },
        { type: 'message', role: 'assistant', content: [{ type: 'output_text', text: 'done' }] },
        { type: 'function_call', call_id: 'call_1', name: 'exec_command', arguments: '{"cmd":"ls"}' },
      ],
    }));

    expect(output).toEqual({
      content: 'done',
      reasoning: 'checked the repo',
      tool_calls: [{ id: 'call_1', function: { name: 'exec_command', arguments: '{"cmd":"ls"}' } }],
    });
  });

  it('keeps plain streaming text as the assistant response', () => {
    expect(extractAssistantContent('hello world')).toEqual({ content: 'hello world' });
  });

  it('previews the last responses user input instead of the instructions', () => {
    const trace = {
      input: JSON.stringify({
        instructions: 'You are Codex, a coding agent.',
        input: [
          { type: 'message', role: 'user', content: [{ type: 'input_text', text: 'first question' }] },
          { type: 'message', role: 'user', content: [{ type: 'input_text', text: 'second question' }] },
        ],
      }),
    } as unknown as Parameters<typeof extractTracePreview>[0];

    expect(extractTracePreview(trace)).toBe('second question');
  });

  it('marks chat, anthropic and responses requests as replayable', () => {
    expect(isReplayableRequest(JSON.stringify({ messages: [{ role: 'user', content: 'hi' }] }))).toBe(true);
    expect(isReplayableRequest(JSON.stringify({
      system: 'be nice',
      messages: [{ role: 'user', content: [{ type: 'tool_result', tool_use_id: 't1', content: 'ok' }] }],
    }))).toBe(true);
    expect(isReplayableRequest(JSON.stringify({ instructions: 'x', input: [{ type: 'message', role: 'user' }] }))).toBe(true);
    expect(isReplayableRequest(JSON.stringify({ input: 'hello' }))).toBe(true);
    expect(isReplayableRequest(JSON.stringify({ prompt: 'hello' }))).toBe(false);
    expect(isReplayableRequest(null)).toBe(false);
  });

  it('normalizes summarized tool_calls that keep only the tool name', () => {
    const messages = extractMessages(JSON.stringify({
      truncated: true,
      messages: [
        { role: 'assistant', tool_calls: ['Jonathan_Meta_Datasets_Agent'] },
        { role: 'assistant', content: 'done', tool_calls: ['read_file', ''] },
      ],
    }));

    expect(messages).toEqual([
      {
        role: 'assistant',
        content: '',
        tool_calls: [{ id: '', function: { name: 'Jonathan_Meta_Datasets_Agent', arguments: '' } }],
      },
      {
        role: 'assistant',
        content: 'done',
        tool_calls: [{ id: '', function: { name: 'read_file', arguments: '' } }],
      },
    ]);
  });

  it('normalizes summarized assistant output tool_calls', () => {
    const output = extractAssistantContent(JSON.stringify({
      role: 'assistant',
      content: 'calling the agent',
      tool_calls: ['Jonathan_Meta_Campaign_Execution_Agent_MCP'],
    }));

    expect(output).toEqual({
      content: 'calling the agent',
      tool_calls: [{ id: '', function: { name: 'Jonathan_Meta_Campaign_Execution_Agent_MCP', arguments: '' } }],
    });
  });

  it('fills missing tool call ids and arguments from mixed shapes', () => {
    const messages = extractMessages(JSON.stringify({
      messages: [{
        role: 'assistant',
        content: '',
        tool_calls: [{ function: { name: 'grep_file' } }, { id: 'call_2', name: 'read_file', arguments: { path: 'a.txt' } }],
      }],
    }));

    expect(messages[0].tool_calls).toEqual([
      { id: '', function: { name: 'grep_file', arguments: '' } },
      { id: 'call_2', function: { name: 'read_file', arguments: '{"path":"a.txt"}' } },
    ]);
  });

  it('detects summarized trace payloads', () => {
    expect(isTruncatedPayload(JSON.stringify({ messages: [], truncated: true }))).toBe(true);
    expect(isTruncatedPayload(JSON.stringify({ summary: '...', truncated: true }))).toBe(true);
    expect(isTruncatedPayload(JSON.stringify({ messages: [] }))).toBe(false);
    expect(isTruncatedPayload('not json')).toBe(false);
    expect(isTruncatedPayload(null)).toBe(false);
  });
});

describe('isTraceStoppable', () => {
  const trace = (patch: Partial<Trace>): Trace => ({
    id: 'trace-1',
    traceId: 'trace-1',
    name: 'Issue Solver',
    type: 'agent',
    source: 'api',
    sessionId: 'run:run-1',
    userId: 'owner',
    status: 'RUNNING',
    metadata: {},
    inputTokens: 0,
    outputTokens: 0,
    totalTokens: 0,
    durationMs: 0,
    startedAt: '2026-12-21T10:09:33Z',
    completedAt: '',
    createdAt: '2026-12-21T10:09:33Z',
    ...patch,
  });

  it('is true for a running trace whose agent run is unfinished', () => {
    expect(isTraceStoppable(trace({ agentRunId: 'run-1', agentRunStatus: 'RUNNING' }))).toBe(true);
    expect(isTraceStoppable(trace({ agentRunId: 'run-1', agentRunStatus: 'PENDING' }))).toBe(true);
  });

  it('is false once the trace or its agent run finished', () => {
    expect(isTraceStoppable(trace({ agentRunId: 'run-1', agentRunStatus: 'RUNNING', status: 'CANCELLED' }))).toBe(false);
    expect(isTraceStoppable(trace({ agentRunId: 'run-1', agentRunStatus: 'CANCELLED' }))).toBe(false);
    expect(isTraceStoppable(trace({ agentRunId: 'run-1', agentRunStatus: 'TIMEOUT' }))).toBe(false);
    expect(isTraceStoppable(trace({ agentRunId: 'run-1', agentRunStatus: 'COMPLETED' }))).toBe(false);
  });

  it('is false for traces with no server-side agent run behind them', () => {
    expect(isTraceStoppable(trace({ agentRunId: undefined, agentRunStatus: undefined }))).toBe(false);
    expect(isTraceStoppable(trace({ agentRunId: 'run-1', agentRunStatus: undefined }))).toBe(false);
  });
});

describe('trace source and type resolution', () => {
  const trace = (patch: Partial<Trace>): Trace => ({
    id: 'trace-1',
    traceId: '2fd027e4ab55b0d40b1074aec08ebc09',
    name: 'gateway',
    type: 'llm_call',
    source: undefined,
    sessionId: '',
    userId: '',
    status: 'COMPLETED',
    metadata: {},
    inputTokens: 0,
    outputTokens: 0,
    totalTokens: 0,
    durationMs: 0,
    startedAt: '2026-12-23T10:18:27Z',
    completedAt: '2026-12-23T10:18:29Z',
    createdAt: '2026-12-23T10:18:29Z',
    ...patch,
  });

  it('does not label a trace without a recorded source as external', () => {
    const unknown = trace({});
    expect(resolveTraceSource(unknown)).toBe('unknown');
    expect(sourceColors(resolveTraceSource(unknown)).label).toBe('Unknown');
  });

  it('keeps recorded and metadata source values, and falls back to chat for a session trace', () => {
    expect(resolveTraceSource(trace({ source: 'api' }))).toBe('api');
    expect(resolveTraceSource(trace({ metadata: { source: 'cli' } }))).toBe('cli');
    expect(resolveTraceSource(trace({ sessionId: 'run:1' }))).toBe('chat');
    expect(resolveTraceSource(trace({ source: 'external' }))).toBe('external');
  });

  it('does not label an unclassifiable trace as external', () => {
    const unknown = trace({ type: undefined });
    expect(resolveTraceType(unknown)).toBe('unknown');
    expect(typeColors(resolveTraceType(unknown)).label).toBe('Unknown');
    expect(resolveTraceType(trace({ type: undefined, model: 'deepseek-flash' }))).toBe('llm_call');
    expect(resolveTraceType(trace({ type: 'external' }))).toBe('external');
  });
});
