import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CollapsibleApiUsage, ApiUsagePanel } from './ApiUsagePanel';

const mockCapabilities = {
  asyncKafka: {
    enabled: false,
    inboundEnabled: false,
    requestTopic: '',
    resultTopic: '',
  },
};

vi.mock('../../api/capabilities', () => ({
  useCapabilities: () => mockCapabilities,
}));

describe('ApiUsagePanel', () => {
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
    mockCapabilities.asyncKafka.enabled = false;
    mockCapabilities.asyncKafka.inboundEnabled = false;
    mockCapabilities.asyncKafka.requestTopic = '';
    mockCapabilities.asyncKafka.resultTopic = '';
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

  it('exposes Trigger, Session, and Fork tabs for AGENT and masks stored API keys while copying the real key', () => {
    localStorage.setItem('apiKey', 'coreai_3dZl268sVkdrLVrBzFrMg7NXW8G7YMh1B9uGe6Htjxo');
    render(<CollapsibleApiUsage agentId="agent-123" agentType="AGENT" />);

    fireEvent.click(screen.getByRole('button', { name: /API Usage/i }));

    expect(screen.getByRole('tab', { name: /Trigger/i })).toBeTruthy();
    expect(screen.getByRole('tab', { name: /Session/i })).toBeTruthy();
    const forkTab = screen.getByRole('tab', { name: /Fork/i });
    expect(forkTab).toBeTruthy();

    fireEvent.click(forkTab);

    expect(document.body.textContent).toContain('/api/sessions/<SESSION_ID>/fork');
    expect(document.body.textContent).toContain('coreai_3dZl••••tjxo');
    expect(document.body.textContent).not.toContain('coreai_3dZl268sVkdrLVrBzFrMg7NXW8G7YMh1B9uGe6Htjxo');

    fireEvent.click(screen.getByRole('button', { name: 'Copy all' }));
    expect(writeText).toHaveBeenCalledTimes(1);
    expect(writeText.mock.calls[0][0]).toContain('coreai_3dZl268sVkdrLVrBzFrMg7NXW8G7YMh1B9uGe6Htjxo');
    expect(writeText.mock.calls[0][0]).toContain('Idempotency-Key');

    fireEvent.click(screen.getByRole('button', { name: 'Reveal API key' }));
    expect(document.body.textContent).toContain('coreai_3dZl268sVkdrLVrBzFrMg7NXW8G7YMh1B9uGe6Htjxo');
  });

  it('supports switching Fork presets including handing off to the current agent and expanding the wide modal', () => {
    render(<CollapsibleApiUsage agentId="agent-target-99" agentType="AGENT" />);

    fireEvent.click(screen.getByRole('button', { name: /API Usage/i }));
    fireEvent.click(screen.getByRole('tab', { name: /Fork/i }));

    fireEvent.click(screen.getByRole('button', { name: /^Switch/i }));
    expect(document.body.textContent).toContain('"target_agent_id": "agent-target-99"');

    fireEvent.click(screen.getByRole('button', { name: /^Stream/i }));
    expect(document.body.textContent).toContain('/api/sessions/events?agent-session-id=$FORK_ID');

    fireEvent.click(screen.getByRole('button', { name: 'Open wide API reference' }));
    const dialog = screen.getByRole('dialog', { name: 'API Usage Reference' });
    expect(dialog).toBeTruthy();
    expect(dialog.textContent).toContain('up_to_message_seq');
    expect(dialog.textContent).toContain('prompt_dispatched');

    fireEvent.click(screen.getByRole('button', { name: 'Close API reference' }));
    expect(screen.queryByRole('dialog', { name: 'API Usage Reference' })).toBeNull();
  });

  it('shows Call, Async, and optional Kafka tabs for LLM_CALL without Fork', () => {
    mockCapabilities.asyncKafka.enabled = true;
    mockCapabilities.asyncKafka.resultTopic = 'coreai.async.results';

    render(<ApiUsagePanel agentId="llm-call-1" agentName="profile-scorer" agentType="LLM_CALL" />);

    expect(screen.getByRole('tab', { name: /Call/i })).toBeTruthy();
    expect(screen.getByRole('tab', { name: /Async/i })).toBeTruthy();
    expect(screen.getByRole('tab', { name: /Kafka/i })).toBeTruthy();
    expect(screen.queryByRole('tab', { name: /Fork/i })).toBeNull();
    expect(document.body.textContent).toContain('GET /api/agents/name/profile-scorer');

    fireEvent.click(screen.getByRole('tab', { name: /Async/i }));
    expect(document.body.textContent).toContain('target_name is only supported for AGENT targets');
    expect(document.body.textContent).toContain('GET /api/agents/name/profile-scorer');
  });

  it('documents canonical name lookup and by-name parameters for AGENT', () => {
    render(<CollapsibleApiUsage agentId="agent-123" agentName="influencer-agent-marketing-studio" agentType="AGENT" />);

    fireEvent.click(screen.getByRole('button', { name: /API Usage/i }));
    expect(document.body.textContent).toContain('"target_name": "influencer-agent-marketing-studio"');
    expect(document.body.textContent).toContain('GET /api/agents/name/influencer-agent-marketing-studio');

    fireEvent.click(screen.getByRole('tab', { name: /Session/i }));
    expect(document.body.textContent).toContain('"agent_name": "influencer-agent-marketing-studio"');

    fireEvent.click(screen.getByRole('button', { name: 'Open wide API reference' }));
    const dialog = screen.getByRole('dialog', { name: 'API Usage Reference' });
    expect(dialog.textContent).toContain('name: influencer-agent-marketing-studio');
  });
});
