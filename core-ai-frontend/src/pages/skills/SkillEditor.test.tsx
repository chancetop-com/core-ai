import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, type SkillDefinition } from '../../api/client';
import { useAuth } from '../../api/auth';
import { skillTelemetryApi } from '../../api/quality';
import SkillEditor from './SkillEditor';

vi.mock('../../api/auth', () => ({
  useAuth: vi.fn(),
}));

vi.mock('../../components/CodeMirrorEditor', () => ({
  default: ({ value, onChange }: { value: string; onChange: (v: string) => void }) => (
    <textarea data-testid="mock-codemirror" value={value} onChange={e => onChange(e.target.value)} />
  ),
}));

const SKILL: SkillDefinition = {
  id: 'skill-1',
  namespace: 'team',
  name: 'demo-skill',
  qualified_name: 'team/demo-skill',
  description: 'Do demo work.',
  source_type: 'UPLOAD',
  tier: 'DOMAIN',
  allowed_tools: [],
  metadata: { version: '1.0.0', author: 'team', tags: 'demo' },
  version: '1.0.0',
  user_id: 'alice',
  created_at: '2026-11-28T00:00:00Z',
  updated_at: '2026-11-28T00:00:00Z',
};

function renderEditor() {
  render(
    <MemoryRouter initialEntries={['/skills/skill-1/edit']}>
      <Routes>
        <Route path="/skills/:id/edit" element={<SkillEditor />} />
        <Route path="/skills" element={<div>skills list</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('SkillEditor runtime health tab', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.mocked(useAuth).mockReturnValue({
      user: { apiKey: 'k1', userId: 'alice', name: 'Alice', role: 'user', permissions: [] },
      login: vi.fn(),
      logout: vi.fn(),
    });
    vi.spyOn(api.skills, 'get').mockResolvedValue(SKILL);
    vi.spyOn(api.skills, 'download').mockResolvedValue({
      name: 'demo-skill',
      namespace: 'team',
      content: '---\nname: demo-skill\ndescription: Do demo work.\n---\n\n# Demo\n',
      resources: [],
    });
    vi.spyOn(skillTelemetryApi, 'getTelemetry').mockResolvedValue({
      skill_id: 'skill-1',
      qualified_name: 'team/demo-skill',
      current_digest: 'sha-current-123456',
      telemetry_available: true,
      total_invoke_count: 25,
      total_resource_read_count: 9,
      total_materialize_fail_count: 2,
      total_attributed_script_calls: 10,
      total_attributed_script_errors: 3,
      open_papercut_count: 1,
      last_invoked_at: '2026-11-28T03:00:00Z',
      versions: [
        {
          package_digest: 'sha-current-123456',
          invoke_count: 20,
          resource_read_count: 8,
          materialize_fail_count: 1,
          attributed_script_calls: 8,
          attributed_script_errors: 2,
          last_invoked_at: '2026-11-28T03:00:00Z',
        },
        {
          package_digest: 'sha-older-654321',
          invoke_count: 5,
          resource_read_count: 1,
          materialize_fail_count: 1,
          attributed_script_calls: 2,
          attributed_script_errors: 1,
          last_invoked_at: '2026-11-27T01:00:00Z',
        },
      ],
    });
    vi.spyOn(skillTelemetryApi, 'listPapercuts').mockResolvedValue({
      telemetry_available: true,
      papercuts: [
        {
          id: 'pc-1',
          skill_id: 'skill-1',
          qualified_name: 'team/demo-skill',
          package_digest: 'sha-current-123456',
          category: 'SCRIPT_ERROR',
          status: 'OPEN',
          summary: 'Script fails when workspace is empty',
          occurrence_count: 2,
          last_seen_at: '2026-11-28T03:10:00Z',
        },
      ],
    });
  });

  it('switches between Editor and Runtime Health tabs and displays metrics, versions, and papercuts', async () => {
    renderEditor();

    expect(await screen.findByTestId('mock-codemirror')).toBeTruthy();
    expect(screen.queryByTestId('skill-health-panel')).toBeNull();

    await userEvent.click(screen.getByTestId('skill-health-tab'));

    expect(await screen.findByTestId('skill-health-panel')).toBeTruthy();
    expect((await screen.findByTestId('metric-invocations')).textContent).toContain('25');
    expect((await screen.findByTestId('metric-resource-reads')).textContent).toContain('9');
    expect((await screen.findByTestId('metric-materialize-fails')).textContent).toContain('2');
    expect((await screen.findByTestId('metric-script-errors')).textContent).toContain('3 / 10');

    const versions = await screen.findByTestId('telemetry-versions');
    expect(versions.textContent).toContain('sha-current-');
    expect(versions.textContent).toContain('current');
    expect(versions.textContent).toContain('sha-older-65');
    expect((await screen.findByTestId('papercut-row-pc-1')).textContent).toContain('Script fails when workspace is empty');

    await userEvent.click(screen.getByTestId('skill-editor-tab'));
    expect(await screen.findByTestId('mock-codemirror')).toBeTruthy();
    expect((screen.getByDisplayValue('demo-skill') as HTMLInputElement).value).toBe('demo-skill');
  });

  it('loads ui-events from the frontmatter and saves edited events as a block sequence', async () => {
    vi.spyOn(api.skills, 'download').mockResolvedValue({
      name: 'demo-skill',
      namespace: 'team',
      content: '---\nname: demo-skill\ndescription: Do demo work.\nui-events:\n  - show_campaign_setup\n---\n\n# Demo\n',
      resources: [],
    });
    const updateSpy = vi.spyOn(api.skills, 'update').mockResolvedValue(SKILL);

    renderEditor();

    expect(await screen.findByText('show_campaign_setup')).toBeTruthy();
    await userEvent.type(screen.getByPlaceholderText('Add event...'), 'show_campaign_result{enter}');
    await userEvent.click(screen.getByRole('button', { name: /^save$/i }));

    await waitFor(() => expect(updateSpy).toHaveBeenCalled());
    expect(updateSpy.mock.calls[0][1].content).toContain('ui-events:\n  - show_campaign_setup\n  - show_campaign_result');
  });
});
