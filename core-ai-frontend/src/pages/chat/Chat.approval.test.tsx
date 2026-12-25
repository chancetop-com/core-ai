import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthContext } from '../../api/auth';
import { sessionApi, SessionHttpError, type SseEvent } from '../../api/session';
import Chat from './Chat';

const SESSION_ID = 'session-approval-1';
const RESTORED_SESSION_ID = 'session-restored-1';

async function renderChat() {
  return await act(async () => render(
    <AuthContext.Provider value={{ user: { userId: 'user-1', apiKey: 'test', name: 'User' }, login: vi.fn(), logout: vi.fn() }}>
      <MemoryRouter>
        <Chat />
      </MemoryRouter>
    </AuthContext.Provider>,
  ));
}

async function submitMessage(text: string) {
  const input = screen.getByPlaceholderText(/Send a message|Waiting for tool approval/);
  await act(async () => {
    fireEvent.change(input, { target: { value: text } });
    fireEvent.keyDown(input, { key: 'Enter' });
  });
}

describe('Chat tool approval UI', () => {
  beforeEach(() => {
    const store = new Map<string, string>();
    vi.stubGlobal('sessionStorage', {
      getItem: (key: string) => store.get(key) ?? null,
      setItem: (key: string, value: string) => store.set(key, value),
      removeItem: (key: string) => store.delete(key),
    });
    vi.stubGlobal('localStorage', { getItem: () => null });
    vi.stubGlobal('fetch', async (url: string) => {
      if (url.startsWith('/api/agents?view=picker')) {
        return Response.json({ agents: [{ id: 'agent-1', name: 'Ops Agent', status: 'PUBLISHED' }] });
      }
      return Response.json({});
    });
    vi.spyOn(sessionApi, 'listChatSessions').mockResolvedValue({
      sessions: [{ id: RESTORED_SESSION_ID, title: 'Paused approval chat', agent_id: 'agent-1' }],
      total: 1,
    });
    vi.spyOn(sessionApi, 'getSession').mockResolvedValue({
      id: RESTORED_SESSION_ID,
      title: 'Paused approval chat',
      agent_id: 'agent-1',
    });
    vi.spyOn(sessionApi, 'getInfo').mockImplementation(async id => ({ id, agent_id: 'agent-1' }));
    vi.spyOn(sessionApi, 'status').mockImplementation(async id => ({ sessionId: id, status: 'idle' }));
    vi.spyOn(sessionApi, 'history').mockResolvedValue({ messages: [] });
    vi.spyOn(sessionApi, 'create').mockResolvedValue({ sessionId: SESSION_ID });
    vi.spyOn(sessionApi, 'connectSSE').mockImplementation(() => new AbortController());
    Element.prototype.scrollIntoView ??= () => {};
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('renders approval card with approval_page_url link and preserves waiting_approval when SSE closes', async () => {
    const sendStream = vi.spyOn(sessionApi, 'sendMessageStream').mockImplementation(() => new AbortController());
    const approveSpy = vi.spyOn(sessionApi, 'approve').mockResolvedValue(undefined);

    await renderChat();
    await submitMessage('Issue a refund');

    expect(sendStream).toHaveBeenCalledTimes(1);
    const onEvent = sendStream.mock.calls[0][4];
    const onClose = sendStream.mock.calls[0][6];
    const base = { sessionId: SESSION_ID, timestamp: new Date().toISOString() };

    await act(async () => {
      onEvent({
        ...base,
        type: 'TOOL_APPROVAL_REQUEST',
        call_id: 'call-99',
        tool_name: 'billing__refund_order',
        arguments: '{"order_id":"ord-1","amount":120}',
        approval_id: 'appr-99',
        approval_page_url: '/approvals/appr-99',
        args_sha256: 'hash-99',
      } as SseEvent);
      onEvent({
        ...base,
        type: 'STATUS_CHANGE',
        status: 'waiting_approval',
      } as SseEvent);
      onClose?.();
    });

    expect(screen.getByTestId('chat-status-waiting-approval')).toBeTruthy();
    const card = screen.getByTestId('chat-approval-card');
    expect(card.textContent).toContain('billing__refund_order');
    const link = screen.getByRole('link', { name: /Open Approval Page/i });
    expect(link.getAttribute('href')).toBe('/approvals/appr-99');

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /^Approve$/i }));
    });
    expect(approveSpy).toHaveBeenCalledWith(SESSION_ID, 'call-99', 'APPROVE');
  });

  it('falls back cleanly when legacy tool_approval_request omits approval_id and approval_page_url', async () => {
    const sendStream = vi.spyOn(sessionApi, 'sendMessageStream').mockImplementation(() => new AbortController());

    await renderChat();
    await submitMessage('Run legacy tool');

    const onEvent = sendStream.mock.calls[0][4];
    await act(async () => {
      onEvent({
        sessionId: SESSION_ID,
        timestamp: new Date().toISOString(),
        type: 'TOOL_APPROVAL_REQUEST',
        call_id: 'legacy-call-1',
        tool_name: 'legacy_shell',
        arguments: '{"cmd":"ls"}',
      } as SseEvent);
    });

    expect(screen.getByTestId('chat-approval-card').textContent).toContain('legacy_shell');
    expect(screen.queryByRole('link', { name: /Open Approval Page/i })).toBeNull();
    expect(screen.getByRole('button', { name: /^Approve$/i })).toBeTruthy();
    expect(screen.getByRole('button', { name: /^Deny$/i })).toBeTruthy();
  });

  it('shows pending approval banner with approval page link when hydrating a waiting session', async () => {
    vi.mocked(sessionApi.status).mockResolvedValue({
      sessionId: RESTORED_SESSION_ID,
      status: 'waiting_approval',
    });
    vi.mocked(sessionApi.getInfo).mockResolvedValue({
      id: RESTORED_SESSION_ID,
      agent_id: 'agent-1',
      pending_approval: {
        approval_id: 'appr-restored-1',
        host_type: 'SESSION',
        host_id: RESTORED_SESSION_ID,
        call_id: 'call-restored-1',
        tool_name: 'payments__capture',
        tool_source_type: 'API',
        canonical_args_json: '{"invoice":"inv-5"}',
        args_sha256: 'sha-restored-1',
        approval_page_url: '/approvals/appr-restored-1',
        created_at: '2026-12-25T10:00:00Z',
      },
    });
    vi.mocked(sessionApi.history).mockResolvedValue({
      messages: [{ role: 'user', content: 'Capture payment', seq: 1 }],
    });

    await renderChat();

    await act(async () => {
      fireEvent.click(screen.getByText('Paused approval chat'));
    });

    const banner = screen.getByTestId('session-pending-approval-banner');
    expect(banner.textContent).toContain('payments__capture');
    const link = screen.getByRole('link', { name: /Open Approval Page/i });
    expect(link.getAttribute('href')).toBe('/approvals/appr-restored-1');
    expect(screen.getByTestId('chat-status-waiting-approval')).toBeTruthy();
  });

  it('shows friendly waiting-approval notice on 409 SESSION_WAITING_APPROVAL without error bubble', async () => {
    const sendStream = vi.spyOn(sessionApi, 'sendMessageStream').mockImplementation((_sid, _msg, _vars, _att, _onEvent, onError) => {
      onError?.(new SessionHttpError(409, 'SSE request rejected: HTTP 409', 'SESSION_WAITING_APPROVAL'));
      return new AbortController();
    });

    await renderChat();
    await submitMessage('Are you still there?');

    expect(sendStream).toHaveBeenCalledTimes(1);
    expect(screen.getByText(/waiting for tool approval/i)).toBeTruthy();
    expect(screen.queryByText(/Send failed:/i)).toBeNull();
    expect(screen.getByTestId('chat-status-waiting-approval')).toBeTruthy();
  });
});
