import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { MemoryRouter } from 'react-router-dom';
import { AuthContext } from '../../api/auth';
import { api, type GatewayModel, type SystemSettings as SystemSettingsData } from '../../api/client';
import SystemSettings from './SystemSettings';

function renderSettings() {
  return render(
    <AuthContext.Provider value={{ user: { apiKey: 'test', userId: 'admin', name: 'Admin', role: 'admin', permissions: ['*'] }, login: vi.fn(), logout: vi.fn() }}>
      <MemoryRouter><SystemSettings /></MemoryRouter>
    </AuthContext.Provider>,
  );
}

function mockLoad(settings: SystemSettingsData, models: GatewayModel[] = []) {
  vi.spyOn(api.sandboxSnapshotSettings, 'get').mockResolvedValue({ retention_days: 14 });
  vi.spyOn(api.systemSettings, 'get').mockResolvedValue(settings);
  vi.spyOn(api.gateway, 'listModels').mockResolvedValue({ models });
}

async function openTab(name: string) {
  await userEvent.click(await screen.findByRole('button', { name }));
}

describe('SystemSettings sub-tabs', () => {
  it('switches between configuration sections', async () => {
    mockLoad({});

    renderSettings();

    expect(await screen.findByText('Memory Extraction')).toBeTruthy();
    expect(screen.getByText('Default LLM Model')).toBeTruthy();
    expect(screen.queryByText('Object Storage')).toBeNull();

    await userEvent.click(screen.getByRole('button', { name: 'Storage' }));
    expect(screen.getByText('Object Storage')).toBeTruthy();
    expect(screen.queryByText('Memory Extraction')).toBeNull();

    await userEvent.click(screen.getByRole('button', { name: 'Sandbox' }));
    expect(screen.getByText('Sandbox Resume')).toBeTruthy();

    await userEvent.click(screen.getByRole('button', { name: 'Skills' }));
    expect(screen.getByText('Skill Repo Sync')).toBeTruthy();
    expect(screen.queryByText('Sandbox Resume')).toBeNull();

    await userEvent.click(screen.getByRole('button', { name: 'Integrations' }));
    expect(screen.getByText('Azure Speech')).toBeTruthy();
    expect(screen.getByText('GitHub App')).toBeTruthy();
    expect(screen.queryByText('Object Storage')).toBeNull();

    await userEvent.click(screen.getByRole('button', { name: 'Desktop' }));
    expect(screen.getByText('Desktop direct conversations')).toBeTruthy();
  });
});

describe('SystemSettings model selection', () => {
  const models: GatewayModel[] = [
    { id: 'm1', modelId: 'deepseek-flash', providerId: 'p1', providerName: 'honmaas', upstreamModel: 'flash-1', displayName: 'Honmaas Flash', supportsVision: false },
    { id: 'm2', modelId: 'deepseek-flash', providerId: 'p2', providerName: 'ark-volces', upstreamModel: 'flash-2', supportsVision: true },
    { id: 'm3', modelId: 'deepseek-flash', providerId: 'p3', providerName: 'deepseek', upstreamModel: 'flash-3', endpointTypes: ['responses'] },
  ];

  it('offers each model ID once, counts distinct providers and saves the ID', async () => {
    mockLoad({}, [
      ...models,
      { ...models[1], id: 'm4', providerName: 'Ark', upstreamModel: 'another-alias' },
      { ...models[1], id: 'm5', providerId: 'p4', enabled: false },
      { ...models[1], id: 'm6', modelId: 'alpha', displayName: 'Alpha Chat' },
    ]);
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({ llm_model: 'deepseek-flash' });

    renderSettings();
    const textModel = await screen.findByLabelText('Text model');
    await userEvent.click(textModel);
    const options = screen.getAllByRole('button', { name: /^(deepseek|honmaas|alpha)/i });
    expect(options.map(option => option.textContent)).toEqual(['deepseek-flash (3 configured providers)', 'Alpha Chat (alpha)']);
    await userEvent.click(options[0]);
    expect(textModel.textContent).toBe('deepseek-flash (3 configured providers)');
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({ llm_model: 'deepseek-flash' }));
  });

  it('groups only the providers eligible for each extraction and media field', async () => {
    mockLoad({ has_azure_speech_key: true, azure_speech_region: 'eastus' }, [
      ...models,
      { ...models[1], id: 'm4', providerId: 'p4', endpointTypes: ['audio.speech'] },
    ]);

    renderSettings();
    await userEvent.click(await screen.findByLabelText(/^Extraction model/));
    expect(screen.getByRole('button', { name: 'deepseek-flash (3 configured providers)' })).toBeTruthy();
    await openTab('Media & Tools');
    await userEvent.click(screen.getByLabelText('Caption image model'));
    expect(screen.getByRole('button', { name: 'deepseek-flash (2 configured providers)' })).toBeTruthy();
    await userEvent.click(screen.getByLabelText(/^Text to speech model/));
    expect(screen.getByRole('button', { name: 'deepseek-flash' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Azure Speech' })).toBeTruthy();
  });

  it('keeps a disabled stored ID and saves the default selection as null', async () => {
    mockLoad({ memory_extraction_model: 'legacy', default_llm_model: 'fallback' }, [
      { ...models[0], modelId: 'legacy', enabled: false },
    ]);
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({});

    renderSettings();
    expect((await screen.findByLabelText(/^Extraction model/)).textContent).toBe('legacy (disabled)');
    expect(screen.getByLabelText('Text model').textContent).toBe('Default (fallback)');
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({ memory_extraction_model: 'legacy', llm_model: null }));
  });
});

describe('SystemSettings desktop direct conversations', () => {
  it('saves an all-agents policy', async () => {
    mockLoad({ desktop_direct_conversation_mode: 'inherit' });
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({
      desktop_direct_conversation_mode: 'all',
      desktop_direct_conversation_agents: [],
    });

    renderSettings();
    await openTab('Desktop');
    await userEvent.click(await screen.findByRole('radio', { name: /all visible agents/i }));
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({
      desktop_direct_conversation_mode: 'all',
      desktop_direct_conversation_agents: null,
    }));
  });

  it('sends the selected agent ids', async () => {
    mockLoad({ desktop_direct_conversation_mode: 'selected', desktop_direct_conversation_agents: ['agent-1'] });
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({});

    renderSettings();
    await openTab('Desktop');
    const ids = await screen.findByRole<HTMLTextAreaElement>('textbox', { name: /agent ids/i });
    await userEvent.clear(ids);
    await userEvent.type(ids, 'agent-1{enter}agent-2');
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({
      desktop_direct_conversation_mode: 'selected',
      desktop_direct_conversation_agents: ['agent-1', 'agent-2'],
    }));
  });
});

