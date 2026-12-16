import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  api,
  type GatewayModel,
  type GatewayOverflowStats,
  type GatewayProvider,
  type GatewayRoutePreview,
  type GatewayRoutingPolicy,
} from '../../api/client';
import GatewayProviders from './GatewayProviders';

const providers: GatewayProvider[] = [
  { id: 'p-alpha', name: 'Alpha', type: 'openai-compatible', baseUrl: 'https://alpha.example.com', pool: 'coding', poolPriority: 10, modelManagementMode: 'BINDINGS', modelBindings: { 'model-alpha': 'zzz-official' } },
  { id: 'p-beta', name: 'Beta', type: 'openai-compatible', baseUrl: 'https://beta.example.com', pool: 'official', poolPriority: 20 },
  { id: 'p-gamma', name: 'Gamma', type: 'openai-compatible', baseUrl: 'https://gamma.example.com' },
];

// server order deliberately matches neither provider nor official-model order
const models: GatewayModel[] = [
  { id: 'm1', modelId: 'model-beta', providerId: 'p-beta', providerName: 'Beta', upstreamModel: 'aaa-official' },
  { id: 'm2', modelId: 'model-gamma', providerId: 'p-gamma', providerName: 'Gamma', upstreamModel: 'mmm-official', contextWindow: 922_000 },
  { id: 'm3', modelId: 'model-alpha', providerId: 'p-alpha', providerName: 'Alpha', upstreamModel: 'zzz-official' },
];

function mockLoad() {
  vi.spyOn(api.gateway, 'listProviders').mockResolvedValue({ providers });
  vi.spyOn(api.gateway, 'listModels').mockResolvedValue({ models });
  vi.spyOn(api.gateway, 'overflowStats').mockResolvedValue({
    windowMinutes: 60,
    overflowCount: 0,
    byReason: [],
    lastOverflowAt: null,
    overflowEnabled: false,
    circuitBreaker: null,
  });
}

function samplePolicy(): GatewayRoutingPolicy {
  return {
    enabled: true,
    scopedEndpoints: ['chat.completions', 'responses', 'messages'],
    planes: [
      {
        plane: 'external',
        primaryPools: ['coding'],
        overflowEnabled: false,
        overflowPools: ['official'],
        overflowTrigger: 'QUOTA_ONLY',
        missingModelPolicy: 'allow-official-direct',
        messagesFallbackModelId: 'model-alpha',
        defaultChatModelId: 'model-beta',
      },
      {
        plane: 'agent',
        primaryPools: ['official'],
        overflowEnabled: false,
        overflowPools: [],
        overflowTrigger: 'QUOTA_ONLY',
        missingModelPolicy: 'strict',
        messagesFallbackModelId: null,
        defaultChatModelId: 'model-beta',
      },
    ],
    quotaErrorKeywords: ['insufficient_quota', 'rate_limit'],
    overflowCircuitBreaker: {
      consecutiveQuotaFailures: 3,
      openMinutes: 10,
    },
  };
}

afterEach(() => {
  vi.restoreAllMocks();
});

function renderedModelIds() {
  return screen.getAllByRole('row')
    .slice(1)
    .map(row => row.querySelector('td span')?.textContent || '');
}

function tab(name: string) {
  return screen.getByRole('tab', { name });
}

async function openModelsTab() {
  render(<GatewayProviders />);
  await userEvent.click(tab('Models'));
  return screen.findByRole('button', { name: 'Alias' });
}

