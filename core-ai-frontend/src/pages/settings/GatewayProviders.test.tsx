import { cleanup, render, screen, within } from '@testing-library/react';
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

async function openModelsTab() {
  render(<GatewayProviders />);
  await userEvent.click(screen.getByRole('button', { name: 'Models' }));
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
    await userEvent.click(screen.getByRole('button', { name: 'Models' }));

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

  it('renders and switches between Providers, Models, and Traffic Routing tabs', async () => {
    const policy = samplePolicy();
    vi.spyOn(api.gateway, 'getRoutingPolicy').mockResolvedValue(policy);

    render(<GatewayProviders />);

    expect(screen.getByRole('button', { name: 'Providers' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Models' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Traffic Routing' })).toBeTruthy();
    expect(await screen.findByText('Alpha')).toBeTruthy();

    await userEvent.click(screen.getByRole('button', { name: 'Models' }));
    expect(await screen.findByRole('columnheader', { name: 'Pools & Bindings' })).toBeTruthy();
    const alphaRow = screen.getByText('model-alpha').closest('tr') as HTMLElement;
    expect(within(alphaRow).getByText('coding')).toBeTruthy();
    expect(within(alphaRow).getByText('binding')).toBeTruthy();

    await userEvent.click(screen.getByRole('button', { name: 'Traffic Routing' }));
    expect(await screen.findByText('External (CLI / Desktop / developer traffic)')).toBeTruthy();
    expect(screen.getByText('Agent (server-side agents)')).toBeTruthy();
  });

  it('loads the routing policy, disables agent overflow, and saves a changed external plane rule', async () => {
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
    await userEvent.click(screen.getByRole('button', { name: 'Traffic Routing' }));

    expect(await screen.findByText('External (CLI / Desktop / developer traffic)')).toBeTruthy();
    expect(getPolicy).toHaveBeenCalledTimes(1);

    // Agent overflow controls must be disabled with explanatory note
    expect(screen.getByText(/pinned to the official pool and never crosses pools/i)).toBeTruthy();
    expect((screen.getByLabelText('agent overflow enabled') as HTMLInputElement).disabled).toBe(true);
    expect((screen.getByLabelText('agent overflow pool') as HTMLInputElement).disabled).toBe(true);
    expect((screen.getByLabelText('agent overflow trigger') as HTMLSelectElement).disabled).toBe(true);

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

  it('shows the overflow banner when overflowStats reports overflow and disables overflow on click', async () => {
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
    const disabledStats: GatewayOverflowStats = {
      ...activeStats,
      overflowEnabled: false,
    };
    vi.spyOn(api.gateway, 'overflowStats')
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
    await userEvent.click(screen.getByRole('button', { name: 'Traffic Routing' }));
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
    expect(screen.getByText('PRIMARY_POOL')).toBeTruthy();
    expect(screen.getByText('CROSS_POOL_OVERFLOW')).toBeTruthy();
    expect(screen.getByText('cross-pool overflow')).toBeTruthy();
    expect(screen.getByText('Policy active')).toBeTruthy();
    expect(screen.getByText('quota_429')).toBeTruthy();
    expect(screen.getByText(/kill switch or an open circuit breaker/i)).toBeTruthy();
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
    await userEvent.click(screen.getByRole('button', { name: 'Traffic Routing' }));
    await screen.findByText('External (CLI / Desktop / developer traffic)');

    await userEvent.click(screen.getByRole('button', { name: 'Save Policy' }));
    expect(await screen.findByText('enabled provider Gamma has no routing pool assigned')).toBeTruthy();
  });
});