describe('SystemSettings sandbox resume control', () => {
  it('shows the requested and server-authoritative runtime states', async () => {
    mockLoad({
      sandbox_snapshot_enabled: true,
      sandbox_snapshot_deployment_allowed: true,
      sandbox_snapshot_storage_ready: false,
      sandbox_snapshot_effective: false,
    });

    renderSettings();
    await openTab('Sandbox');

    const checkbox = await screen.findByRole<HTMLInputElement>('checkbox', { name: /enable filesystem snapshot and resume/i });
    expect(checkbox.checked).toBe(true);
    expect(screen.getByText('Allowed')).toBeTruthy();
    expect(screen.getByText('Not ready')).toBeTruthy();
    expect(screen.getByText('Inactive')).toBeTruthy();
  });

  it('disables the toggle when deployment blocks the capability', async () => {
    mockLoad({
      sandbox_snapshot_enabled: false,
      sandbox_snapshot_deployment_allowed: false,
      sandbox_snapshot_storage_ready: true,
      sandbox_snapshot_effective: false,
    });

    renderSettings();
    await openTab('Sandbox');

    const checkbox = await screen.findByRole<HTMLInputElement>('checkbox', { name: /enable filesystem snapshot and resume/i });
    expect(checkbox.disabled).toBe(true);
    expect(screen.getByText('Blocked')).toBeTruthy();
  });

  it('sends the toggle and refreshes status from the update response', async () => {
    mockLoad({
      sandbox_snapshot_enabled: false,
      sandbox_snapshot_deployment_allowed: true,
      sandbox_snapshot_storage_ready: true,
      sandbox_snapshot_effective: false,
    });
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({
      sandbox_snapshot_enabled: true,
      sandbox_snapshot_deployment_allowed: true,
      sandbox_snapshot_storage_ready: true,
      sandbox_snapshot_effective: true,
    });

    renderSettings();
    await openTab('Sandbox');
    await userEvent.click(await screen.findByRole('checkbox', { name: /enable filesystem snapshot and resume/i }));
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({ sandbox_snapshot_enabled: true }));
    expect(await screen.findByText('Active')).toBeTruthy();
  });
});