describe('Gateway models sorting', () => {
  beforeEach(() => {
    sessionStorage.clear();
    mockLoad();
  });

  it('keeps the server order by default', async () => {
    await openModelsTab();

    expect(renderedModelIds()).toEqual(['model-beta', 'model-gamma', 'model-alpha']);
  });

  it('sorts by alias in both directions', async () => {
    await openModelsTab();

    await userEvent.click(screen.getByRole('button', { name: 'Alias' }));
    expect(renderedModelIds()).toEqual(['model-alpha', 'model-beta', 'model-gamma']);

    await userEvent.click(screen.getByRole('button', { name: 'Alias' }));
    expect(renderedModelIds()).toEqual(['model-gamma', 'model-beta', 'model-alpha']);
  });

  it('sorts by provider name in both directions', async () => {
    await openModelsTab();

    await userEvent.click(screen.getByRole('button', { name: 'Provider' }));
    expect(renderedModelIds()).toEqual(['model-alpha', 'model-beta', 'model-gamma']);

    await userEvent.click(screen.getByRole('button', { name: 'Provider' }));
    expect(renderedModelIds()).toEqual(['model-gamma', 'model-beta', 'model-alpha']);
  });

  it('sorts by official model name in both directions', async () => {
    await openModelsTab();

    await userEvent.click(screen.getByRole('button', { name: 'Official Model' }));
    expect(renderedModelIds()).toEqual(['model-beta', 'model-gamma', 'model-alpha']);

    await userEvent.click(screen.getByRole('button', { name: 'Official Model' }));
    expect(renderedModelIds()).toEqual(['model-alpha', 'model-gamma', 'model-beta']);
  });

  it('cycles a sorted column back to the server order', async () => {
    await openModelsTab();

    await userEvent.click(screen.getByRole('button', { name: 'Alias' }));
    await userEvent.click(screen.getByRole('button', { name: 'Alias' }));
    await userEvent.click(screen.getByRole('button', { name: 'Alias' }));

    expect(renderedModelIds()).toEqual(['model-beta', 'model-gamma', 'model-alpha']);
    expect(screen.getByRole('columnheader', { name: 'Alias' }).getAttribute('aria-sort')).toBe('none');
  });

  it('restores the selected sort after remounting', async () => {
    await openModelsTab();
    await userEvent.click(screen.getByRole('button', { name: 'Official Model' }));
    await userEvent.click(screen.getByRole('button', { name: 'Official Model' }));

    cleanup();
    render(<GatewayProviders />);
    await userEvent.click(tab('Models'));

    expect(await screen.findByRole('columnheader', { name: 'Official Model' })).toBeTruthy();
    expect(screen.getByRole('columnheader', { name: 'Official Model' }).getAttribute('aria-sort')).toBe('descending');
    expect(renderedModelIds()).toEqual(['model-alpha', 'model-gamma', 'model-beta']);
  });
});

describe('Gateway model context window', () => {
  beforeEach(() => {
    sessionStorage.clear();
    mockLoad();
  });

  it('saves an edited context window', async () => {
    const update = vi.spyOn(api.gateway, 'updateModel').mockResolvedValue({} as GatewayModel);
    await openModelsTab();

    await userEvent.click(screen.getAllByTitle('Edit')[0]);
    const input = screen.getByPlaceholderText('e.g. 1000000');
    expect(input).toHaveProperty('value', '');
    await userEvent.type(input, '1000000');
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(update).toHaveBeenCalledWith('m1', expect.objectContaining({ contextWindow: 1_000_000 }));
  });

  it('clears a context window when the field is emptied', async () => {
    const update = vi.spyOn(api.gateway, 'updateModel').mockResolvedValue({} as GatewayModel);
    await openModelsTab();

    await userEvent.click(screen.getAllByTitle('Edit')[1]);
    const input = screen.getByDisplayValue('922000');
    await userEvent.clear(input);
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(update).toHaveBeenCalledWith('m2', expect.objectContaining({ contextWindow: null }));
  });
});

describe('Gateway provider models panel', () => {
  beforeEach(() => {
    sessionStorage.clear();
    mockLoad();
  });

  it('lists the models configured under a provider from its row action', async () => {
    render(<GatewayProviders />);
    const betaRow = (await screen.findByText('Beta')).closest('tr') as HTMLElement;
    await userEvent.click(within(betaRow).getByTitle('View models (1)'));

    expect(await screen.findByText('model-beta')).toBeTruthy();
    expect(screen.getByText('aaa-official')).toBeTruthy();
    expect(screen.queryByText('model-gamma')).toBeNull();
  });

  it('opens the model list for a provider right after it is created', async () => {
    const created: GatewayProvider = {
      id: 'p-new',
      name: 'New Provider',
      type: 'openai-compatible',
      baseUrl: 'https://new.example.com',
    };
    vi.spyOn(api.gateway, 'listProviders')
      .mockResolvedValueOnce({ providers })
      .mockResolvedValueOnce({ providers: [...providers, created] });
    const createProvider = vi.spyOn(api.gateway, 'createProvider').mockResolvedValue(created);

    render(<GatewayProviders />);
    await screen.findByText('Alpha');

    await userEvent.click(screen.getByRole('button', { name: 'Provider' }));
    await userEvent.type(screen.getByLabelText('Name'), 'New Provider');
    await userEvent.clear(screen.getByLabelText('Base URL'));
    await userEvent.type(screen.getByLabelText('Base URL'), 'https://new.example.com');
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('Models · New Provider')).toBeTruthy();
    expect(createProvider).toHaveBeenCalledWith(expect.objectContaining({
      name: 'New Provider',
      baseUrl: 'https://new.example.com',
    }));
  });
});

