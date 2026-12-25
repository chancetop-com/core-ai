import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import ForkSessionModal from './ForkSessionModal';

describe('ForkSessionModal', () => {
  const writeText = vi.fn();
  const storage = new Map<string, string>();

  beforeEach(() => {
    storage.clear();
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => storage.get(key) ?? null,
      setItem: (key: string, value: string) => { storage.set(key, value); },
      removeItem: (key: string) => { storage.delete(key); },
      clear: () => { storage.clear(); },
    });
    writeText.mockReset();
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText },
      configurable: true,
    });
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it('reveals a live-synced Fork API cURL reflecting real sessionId, message seq, mode, and optional async prompt', () => {
    localStorage.setItem('apiKey', 'coreai_3dZl268sVkdrLVrBzFrMg7NXW8G7YMh1B9uGe6Htjxo');
    render(
      <ForkSessionModal
        sessionId="sess-abc-123"
        sourceTitle="Order investigation"
        currentAgentId="agent-a"
        upToMessageSeq={6}
        agents={[
          { id: 'agent-a', name: 'Agent A' },
          { id: 'agent-b', name: 'Agent B' },
        ]}
        onConfirm={vi.fn()}
        onClose={vi.fn()}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: /API cURL/i }));

    expect(document.body.textContent).toContain('/api/sessions/sess-abc-123/fork');
    expect(document.body.textContent).toContain('"up_to_message_seq": 6');
    expect(document.body.textContent).toContain('coreai_3dZl••••tjxo');

    fireEvent.click(screen.getByLabelText(/Detach to pure chat/i));
    expect(document.body.textContent).toContain('"detach_agent": true');

    fireEvent.click(screen.getByLabelText(/Switch to another agent/i));
    expect(document.body.textContent).toContain('"target_agent_id": "agent-b"');

    fireEvent.click(screen.getByLabelText(/Include async prompt/i));
    expect(document.body.textContent).toContain('"prompt":');

    fireEvent.click(screen.getByRole('button', { name: 'Copy code' }));
    expect(writeText).toHaveBeenCalledTimes(1);
    expect(writeText.mock.calls[0][0]).toContain('coreai_3dZl268sVkdrLVrBzFrMg7NXW8G7YMh1B9uGe6Htjxo');
    expect(writeText.mock.calls[0][0]).toContain('/api/sessions/sess-abc-123/fork');
  });
});
