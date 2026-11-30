import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { sessionApi } from '../../api/session';
import ChatSessionsSidebar from './ChatSessionsSidebar';

vi.mock('../../api/session', () => ({
  sessionApi: {
    listChatSessions: vi.fn(),
    renameChatSession: vi.fn(),
    deleteChatSession: vi.fn(),
    batchDeleteChatSessions: vi.fn(),
  },
}));

const session = { id: 'session-1', title: 'Design review', source: 'chat', message_count: 2 };

describe('ChatSessionsSidebar', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(sessionApi.listChatSessions).mockResolvedValue({ sessions: [session], total: 1 });
  });

  it('copies the live link of any conversation from the row menu', async () => {
    const onCopyLink = vi.fn();
    render(<ChatSessionsSidebar currentSessionId={null} refreshKey={0}
      onOpen={vi.fn()} onNewChat={vi.fn()} onCopyLink={onCopyLink} />);

    fireEvent.click(await screen.findByRole('button', { name: 'More actions' }));
    fireEvent.click(screen.getByRole('button', { name: 'Copy link' }));

    expect(onCopyLink).toHaveBeenCalledWith(session);
  });

  it('opens a conversation by id without loading it inside the sidebar', async () => {
    const onOpen = vi.fn();
    render(<ChatSessionsSidebar currentSessionId={null} refreshKey={0}
      onOpen={onOpen} onNewChat={vi.fn()} />);

    fireEvent.click(await screen.findByText('Design review'));

    await waitFor(() => expect(onOpen).toHaveBeenCalledWith(session));
    expect(sessionApi.listChatSessions).toHaveBeenCalledTimes(1);
  });
});