describe('SystemSettings skill repo sync control', () => {
  it('defaults to enabled with the default interval when unset', async () => {
    mockLoad({});

    renderSettings();
    await openTab('Skills');

    const toggle = await screen.findByRole<HTMLInputElement>('checkbox', { name: /keep repo-sourced skills up to date/i });
    expect(toggle.checked).toBe(true);
    const interval = screen.getByRole<HTMLInputElement>('spinbutton', { name: /sync interval/i });
    expect(interval.value).toBe('30');
    expect(interval.disabled).toBe(false);
  });

  it('sends the switch and interval when saving', async () => {
    mockLoad({ skill_repo_sync_enabled: true, skill_repo_sync_interval_minutes: 30 });
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({
      skill_repo_sync_enabled: false,
      skill_repo_sync_interval_minutes: 60,
    });

    renderSettings();
    await openTab('Skills');

    const interval = await screen.findByRole<HTMLInputElement>('spinbutton', { name: /sync interval/i });
    await userEvent.clear(interval);
    await userEvent.type(interval, '60');
    await userEvent.click(screen.getByRole('checkbox', { name: /keep repo-sourced skills up to date/i }));
    expect(interval.disabled).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({
      skill_repo_sync_enabled: false,
      skill_repo_sync_interval_minutes: 60,
    }));
  });

  it('blocks saving an out-of-range interval while enabled', async () => {
    mockLoad({});
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({});

    renderSettings();
    await openTab('Skills');

    const interval = await screen.findByRole<HTMLInputElement>('spinbutton', { name: /sync interval/i });
    await userEvent.clear(interval);
    await userEvent.type(interval, '3');
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).not.toHaveBeenCalled();
    expect(await screen.findByText(/between 5 and 10080 minutes/i)).toBeTruthy();
  });
});

describe('SystemSettings decision multimodal control', () => {
  it('reflects the stored flag and allowlist', async () => {
    mockLoad({
      decision_multimodal_enabled: true,
      decision_multimodal_allowed_uri_hosts: 'storage.googleapis.com',
      decision_audit_full_media_path: false,
    });

    renderSettings();

    const toggle = await screen.findByRole<HTMLInputElement>('checkbox', { name: /allow multimodal decision input/i });
    expect(toggle.checked).toBe(true);
    const hosts = screen.getByRole<HTMLInputElement>('textbox', { name: /allowed media uri hosts/i });
    expect(hosts.value).toBe('storage.googleapis.com');
  });

  it('sends the switch, allowlist and audit flag when saving', async () => {
    mockLoad({ decision_multimodal_enabled: false });
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({
      decision_multimodal_enabled: true,
      decision_multimodal_allowed_uri_hosts: 'storage.googleapis.com',
      decision_audit_full_media_path: true,
    });

    renderSettings();

    const toggle = await screen.findByRole('checkbox', { name: /allow multimodal decision input/i });
    const hosts = screen.getByRole<HTMLInputElement>('textbox', { name: /allowed media uri hosts/i });
    await userEvent.click(toggle);
    await userEvent.type(hosts, 'storage.googleapis.com');
    await userEvent.click(screen.getByRole('checkbox', { name: /record full media paths/i }));
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({
      decision_multimodal_enabled: true,
      decision_multimodal_allowed_uri_hosts: 'storage.googleapis.com',
      decision_audit_full_media_path: true,
    }));
  });

  it('clears the allowlist when the field is blank', async () => {
    mockLoad({ decision_multimodal_enabled: true, decision_multimodal_allowed_uri_hosts: 'storage.googleapis.com' });
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({ decision_multimodal_enabled: true });

    renderSettings();

    const hosts = await screen.findByRole<HTMLInputElement>('textbox', { name: /allowed media uri hosts/i });
    await userEvent.clear(hosts);
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({
      decision_multimodal_allowed_uri_hosts: null,
    }));
  });
});

describe('SystemSettings trace archive interval', () => {
  it('defaults to one day when unset', async () => {
    mockLoad({});

    renderSettings();
    await openTab('Storage');

    const interval = await screen.findByRole<HTMLInputElement>('spinbutton', { name: /archive interval/i });
    expect(interval.value).toBe('1440');
  });

  it('sends the interval when saving', async () => {
    mockLoad({ trace_archive_interval_minutes: 1440 });
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({
      trace_archive_interval_minutes: 60,
    });

    renderSettings();
    await openTab('Storage');

    const interval = await screen.findByRole<HTMLInputElement>('spinbutton', { name: /archive interval/i });
    await userEvent.clear(interval);
    await userEvent.type(interval, '60');
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).toHaveBeenCalledWith(expect.objectContaining({ trace_archive_interval_minutes: 60 }));
  });

  it('blocks saving an out-of-range interval', async () => {
    mockLoad({});
    const update = vi.spyOn(api.systemSettings, 'update').mockResolvedValue({});

    renderSettings();
    await openTab('Storage');

    const interval = await screen.findByRole<HTMLInputElement>('spinbutton', { name: /archive interval/i });
    await userEvent.clear(interval);
    await userEvent.type(interval, '3');
    await userEvent.click(screen.getByRole('button', { name: /save settings/i }));

    expect(update).not.toHaveBeenCalled();
    expect(await screen.findByText(/Trace archive interval must be between 5 and 10080 minutes/i)).toBeTruthy();
  });
});