describe('Gateway traffic routing console', () => {
  beforeEach(() => {
    sessionStorage.clear();
    mockLoad();
  });

  it('moves focus and selection together and keeps page actions outside the tabs', async () => {
    const user = userEvent.setup();
    const getPolicy = vi.spyOn(api.gateway, 'getRoutingPolicy').mockResolvedValue(samplePolicy());

    render(<GatewayProviders />);
    expect(await screen.findByText('Alpha')).toBeTruthy();
    const header = within(screen.getByRole('banner'));
    const tabs = header.getByRole('tablist');
    expect(screen.getByRole('tab', { selected: true })).toBe(tab('Providers'));
    expect(tabs.contains(header.getByRole('button', { name: 'Provider' }))).toBe(false);

    tab('Providers').focus();
    await user.keyboard('{ArrowRight}');
    expect(document.activeElement).toBe(tab('Models'));
    expect(screen.getByRole('tab', { selected: true })).toBe(tab('Models'));
    expect(tabs.contains(header.getByRole('button', { name: 'Model' }))).toBe(false);
    expect(tabs.contains(header.getByRole('button', { name: 'Sync' }))).toBe(false);
    expect(await screen.findByRole('columnheader', { name: 'Pools & Bindings' })).toBeTruthy();
    const alphaRow = screen.getByText('model-alpha').closest('tr') as HTMLElement;
    expect(within(alphaRow).getByText('coding')).toBeTruthy();
    expect(within(alphaRow).getByText('binding')).toBeTruthy();
    expect(getPolicy).not.toHaveBeenCalled();

    await user.keyboard('{ArrowRight}');
    expect(await screen.findByText('External (CLI / Desktop / developer traffic)')).toBeTruthy();
    expect(screen.getByText('Agent (server-side agents)')).toBeTruthy();
    expect(document.activeElement).toBe(tab('Traffic Routing'));
    expect(screen.getByRole('tab', { selected: true })).toBe(tab('Traffic Routing'));
    expect(screen.getByRole('tabpanel', { name: 'Traffic Routing' }).id).toBe(tab('Traffic Routing').getAttribute('aria-controls'));
    expect(tabs.contains(header.getByRole('button', { name: 'Save Policy' }))).toBe(false);
  });

  it('filters providers and models independently and restores each search on return', async () => {
    render(<GatewayProviders />);
    await screen.findByText('Alpha');
    const providerSearch = screen.getByRole('searchbox', { name: 'Search providers' });
    fireEvent.change(providerSearch, { target: { value: 'Beta' } });
    expect(screen.getByText('Beta')).toBeTruthy();
    expect(screen.queryByText('Alpha')).toBeNull();
    fireEvent.change(providerSearch, { target: { value: 'coding' } });
    expect(screen.getByText('Alpha')).toBeTruthy();
    expect(screen.queryByText('Beta')).toBeNull();

    await userEvent.click(tab('Models'));
    const modelSearch = screen.getByRole('searchbox', { name: 'Search models' });
    expect(modelSearch).toHaveProperty('value', '');
    fireEvent.change(modelSearch, { target: { value: 'model-gamma' } });
    expect(renderedModelIds()).toEqual(['model-gamma']);
    fireEvent.change(modelSearch, { target: { value: 'aaa-official' } });
    expect(renderedModelIds()).toEqual(['model-beta']);

    await userEvent.click(tab('Providers'));
    expect(screen.getByRole('searchbox', { name: 'Search providers' })).toHaveProperty('value', 'coding');
    expect(screen.getByText('Alpha')).toBeTruthy();
    expect(screen.queryByText('Beta')).toBeNull();
    await userEvent.click(tab('Models'));
    expect(screen.getByRole('searchbox', { name: 'Search models' })).toHaveProperty('value', 'aaa-official');
    expect(renderedModelIds()).toEqual(['model-beta']);
  });

  it('keeps unsaved routing edits, pending pool input and preview model without reloading the policy', async () => {
    const user = userEvent.setup();
    const getPolicy = vi.spyOn(api.gateway, 'getRoutingPolicy').mockResolvedValue(samplePolicy());
    render(<GatewayProviders />);
    await user.click(tab('Traffic Routing'));
    await user.type(await screen.findByLabelText('Preview model'), 'model-gamma');
    await user.type(screen.getByLabelText('external primary pool'), 'staging');
    await user.selectOptions(screen.getByLabelText('external missing-model policy'), 'strict');

    await user.click(tab('Models'));
    expect(screen.queryByRole('button', { name: 'Save Policy' })).toBeNull();
    await user.click(tab('Traffic Routing'));
    expect(screen.getByLabelText('Preview model')).toHaveProperty('value', 'model-gamma');
    expect(screen.getByLabelText('external primary pool')).toHaveProperty('value', 'staging');
    expect(screen.getByLabelText('external missing-model policy')).toHaveProperty('value', 'strict');
    expect(getPolicy).toHaveBeenCalledTimes(1);
  });

  it('keeps late policy errors on Traffic Routing and retries the failed request there', async () => {
    let fail!: (error: Error) => void;
    const pending = new Promise<GatewayRoutingPolicy>((_, reject) => { fail = reject; });
    const getPolicy = vi.spyOn(api.gateway, 'getRoutingPolicy')
      .mockReturnValueOnce(pending)
      .mockResolvedValue(samplePolicy());
    render(<GatewayProviders />);
    await userEvent.click(tab('Traffic Routing'));
    await userEvent.click(tab('Models'));
    await act(async () => fail(new Error('Policy request timed out')));
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();

    await userEvent.click(tab('Traffic Routing'));
    expect(screen.getByRole('alert').textContent).toContain('Policy request timed out');
    expect(getPolicy).toHaveBeenCalledTimes(1);
    await userEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByLabelText('Preview model')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
    expect(getPolicy).toHaveBeenCalledTimes(2);
  });

  it('loads the routing policy, limits overflow controls to external traffic, and saves a changed external plane rule', async () => {
    const initial = samplePolicy();
    const updated: GatewayRoutingPolicy = {
      ...initial,
      planes: [
        {
          ...initial.planes[0],
          overflowEnabled: true,
          overflowTrigger: 'QUOTA_AND_OUTAGE',
        },
        initial.planes[1],
      ],
    };
    const getPolicy = vi.spyOn(api.gateway, 'getRoutingPolicy')
      .mockResolvedValueOnce(initial)
      .mockResolvedValueOnce(updated);
    const updatePolicy = vi.spyOn(api.gateway, 'updateRoutingPolicy').mockResolvedValue(updated);

    render(<GatewayProviders />);
    await userEvent.click(tab('Traffic Routing'));

    expect(await screen.findByText('External (CLI / Desktop / developer traffic)')).toBeTruthy();
    expect(getPolicy).toHaveBeenCalledTimes(1);

    expect(screen.getByText(/agent traffic uses only the configured primary pools/i)).toBeTruthy();
    expect(screen.queryByLabelText('agent overflow enabled')).toBeNull();
    expect(screen.queryByLabelText('agent overflow pool')).toBeNull();
    expect(screen.queryByLabelText('agent overflow trigger')).toBeNull();

    // Client-side pool-name validation rejects invalid names
    await userEvent.type(screen.getByLabelText('external primary pool'), 'INVALID_POOL');
    const externalCard = screen.getByRole('region', { name: 'External (CLI / Desktop / developer traffic)' });
    await userEvent.click(within(externalCard).getAllByRole('button', { name: 'Add' })[0]);
    expect(screen.getByText(/Pool name must match/)).toBeTruthy();

    // Toggle external overflow and trigger, then save
    await userEvent.click(screen.getByLabelText('external overflow enabled'));
    await userEvent.selectOptions(screen.getByLabelText('external overflow trigger'), 'QUOTA_AND_OUTAGE');
    await userEvent.click(screen.getByRole('button', { name: 'Save Policy' }));

    expect(updatePolicy).toHaveBeenCalledWith(expect.objectContaining({
      enabled: true,
      planes: expect.arrayContaining([
        expect.objectContaining({
          plane: 'external',
          overflowEnabled: true,
          overflowTrigger: 'QUOTA_AND_OUTAGE',
          overflowPools: ['official'],
        }),
        expect.objectContaining({
          plane: 'agent',
          overflowEnabled: false,
          overflowPools: [],
        }),
      ]),
    }));
    expect(getPolicy).toHaveBeenCalledTimes(2);
    expect(await screen.findByText('Routing policy saved.')).toBeTruthy();
  });

  const activeStats: GatewayOverflowStats = {
    windowMinutes: 60,
    overflowCount: 7,
    byReason: [
      { reason: 'quota_429', count: 5 },
      { reason: 'outage', count: 2 },
    ],
    lastOverflowAt: '2026-05-22T10:15:00Z',
    overflowEnabled: true,
    circuitBreaker: {
      state: 'OPEN',
      consecutiveQuotaFailures: 3,
      threshold: 3,
      openMinutes: 10,
    },
  };
  const disabledStats = { ...activeStats, overflowEnabled: false };

  it('shows the overflow banner when overflowStats reports overflow and disables overflow on click', async () => {
    vi.mocked(api.gateway.overflowStats)
      .mockResolvedValueOnce(activeStats)
      .mockResolvedValueOnce(disabledStats);
    const disableOverflow = vi.spyOn(api.gateway, 'disableOverflow').mockResolvedValue(samplePolicy());

    render(<GatewayProviders />);

    const alert = await screen.findByRole('alert');
    expect(within(alert).getByText(/7 calls/)).toBeTruthy();
    expect(within(alert).getByText('quota_429')).toBeTruthy();
    expect(within(alert).getByText('OPEN')).toBeTruthy();
    expect(within(alert).getByText(/Breaker \(per pod\)/)).toBeTruthy();

    await userEvent.click(within(alert).getByRole('button', { name: 'Disable overflow' }));
    expect(disableOverflow).toHaveBeenCalledTimes(1);
    expect(await screen.findByRole('button', { name: 'Overflow disabled' })).toBeTruthy();
  });

  it('loads the policy if disabling overflow fails during the first visit to Traffic Routing', async () => {
    let fail!: (error: Error) => void;
    const pending = new Promise<GatewayRoutingPolicy>((_, reject) => { fail = reject; });
    vi.mocked(api.gateway.overflowStats).mockResolvedValue(activeStats);
    vi.spyOn(api.gateway, 'disableOverflow').mockReturnValue(pending);
    const getPolicy = vi.spyOn(api.gateway, 'getRoutingPolicy').mockResolvedValue(samplePolicy());
    render(<GatewayProviders />);
    await userEvent.click(await screen.findByRole('button', { name: 'Disable overflow' }));
    await userEvent.click(tab('Traffic Routing'));
    expect(getPolicy).not.toHaveBeenCalled();

    await act(async () => fail(new Error('Could not disable overflow')));
    expect(await screen.findByLabelText('Preview model')).toBeTruthy();
    expect(screen.getByText('Could not disable overflow')).toBeTruthy();
    expect(getPolicy).toHaveBeenCalledTimes(1);
  });

  it('saves local edits alongside a new server primary pool after disabling overflow from Providers', async () => {
    const initial = samplePolicy();
    initial.planes[0].overflowEnabled = true;
    const disabled = samplePolicy();
    disabled.planes[0].primaryPools = ['new-primary'];
    const saved = samplePolicy();
    saved.planes[0].primaryPools = ['new-primary'];
    saved.planes[0].missingModelPolicy = 'strict';
    vi.mocked(api.gateway.overflowStats).mockResolvedValueOnce(activeStats).mockResolvedValue(disabledStats);
    const getPolicy = vi.spyOn(api.gateway, 'getRoutingPolicy').mockResolvedValueOnce(initial).mockResolvedValue(saved);
    vi.spyOn(api.gateway, 'disableOverflow').mockResolvedValue(disabled);
    const updatePolicy = vi.spyOn(api.gateway, 'updateRoutingPolicy').mockResolvedValue(saved);

    render(<GatewayProviders />);
    await userEvent.click(tab('Traffic Routing'));
    await userEvent.selectOptions(await screen.findByLabelText('external missing-model policy'), 'strict');
    await userEvent.click(tab('Providers'));
    await userEvent.click(screen.getByRole('button', { name: 'Disable overflow' }));
    await screen.findByRole('button', { name: 'Overflow disabled' });
    await userEvent.click(tab('Traffic Routing'));
    expect(getPolicy).toHaveBeenCalledTimes(1);
    expect(screen.getByLabelText('external missing-model policy')).toHaveProperty('value', 'strict');
    expect(screen.getByLabelText('external overflow enabled')).toHaveProperty('checked', false);
    expect(screen.getByRole('button', { name: 'Remove pool new-primary' })).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: 'Save Policy' }));
    expect(updatePolicy).toHaveBeenCalledWith(saved);
  });

  it('ignores a late overflow response for a previously selected window', async () => {
    let finish!: (stats: GatewayOverflowStats) => void;
    const pending = new Promise<GatewayOverflowStats>(resolve => { finish = resolve; });
    const stats = vi.mocked(api.gateway.overflowStats)
      .mockResolvedValueOnce(activeStats)
      .mockReturnValueOnce(pending)
      .mockResolvedValueOnce({ ...activeStats, windowMinutes: 360, overflowCount: 42 });
    render(<GatewayProviders />);
    const windowSelect = await screen.findByLabelText('Overflow stats window');
    await userEvent.selectOptions(windowSelect, '15');
    await userEvent.selectOptions(windowSelect, '360');
    expect(stats.mock.calls).toEqual([[60], [15], [360]]);
    await screen.findByText(/42 calls/);
    await act(async () => finish({ ...activeStats, windowMinutes: 15, overflowCount: 2 }));
    expect(screen.getByRole('alert').textContent).toContain('42 calls');
  });

  it('does not report a circuit breaker warning for primary-only agent previews', async () => {
    vi.spyOn(api.gateway, 'getRoutingPolicy').mockResolvedValue(samplePolicy());
    const preview = vi.spyOn(api.gateway, 'previewRoute').mockResolvedValue({
      plane: 'agent',
      model: 'model-alpha',
      endpoint: 'chat.completions',
      policyActive: true,
      primaryPools: ['official'],
      attempts: [],
      overflowReason: null,
      overflowSuppressed: true,
    });
    render(<GatewayProviders />);
    await userEvent.click(tab('Traffic Routing'));
    await userEvent.selectOptions(await screen.findByLabelText('Preview plane'), 'agent');
    expect(screen.getByLabelText('Allow overflow')).toHaveProperty('disabled', true);
    await userEvent.type(screen.getByLabelText('Preview model'), 'model-alpha');
    await userEvent.click(screen.getByRole('button', { name: 'Preview Route' }));
    expect(await screen.findByText('Policy active')).toBeTruthy();
    expect(preview).toHaveBeenCalledWith(expect.objectContaining({ plane: 'agent', overflowAllowed: false }));
    expect(screen.queryByText(/kill switch or an open circuit breaker/i)).toBeNull();
  });

  it('renders the ordered route preview chain including a cross-pool overflow attempt', async () => {
    vi.spyOn(api.gateway, 'getRoutingPolicy').mockResolvedValue(samplePolicy());
    const preview: GatewayRoutePreview = {
      plane: 'external',
      model: 'model-alpha',
      endpoint: 'chat.completions',
      policyActive: true,
      primaryPools: ['coding'],
      attempts: [
        {
          order: 1,
          pool: 'coding',
          providerId: 'p-alpha',
          providerName: 'Alpha',
          modelId: 'model-alpha',
          upstreamModel: 'zzz-official',
          stage: 'PRIMARY_POOL',
          crossPoolOverflow: false,
        },
        {
          order: 2,
          pool: 'official',
          providerId: 'p-beta',
          providerName: 'Beta',
          modelId: 'model-alpha',
          upstreamModel: 'official/model-alpha',
          stage: 'CROSS_POOL_OVERFLOW',
          crossPoolOverflow: true,
        },
      ],
      overflowReason: 'quota_429',
      overflowSuppressed: true,
    };
    const previewSpy = vi.spyOn(api.gateway, 'previewRoute').mockResolvedValue(preview);

    render(<GatewayProviders />);
    await userEvent.click(tab('Traffic Routing'));
    await screen.findByText('Route Preview');

    await userEvent.type(screen.getByLabelText('Preview model'), 'model-alpha');
    await userEvent.click(screen.getByRole('button', { name: 'Preview Route' }));

    expect(previewSpy).toHaveBeenCalledWith({
      plane: 'external',
      model: 'model-alpha',
      endpoint: 'chat.completions',
      overflowAllowed: true,
    });

    expect(await screen.findByText('#1')).toBeTruthy();
    expect(screen.getByText('#2')).toBeTruthy();
    expect(screen.getByTitle('PRIMARY_POOL').textContent).toBe('Primary pool');
    expect(screen.getByTitle('CROSS_POOL_OVERFLOW').textContent).toBe('Cross-pool overflow');
    expect(screen.getByText('Policy active')).toBeTruthy();
    expect(screen.getByText('quota_429')).toBeTruthy();
    expect(screen.getByText(/kill switch or an open circuit breaker/i)).toBeTruthy();

    await userEvent.selectOptions(screen.getByLabelText('Preview endpoint'), 'responses');
    expect(screen.queryByTitle('CROSS_POOL_OVERFLOW')).toBeNull();
    expect(screen.queryByText('#1')).toBeNull();
  });

  it('shows pool, billing, and model bindings fields in the provider panel and submits them', async () => {
    const user = userEvent.setup();
    const updateProvider = vi.spyOn(api.gateway, 'updateProvider').mockResolvedValue(providers[1]);

    render(<GatewayProviders />);
    await screen.findByText('Beta');

    await user.click(screen.getAllByTitle('Edit')[1]);

    const poolInput = screen.getByPlaceholderText('e.g. coding');
    expect((poolInput as HTMLInputElement).value).toBe('official');
    await user.clear(poolInput);
    await user.click(poolInput);
    await user.paste('coding');

    const priorityInput = screen.getByPlaceholderText('e.g. 10');
    await user.clear(priorityInput);
    await user.click(priorityInput);
    await user.paste('5');

    // Monthly Fixed Cost only appears when Billing Mode is SUBSCRIPTION
    expect(screen.queryByPlaceholderText('e.g. 200')).toBeNull();
    await user.selectOptions(screen.getByLabelText('Billing Mode'), 'SUBSCRIPTION');
    const fixedCostInput = screen.getByPlaceholderText('e.g. 200');
    await user.click(fixedCostInput);
    await user.paste('150');

    // Switching to BINDINGS shows the modelBindings editor
    await user.selectOptions(screen.getByLabelText('Model Management Mode'), 'BINDINGS');
    await user.click(screen.getByRole('button', { name: 'Add binding' }));
    const modelIdInput = screen.getByLabelText('Binding model ID 1');
    await user.click(modelIdInput);
    await user.paste('claude-sonnet');
    const upstreamInput = screen.getByLabelText('Binding upstream model 1');
    await user.click(upstreamInput);
    await user.paste('anthropic/claude-sonnet-4');

    await user.click(screen.getByRole('button', { name: 'Save' }));

    expect(updateProvider).toHaveBeenCalledWith('p-beta', expect.objectContaining({
      pool: 'coding',
      poolPriority: 5,
      billingMode: 'SUBSCRIPTION',
      monthlyFixedCostUsd: 150,
      modelManagementMode: 'BINDINGS',
      modelBindings: { 'claude-sonnet': 'anthropic/claude-sonnet-4' },
    }));
  });

  it('surfaces server 400 validation errors when saving routing policy fails', async () => {
    vi.spyOn(api.gateway, 'getRoutingPolicy').mockResolvedValue(samplePolicy());
    vi.spyOn(api.gateway, 'updateRoutingPolicy').mockRejectedValue(
      new Error('enabled provider Gamma has no routing pool assigned'),
    );

    render(<GatewayProviders />);
    await userEvent.click(tab('Traffic Routing'));
    await screen.findByText('External (CLI / Desktop / developer traffic)');

    await userEvent.click(screen.getByRole('button', { name: 'Save Policy' }));
    expect(await screen.findByText('enabled provider Gamma has no routing pool assigned')).toBeTruthy();
  });
});
