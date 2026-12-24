import { beforeEach, describe, expect, it, vi } from 'vitest';
import { sessionApi, SessionHttpError } from './session';
import type { SseEvent } from './session';

class StreamRequest {
  readonly HEADERS_RECEIVED = 2;
  readonly LOADING = 3;
  readonly DONE = 4;
  readyState = 1;
  responseText = '';
  status = 200;
  onreadystatechange?: () => void;
  onerror?: () => void;
  open = vi.fn();
  setRequestHeader = vi.fn();
  send = vi.fn();

  receive(state: number, data = '') {
    this.responseText += data;
    this.readyState = state;
    this.onreadystatechange?.();
  }

  abort() {
    this.responseText = '';
    this.status = 0;
    this.receive(this.DONE);
  }
}

let xhr: StreamRequest;
beforeEach(() => {
  xhr = new StreamRequest();
  vi.stubGlobal('XMLHttpRequest', vi.fn(function () { return xhr; }));
  vi.stubGlobal('localStorage', { getItem: () => null });
});

type OpenStream = (event: (event: SseEvent) => void, error: (error: unknown) => void, close: () => void) => AbortController;
const endpoints: Record<string, OpenStream> = {
  sendMessageStream: (...callbacks) => sessionApi.sendMessageStream('chat', 'hello', undefined, undefined, ...callbacks),
  connectSSE: (...callbacks) => sessionApi.connectSSE('chat', ...callbacks),
};

describe.each(['status', 'history'] as const)('session %s request', method => {
  it('sets a request deadline and gives the full history time to download', async () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout');
    const fetcher = vi.fn().mockResolvedValue(Response.json({}));
    vi.stubGlobal('fetch', fetcher);
    await sessionApi[method]('chat');
    expect(timeout).toHaveBeenCalledExactlyOnceWith(method === 'history' ? 120_000 : 30_000);
    expect(fetcher).toHaveBeenCalledWith(`/api/sessions/chat/${method}`, expect.objectContaining({
      signal: timeout.mock.results[0].value,
    }));
  });

  it('exposes the HTTP status and preserves the existing error message', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('Access denied', { status: 403, statusText: 'Forbidden' })));
    const failure = sessionApi[method]('chat');
    await expect(failure).rejects.toBeInstanceOf(SessionHttpError);
    await expect(failure).rejects.toMatchObject({ status: 403, message: '403 Forbidden: Access denied' });
  });
});

describe('sessionApi.fork', () => {
  it('posts fork request with optional Idempotency-Key header', async () => {
    const responseBody = {
      session_id: 'forked-1',
      forked_from_session_id: 'chat',
      forked_from_message_seq: 4,
      title: 'Fork of Chat',
      truncated_active_turn: false,
      prompt_dispatched: false,
    };
    const fetcher = vi.fn().mockResolvedValue(Response.json(responseBody));
    vi.stubGlobal('fetch', fetcher);

    const res = await sessionApi.fork('chat', { up_to_message_seq: 4, detach_agent: true }, 'idem-123');

    expect(res).toEqual(responseBody);
    expect(fetcher).toHaveBeenCalledWith('/api/sessions/chat/fork', expect.objectContaining({
      method: 'POST',
      headers: expect.objectContaining({
        'Content-Type': 'application/json',
        'Idempotency-Key': 'idem-123',
      }),
      body: JSON.stringify({ up_to_message_seq: 4, detach_agent: true }),
    }));
  });
});

describe.each(Object.entries(endpoints))('%s', (_, open) => {
  it('delivers the final batch once, including a split event, before closing', () => {
    const received: string[] = [];
    open(event => received.push(event.type), vi.fn(), () => received.push('close'));
    xhr.receive(xhr.LOADING, 'data: {"type":"TOOL_START"}\r\n\r\ndata: {"type":"TEXT');
    xhr.receive(xhr.LOADING);
    expect(received).toEqual(['TOOL_START']);
    xhr.receive(xhr.DONE, '_CHUNK"}\r\n\r\ndata: {"type":"TURN_COMPLETE"}\r\n\r\n');
    expect(received).toEqual(['TOOL_START', 'TEXT_CHUNK', 'TURN_COMPLETE', 'close']);
  });

  it('surfaces a server rejection delivered entirely at DONE and preserves its details', () => {
    const error = vi.fn();
    const event = vi.fn();
    open(event, error, vi.fn());
    xhr.status = 403;
    xhr.receive(xhr.DONE, 'data: {"errorCode":"DENIED","message":"Rejected"}\n\n');
    expect(error).toHaveBeenCalledExactlyOnceWith(new SessionHttpError(403, 'SSE request rejected: DENIED: Rejected'));
    expect(event).not.toHaveBeenCalled();
  });

  it('reports an HTTP failure without an SSE payload', () => {
    const error = vi.fn();
    const close = vi.fn();
    open(vi.fn(), error, close);
    xhr.status = 403;
    xhr.receive(xhr.DONE, '{"errorCode":"DENIED"}');
    expect(error).toHaveBeenCalledExactlyOnceWith(new SessionHttpError(403, 'SSE request rejected: HTTP 403'));
    expect(close).toHaveBeenCalledOnce();
  });

  it('reports a network failure as a connection error', () => {
    const error = vi.fn();
    open(vi.fn(), error, vi.fn());
    xhr.status = 0;
    xhr.receive(xhr.DONE);
    xhr.onerror?.();
    expect(error).toHaveBeenCalledExactlyOnceWith(new Error('SSE connection error'));
  });

  it('stops dispatching the current batch when an event callback aborts', () => {
    const received: string[] = [];
    const error = vi.fn();
    const controller = open(event => {
      received.push(event.type);
      controller.abort();
    }, error, () => received.push('close'));
    xhr.receive(xhr.LOADING, 'data: {"type":"TEXT_CHUNK"}\n\ndata: {"type":"TURN_COMPLETE"}\n\n');
    expect(received).toEqual(['TEXT_CHUNK', 'close']);
    expect(error).not.toHaveBeenCalled();
  });
});
