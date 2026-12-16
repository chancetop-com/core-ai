import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthContext } from '../../api/auth';
import { api, type WorkspaceView } from '../../api/client';
import { sessionApi, SessionHttpError, type HistoryMessage, type SseEvent } from '../../api/session';
import Chat from './Chat';

const sessionId = 'active-chat';
const otherId = 'other-chat';
const question = 'Create a post';
const partial = 'Preparing the image';
const finalAnswer = 'The post is ready to review.';
const otherAnswer = 'A different conversation.';

function workspace(runtime: string, volume = 'READY'): WorkspaceView {
  return {
    id: 'ws-1', name: 'default', is_default: true,
    volume_status: volume, runtime_status: runtime, runtime_generation: 1,
    size_gb: 32, storage_class: 'managed-csi', profile: 'workspace-default',
    mount_path: '/workspace', network_enabled: true, idle_sleep_minutes: 15,
    created_at: new Date().toISOString(), updated_at: new Date().toISOString(),
  };
}

function bindWorkspace(view: WorkspaceView) {
  vi.mocked(sessionApi.getInfo).mockImplementation(async id => ({
    id, agent_id: 'agent', workspace_id: id === sessionId ? view.id : 'ws-2',
  }));
  return vi.spyOn(api.workspaces, 'get').mockResolvedValue(view);
}

function history(content: string): { messages: HistoryMessage[] } {
  return { messages: [
    { role: 'user', content: question, seq: 1 },
    { role: 'assistant', content, seq: 2 },
  ] };
}

async function sendTurn(text = question) {
  const input = screen.getByPlaceholderText('Send a message...');
  await act(async () => {
    fireEvent.change(input, { target: { value: text } });
    fireEvent.keyDown(input, { key: 'Enter' });
  });
}

async function renderChat() {
  return await act(async () => render(
    <AuthContext.Provider value={{ user: { userId: 'user', apiKey: 'test', name: 'User' }, login: vi.fn(), logout: vi.fn() }}>
      <MemoryRouter><Chat /></MemoryRouter>
    </AuthContext.Provider>,
  ));
}

async function submitChat() {
  const send = vi.spyOn(sessionApi, 'sendMessageStream').mockImplementation(() => new AbortController());
  const attach = vi.spyOn(sessionApi, 'connectSSE').mockImplementation(() => new AbortController());
  const steer = vi.spyOn(sessionApi, 'sendMessage').mockResolvedValue(undefined);
  const status = vi.spyOn(sessionApi, 'status').mockImplementation(async id => ({ sessionId: id, status: 'idle' }));
  const getHistory = vi.spyOn(sessionApi, 'history').mockImplementation(async id =>
    history(id === otherId ? otherAnswer : finalAnswer));
  vi.spyOn(sessionApi, 'create').mockResolvedValue({ sessionId });

  const view = await renderChat();
  await sendTurn();
  expect(send).toHaveBeenCalledTimes(1);
  const emit = send.mock.calls[0][4];
  const base = { sessionId, timestamp: new Date().toISOString() };
  const event = async (evt: SseEvent) => { await act(async () => emit(evt)); };
  return { view, send, attach, steer, status, getHistory, event, base };
}

async function openChat() {
  const chat = await submitChat();
  const { event, base } = chat;
  await event({ ...base, type: 'TEXT_CHUNK', content: partial, is_final_chunk: false });
  await event({ ...base, type: 'TOOL_START', tool_name: 'prepare_image', call_id: 'call-1' });
  expect(screen.getByText(partial)).toBeTruthy();
  return chat;
}

