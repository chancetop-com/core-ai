import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import KnowledgeWorkspacePage from './KnowledgeWorkspacePage';
import { knowledgeApi } from '../../api/knowledge';
import { api } from '../../api/client';

vi.mock('../../api/auth', async importOriginal => {
  const actual = await importOriginal<typeof import('../../api/auth')>();
  return {
    ...actual,
    useAuth: () => ({
      user: { apiKey: 'test-key', userId: 'alice', name: 'Alice', role: 'user', permissions: ['knowledge.view', 'knowledge.manage'] },
      login: vi.fn(),
      logout: vi.fn(),
    }),
  };
});

vi.mock('./MarkdownWysiwygEditor', () => ({
  default: ({ value, onChange, mode, onModeChange }: {
    value: string;
    onChange: (v: string) => void;
    mode: 'wysiwyg' | 'source';
    onModeChange: (m: 'wysiwyg' | 'source') => void;
  }) => (
    <div>
      <button type="button" onClick={() => onModeChange(mode === 'wysiwyg' ? 'source' : 'wysiwyg')}>
        Toggle Mode ({mode})
      </button>
      <textarea aria-label="Mock Editor" value={value} onChange={e => onChange(e.target.value)} />
    </div>
  ),
}));

const baseFixture = {
  id: 'kb-1',
  name: 'Biz Processes',
  description: 'Company workflows',
  owner_user_id: 'alice',
  visibility: 'PUBLIC' as const,
  allow_cli_access: true,
  pinned_budget: 4000,
  default_stale_days: 90,
  status: 'ACTIVE' as const,
  my_role: 'OWNER' as const,
  created_at: '2026-12-01T00:00:00Z',
  updated_at: '2026-12-08T00:00:00Z',
};

const nativeSummary = {
  id: 'doc-1',
  path: '/agents/refund-assistant.md',
  title: 'refund-assistant Handbook',
  doc_type: 'Guide',
  managed_by: 'NATIVE' as const,
  status: 'PUBLISHED' as const,
  version: 2,
  pinned: false,
  pinned_priority: 100,
  stale: true,
  stale_after: '2026-11-30',
  char_count: 120,
  read_count: 42,
  last_read_at: '2026-12-08T00:00:00Z',
  updated_by: 'alice',
  updated_at: '2026-12-08T00:00:00Z',
};

const externalSummary = {
  id: 'doc-2',
  path: '/eng/api.md',
  title: 'API Conventions',
  doc_type: 'Reference',
  managed_by: 'EXTERNAL' as const,
  status: 'PUBLISHED' as const,
  version: 1,
  source_url: 'https://github.com/org/repo/blob/main/docs/api.md',
  pinned: false,
  pinned_priority: 100,
  stale: false,
  char_count: 300,
  read_count: 5,
  updated_by: 'ci',
  updated_at: '2026-12-08T00:00:00Z',
};

const nativeFull = {
  ...nativeSummary,
  kb_id: 'kb-1',
  content: '# refund-assistant Handbook\n- agent: refund-assistant\n\nHandles domestic refunds.',
  current_version: 2,
  created_by: 'alice',
  created_at: '2026-12-01T00:00:00Z',
};

const externalFull = {
  ...externalSummary,
  kb_id: 'kb-1',
  content: '# API Conventions\nUse snake_case JSON.',
  current_version: 1,
  source_version: 1733700000,
  source_ref: 'cli-sync',
  created_by: 'ci',
  created_at: '2026-12-08T00:00:00Z',
};

describe('KnowledgeWorkspacePage', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(knowledgeApi, 'getBase').mockResolvedValue(baseFixture);
    vi.spyOn(knowledgeApi, 'listBases').mockResolvedValue({ bases: [baseFixture] });
    vi.spyOn(knowledgeApi, 'listDocuments').mockResolvedValue({ documents: [nativeSummary, externalSummary] });
    vi.spyOn(knowledgeApi, 'getDocument').mockImplementation(async (_kbId, docId) =>
      docId === 'doc-2' ? externalFull : nativeFull,
    );
    vi.spyOn(knowledgeApi, 'listRevisions').mockResolvedValue({
      revisions: [
        { version: 2, path: nativeSummary.path, title: nativeSummary.title, status: 'PUBLISHED', change_note: 'Update', changed_by: 'alice', changed_at: '2026-12-08T00:00:00Z' },
      ],
    });
    vi.spyOn(knowledgeApi, 'verifyDocument').mockResolvedValue({ ...nativeFull, stale: false, stale_after: '2027-03-09' });
    vi.spyOn(api.agents, 'list').mockResolvedValue({
      agents: [{ id: 'agent-1', name: 'refund-assistant', model: 'deepseek-flash', status: 'PUBLISHED' } as never],
      total: 1,
    });
  });

  function renderWorkspace(initialUrl = '/knowledge/kb-1?doc=doc-1') {
    return render(
      <MemoryRouter initialEntries={[initialUrl]}>
        <Routes>
          <Route path="/knowledge/:kbId" element={<KnowledgeWorkspacePage />} />
          <Route path="/knowledge" element={<div>Spaces overview</div>} />
        </Routes>
      </MemoryRouter>,
    );
  }

  it('loads document, displays live Registry agent status, and supports in-place editing', async () => {
    renderWorkspace();

    expect(await screen.findByRole('heading', { name: 'refund-assistant Handbook' })).toBeTruthy();
    expect(await screen.findByText('Live in Registry')).toBeTruthy();

    await userEvent.click(screen.getByRole('button', { name: /Edit/i }));
    expect(await screen.findByLabelText('Mock Editor')).toBeTruthy();
    expect(screen.getByText('Toggle Mode (wysiwyg)')).toBeTruthy();
  });

  it('hides Edit button for read-only EXTERNAL Git mirrors and shows source link', async () => {
    renderWorkspace('/knowledge/kb-1?doc=doc-2');

    expect(await screen.findByRole('heading', { name: 'API Conventions' })).toBeTruthy();
    expect(screen.getByText(/Synced read-only mirror/i)).toBeTruthy();
    expect(screen.getByRole('link', { name: /Edit in source/i }).getAttribute('href')).toBe(externalFull.source_url);
    expect(screen.queryByRole('button', { name: /^Edit$/i })).toBeNull();
  });

  it('opens Evaluation & Insights panel and verifies a stale document in one click', async () => {
    renderWorkspace();
    await screen.findByRole('heading', { name: 'refund-assistant Handbook' });

    await userEvent.click(screen.getByRole('button', { name: /Evaluation & Insights/i }));
    expect(await screen.findByText(/Actionable Document Diagnostics/i)).toBeTruthy();

    await userEvent.click(screen.getByRole('button', { name: 'Verify Valid' }));
    await waitFor(() => {
      expect(knowledgeApi.verifyDocument).toHaveBeenCalledWith('kb-1', 'doc-1');
    });
  });
});
