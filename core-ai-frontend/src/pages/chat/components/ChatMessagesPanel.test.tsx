import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ChatMessageRow } from './ChatMessagesPanel';
import type { ChatMessage } from '../types';
import { historyToChatMessages } from '../utils';

const message: ChatMessage = {
  role: 'agent',
  segments: [
    { type: 'tools', tools: [{ type: 'result', tool: 'present_choices', callId: 'call-1' }] },
    { type: 'quick_replies', question: 'Pick one', options: [{ label: 'Yes', value: 'yes' }, { label: 'No', value: 'no' }] },
    { type: 'text', content: 'A long reply body' },
  ],
};

function renderRow(msg: ChatMessage = message, readOnly = false) {
  render(
    <ChatMessageRow
      msg={msg}
      msgIndex={0}
      messagesLength={1}
      isStreamingLast={false}
      isThinking={false}
      planTodos={null}
      sessionArtifacts={[]}
      agentMarkdownComponents={{}}
      onOpenArtifact={vi.fn()}
      terminalEnabled={false}
      onOpenSandboxTerminal={vi.fn()}
      onApproval={vi.fn()}
      showFeedback={false}
      onQuickReply={vi.fn()}
      interactiveDisabled={false}
      readOnly={readOnly}
    />,
  );
}

describe('ChatMessageRow', () => {
  it('renders a reopened reply when its compression record has no post-compression usage', () => {
    const [reply] = historyToChatMessages([{
      role: 'agent',
      content: 'Saved reply',
      compression: {
        before_count: 66,
        after_count: 29,
        context_tokens: 39912,
        after_context_tokens: null,
        max_context_tokens: 128000,
        trigger_threshold: null,
      },
    }]);

    renderRow(reply);

    expect(screen.getByText('Saved reply')).toBeTruthy();
    expect(screen.getByText('66 -> 29 messages · 39,912 / 128,000 tokens (31%)')).toBeTruthy();
  });

  it('renders quick replies below the reply body so long answers keep the choices reachable', () => {
    renderRow();

    const body = screen.getByText('A long reply body');
    const choice = screen.getByRole('button', { name: 'Yes' });

    expect(body.compareDocumentPosition(choice) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('hides approval and quick reply controls in a shared conversation', () => {
    renderRow({ ...message, approval: { tool: 'write_file', arguments: '{}', callId: 'call-2' } }, true);
    expect(screen.queryByRole('button', { name: 'Yes' })).toBeNull();
    expect(screen.queryByRole('button', { name: /Approve/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Deny/ })).toBeNull();
    expect(screen.getByText('A long reply body')).toBeTruthy();
  });
});