async function advance(ms: number) {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

describe('active chat recovery', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    const values = new Map<string, string>();
    vi.stubGlobal('sessionStorage', {
      getItem: (key: string) => values.get(key) ?? null,
      setItem: (key: string, value: string) => values.set(key, value),
      removeItem: (key: string) => values.delete(key),
    });
    vi.stubGlobal('localStorage', { getItem: () => null });
    vi.stubGlobal('fetch', async (url: string) => {
      if (url.startsWith('/api/agents?view=picker')) {
        return Response.json({ agents: [{ id: 'agent', name: 'Agent', status: 'PUBLISHED' }] });
      }
      return Response.json({});
    });
    const otherSession = { id: otherId, title: 'Other conversation', agent_id: 'agent' };
    vi.spyOn(sessionApi, 'listChatSessions').mockResolvedValue({ sessions: [otherSession], total: 1 });
    vi.spyOn(sessionApi, 'getSession').mockResolvedValue(otherSession);
    vi.spyOn(sessionApi, 'getInfo').mockImplementation(async id => ({ id, agent_id: 'agent' }));
    Element.prototype.scrollIntoView ??= () => {};
  });

  it('refreshes a waking workspace through a transient failure and stops once ready', async () => {
    const get = bindWorkspace(workspace('PROVISIONING'));
    const { status, send, attach } = await submitChat();
    status.mockResolvedValue({ sessionId, status: 'running' });
    expect(screen.getByText('waking')).toBeTruthy();
    get.mockRejectedValueOnce(new TypeError('Offline')).mockResolvedValue(workspace('READY'));
    await advance(5_000);
    expect(screen.getByText('waking')).toBeTruthy();
    await advance(10_000);
    expect(screen.getByText('runtime ready')).toBeTruthy();
    await advance(60_000);
    expect(get).toHaveBeenCalledTimes(3);
    expect(sessionApi.getInfo).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledTimes(1);
    expect(attach).not.toHaveBeenCalled();
  });

  it('polls a preparing volume in a hydrated idle chat and stops on error', async () => {
    const get = bindWorkspace(workspace('NONE', 'PROVISIONING'));
    await submitChat();
    get.mockClear().mockResolvedValue({ ...workspace('NONE', 'PROVISIONING'), id: 'ws-2' });
    await act(async () => { fireEvent.click(screen.getByText('Other conversation')); });
    expect(screen.getByText('preparing volume')).toBeTruthy();
    get.mockResolvedValue({ ...workspace('NONE', 'ERROR'), id: 'ws-2' });
    await advance(60_000);
    expect(screen.getByText('volume error')).toBeTruthy();
    expect(get.mock.calls).toEqual([['ws-2'], ['ws-2']]);
    expect(sessionApi.getInfo).toHaveBeenCalledTimes(2);
  });

  it('detects a delayed wake on an existing sleeping chat when the next turn starts', async () => {
    const get = bindWorkspace(workspace('SLEEPING'));
    const { event, base, send } = await submitChat();
    await event({ ...base, type: 'TURN_COMPLETE', output: finalAnswer });
    expect(screen.getByText('sleeping')).toBeTruthy();
    get.mockClear();
    await advance(30_000);
    expect(get).not.toHaveBeenCalled();
    await sendTurn('Check files');
    get.mockResolvedValue(workspace('PROVISIONING'));
    await advance(5_000);
    expect(screen.getByText('waking')).toBeTruthy();
    get.mockResolvedValue(workspace('ERROR'));
    await advance(60_000);
    expect(screen.getByText('wake error')).toBeTruthy();
    expect(send).toHaveBeenCalledTimes(2);
  });

  it('checks a sleeping workspace once more when a short turn finishes before the next poll', async () => {
    const get = bindWorkspace(workspace('NONE'));
    const { event, base } = await submitChat();
    expect(screen.getByText('sleeping')).toBeTruthy();
    get.mockResolvedValue(workspace('READY'));
    await event({ ...base, type: 'TURN_COMPLETE', output: finalAnswer });
    expect(screen.getByText('runtime ready')).toBeTruthy();
    await advance(60_000);
    expect(get).toHaveBeenCalledTimes(2);
  });

  it('does not show the previous session snapshot while reloading a shared workspace', async () => {
    const get = bindWorkspace(workspace('PROVISIONING'));
    vi.mocked(sessionApi.getInfo).mockImplementation(async id => ({ id, agent_id: 'agent', workspace_id: 'ws-1' }));
    await submitChat();
    expect(screen.getByText('waking')).toBeTruthy();
    let resolveReload!: (view: WorkspaceView) => void;
    get.mockImplementationOnce(() => new Promise(resolve => { resolveReload = resolve; }));
    await act(async () => { fireEvent.click(screen.getByText('Other conversation')); });
    expect(screen.getByText(otherAnswer)).toBeTruthy();
    expect(screen.queryByText('waking')).toBeNull();
    await act(async () => { resolveReload(workspace('READY')); });
    expect(screen.getByText('runtime ready')).toBeTruthy();
    expect(get).toHaveBeenCalledTimes(2);
  });

  it.each(['focus', 'visibilitychange'])('refreshes the idle workspace on %s without polling in the background', async signal => {
    const get = bindWorkspace(workspace('PROVISIONING'));
    const { event, base, send } = await submitChat();
    await event({ ...base, type: 'TURN_COMPLETE', output: finalAnswer });
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden');
    get.mockClear().mockResolvedValue(workspace('READY'));
    await act(async () => { document.dispatchEvent(new Event('visibilitychange')); });
    await advance(30_000);
    expect(get).not.toHaveBeenCalled();
    visibility.mockReturnValue('visible');
    await act(async () => {
      if (signal === 'focus') fireEvent.focus(window);
      else document.dispatchEvent(new Event('visibilitychange'));
    });
    expect(screen.getByText('runtime ready')).toBeTruthy();
    expect(get).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('ignores an outstanding workspace poll after switching sessions and never overlaps reads', async () => {
    const get = bindWorkspace(workspace('PROVISIONING'));
    await submitChat();
    let resolveOld!: (view: WorkspaceView) => void;
    get.mockImplementationOnce(() => new Promise(resolve => { resolveOld = resolve; }));
    await advance(5_000);
    await act(async () => { fireEvent.focus(window); });
    expect(get).toHaveBeenCalledTimes(2);
    get.mockResolvedValue({ ...workspace('READY'), id: 'ws-2', name: 'second' });
    await act(async () => { fireEvent.click(screen.getByText('Other conversation')); });
    await act(async () => { resolveOld(workspace('PROVISIONING')); });
    await advance(60_000);
    expect(screen.getByRole('link', { name: 'Workspace second' }).getAttribute('href')).toBe('/settings/workspaces/ws-2');
    expect(screen.getByText('runtime ready')).toBeTruthy();
    expect(get.mock.calls).toEqual([['ws-1'], ['ws-1'], ['ws-2']]);
  });

  it('recovers the persisted reply after a prolonged outage without submitting the message again', async () => {
    const { status, send, attach, getHistory, steer } = await openChat();
    status.mockRejectedValue(new TypeError('Network unavailable'));
    await act(async () => {
      send.mock.calls[0][6]?.();
      for (let index = 0; index < 3; index++) attach.mock.calls[index]?.[3]?.();
    });
    await advance(180_000);
    expect(status).toHaveBeenCalledWith(sessionId);
    expect(screen.queryByText(finalAnswer)).toBeNull();

    status.mockResolvedValue({ sessionId, status: 'idle' });
    await act(async () => { window.dispatchEvent(new Event('online')); });
    await advance(20_000);
    expect(getHistory).toHaveBeenCalledWith(sessionId);
    expect(screen.getByText(finalAnswer)).toBeTruthy();
    expect(send).toHaveBeenCalledTimes(1);
    expect(steer).not.toHaveBeenCalled();
  });

  it('recovers an accepted send after the gateway returns 504 before streaming any events', async () => {
    const { send, steer, getHistory } = await submitChat();
    const [, , , , , onError, onClose] = send.mock.calls[0];
    await act(async () => {
      onError?.(new SessionHttpError(504, 'SSE request rejected: HTTP 504'));
      onClose?.();
    });
    await advance(30_000);
    expect(getHistory).toHaveBeenCalledWith(sessionId);
    expect(screen.getByText(finalAnswer)).toBeTruthy();
    expect(send).toHaveBeenCalledTimes(1);
    expect(steer).not.toHaveBeenCalled();
  });

  it('keeps the new stream attached when focus returns during a running turn with older saved history', async () => {
    const { send, attach, status, getHistory, base } = await openChat();
    status.mockResolvedValue({ sessionId, status: 'running' });
    getHistory.mockResolvedValue(history('Earlier saved reply'));
    await act(async () => {
      send.mock.calls[0][6]?.();
      for (let index = 0; index < 3; index++) attach.mock.calls[index]?.[3]?.();
    });
    await advance(10_000);
    const previousConnections = attach.mock.calls.length;
    await act(async () => { fireEvent.focus(window); });
    expect(attach.mock.calls.length).toBeGreaterThan(previousConnections);
    const controller = attach.mock.results.at(-1)!.value;
    expect(controller.signal.aborted).toBe(false);
    expect(screen.queryByText('Earlier saved reply')).toBeNull();
    const emit = attach.mock.calls.at(-1)![1];
    await act(async () => {
      emit({ ...base, type: 'TOOL_RESULT', tool_name: 'prepare_image', call_id: 'call-1', status: 'success' });
      emit({ ...base, type: 'TURN_COMPLETE', output: finalAnswer });
    });
    expect(screen.getByText(finalAnswer)).toBeTruthy();
    expect(screen.queryByText('Earlier saved reply')).toBeNull();
    expect(send).toHaveBeenCalledTimes(1);
  });

  it.each(['focus', 'visibilitychange'])('reconciles the active conversation on %s after a silent stream', async signal => {
    const { send, steer, getHistory } = await openChat();
    await act(async () => {
      if (signal === 'focus') fireEvent.focus(window);
      else {
        vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
        document.dispatchEvent(new Event('visibilitychange'));
      }
    });
    expect(getHistory).toHaveBeenCalledWith(sessionId);
    expect(screen.getByText(finalAnswer)).toBeTruthy();
    expect(send).toHaveBeenCalledTimes(1);
    expect(steer).not.toHaveBeenCalled();
  });

  it('shows the terminal output when partial text and a tool arrived but the final text chunk was lost', async () => {
    const { event, base, send } = await openChat();
    await event({ ...base, type: 'TURN_COMPLETE', output: finalAnswer });
    expect(screen.getByText(finalAnswer, { exact: false })).toBeTruthy();
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('recovers the actual failed tool after a missing tool result and a transient history outage', async () => {
    const { event, base, getHistory } = await openChat();
    const saved = history(finalAnswer);
    saved.messages[1].tools = [{ name: 'prepare_image', call_id: 'call-1', status: 'failure', result: 'Image edit failed' }];
    getHistory.mockRejectedValueOnce(new TypeError('History unavailable')).mockResolvedValue(saved);
    await event({ ...base, type: 'TURN_COMPLETE', output: finalAnswer });
    await advance(120_000);
    const tools = screen.getByRole('button', { name: /Tools \(1\)/ });
    expect(screen.getByText('failure')).toBeTruthy();
    expect(tools.querySelector('.animate-spin')).toBeNull();
  });

  it('retries a failed history read after the turn has finished', async () => {
    const { getHistory, send } = await openChat();
    getHistory.mockRejectedValueOnce(new TypeError('History temporarily unavailable'));
    await advance(120_000);
    expect(getHistory.mock.calls.length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText(finalAnswer)).toBeTruthy();
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('reconciles a cached partial reply on /chat when the server finished while the page was closed', async () => {
    const { view, send } = await openChat();
    view.unmount();
    await renderChat();
    expect(screen.getByText(finalAnswer)).toBeTruthy();
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('keeps a delayed history response from replacing a different open session', async () => {
    const { getHistory, send } = await openChat();
    let release!: (response: ReturnType<typeof history>) => void;
    const delayed = new Promise<ReturnType<typeof history>>(resolve => { release = resolve; });
    getHistory.mockImplementation(async id => id === sessionId ? delayed : history(otherAnswer));
    await advance(25_000);
    expect(getHistory).toHaveBeenCalledWith(sessionId);
    await act(async () => { fireEvent.click(screen.getByText('Other conversation')); });
    expect(screen.getByText(otherAnswer)).toBeTruthy();
    await act(async () => { release(history(finalAnswer)); });
    expect(screen.getByText(otherAnswer)).toBeTruthy();
    expect(screen.queryByText(finalAnswer)).toBeNull();
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('continues checking history until it includes the reply to the latest user message', async () => {
    const { getHistory, send, base, event } = await openChat();
    await event({ ...base, type: 'TURN_COMPLETE', output: finalAnswer });
    const followUp = 'Revise the image';
    await sendTurn(followUp);
    const emitNext = send.mock.calls[1][4];
    await act(async () => { emitNext({ ...base, type: 'TEXT_CHUNK', content: 'Revising', is_final_chunk: false }); });
    const stale = history(finalAnswer);
    getHistory.mockResolvedValue(stale);
    await advance(25_000);
    expect(screen.getByText('Revising')).toBeTruthy();
    const userOnly = [...stale.messages, { role: 'user', content: followUp, seq: 3 }];
    getHistory.mockResolvedValue({ messages: userOnly });
    await advance(25_000);
    expect(screen.getByText('Revising')).toBeTruthy();
    getHistory.mockResolvedValue({ messages: [...userOnly, { role: 'assistant', content: 'Revised image', seq: 4 }] });
    await advance(60_000);
    expect(screen.getByText('Revised image')).toBeTruthy();
    expect(send).toHaveBeenCalledTimes(2);
  });

  it('ignores a late history request from an earlier turn of the same session', async () => {
    const { getHistory, send, base, event } = await openChat();
    let resolveOld!: (reply: ReturnType<typeof history>) => void;
    getHistory.mockImplementationOnce(() => new Promise(resolve => { resolveOld = resolve; }));
    await advance(25_000);
    expect(getHistory).toHaveBeenCalledWith(sessionId);
    await event({ ...base, type: 'TURN_COMPLETE', output: finalAnswer });
    await sendTurn('Revise the post');
    const emitNext = send.mock.calls[1][4];
    await act(async () => { emitNext({ ...base, type: 'TEXT_CHUNK', content: 'Revising the post', is_final_chunk: false }); });
    await act(async () => { resolveOld(history('Stale first-turn history')); });
    expect(screen.getByText('Revising the post')).toBeTruthy();
    expect(screen.queryByText('Stale first-turn history')).toBeNull();
  });
});
